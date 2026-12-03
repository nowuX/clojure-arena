(ns clojure-arena.mundo
  (:require [clojure-arena.colisiones :as colisiones]
            [clojure-arena.combate :as combate]
            [clojure-arena.bordes :as bordes]
            [clojure-arena.granadas :as granadas]))

(def horizontal-speed 220)
(def horizontal-acceleration 880)
(def horizontal-friction 1100)
(def jump-velocity -420)
(def melee-cooldown 0.25)
(def melee-reach 60)
(def cooldown-epsilon 1e-9)

(def initial-stocks 3)
(def respawn-delay 3)
(def spawn-protection-duration 2)

(def dash-speed 400)
(def dash-ticks 8)
(def dash-cooldown 2.5)

(def antiknockback-duration 5)
(def antiknockback-cooldown 10)

(def recover-factor 0.7)
(def recover-cooldown 12)

(def grenade-cooldown granadas/grenade-cooldown)

(def nova-windup-ticks 10)
(def nova-blast-radius 125)
(def nova-hit-percentage 65)
(def nova-base-impulse 400)
(def nova-percentage-scale 4)

(defn make-player [color x y]
  {:x x :y y :spawn-x x :spawn-y y
   :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0 :radius 16
   :spawn-locked? true :air-jumps-left 1
   :drop-through-platform-id nil :color color :facing :right
   :melee-cooldown-left 0 :melee-strike-id 0 :melee-resolved-strike-id 0
   :melee-target-ids #{}
   :accumulated-percentage 0
   :stocks initial-stocks :lifecycle :active
   :respawn-seconds-left 0 :protection-seconds-left 0
   :dash-ticks-left 0 :dash-cooldown-left 0 :dash-stopped? false
   :antiknockback-seconds-left 0 :antiknockback-cooldown-left 0
   :antiknockback-buffered? false
   :recover-cooldown-left 0 :recover-buffered? false
   :grenade-cooldown-left 0
   :nova-charge 0 :nova-windup-ticks-left 0
   :ledge-side nil :ledge-hang-ticks-left 0 :ledge-climb-ticks-left 0
   :ledge-grab-available? true
   :last-hit-by nil :last-hit-tick nil})

(def local-player-fixtures
  {:player-1 (make-player "#22d3ee" 400 160)
   :player-2 (make-player "#e11d48" 260 160)
   :player-3 (make-player "#f59e0b" 540 160)
   :player-4 (make-player "#4ade80" 350 160)})

(def initial-world
  {:blast-bounds {:left -80 :right 880 :top -160 :bottom 560}
   :platforms [{:id :main :type :solid :x 170 :y 280 :width 460 :height 16 :color "#9c9c9c"}
               {:id :left :type :semisolid :x 200 :y 210 :width 120 :height 8 :color "#9c9c9c"}
               {:id :right :type :semisolid :x 480 :y 210 :width 120 :height 8 :color "#9c9c9c"}
               {:id :upper :type :semisolid :x 340 :y 130 :width 120 :height 8 :color "#9c9c9c"}]
   :players local-player-fixtures
   :projectiles []
   :next-event-id 1})

(defn outside-arena?
  "True only when the whole circle is strictly beyond a configured bound."
  [body bounds]
  (granadas/outside-bounds? body bounds))

(defn active-player? [player]
  (combate/active-target? player))

(defn protected-player? [player]
  (and (active-player? player) (pos? (:protection-seconds-left player 0))))

(defn dashing?
  "True from the activation tick through the eighth dash tick, including hit evaluation."
  [player]
  (and (active-player? player) (pos? (:dash-ticks-left player 0))))

(defn antiknockback-active?
  "Q suppresses new hit impulses while still allowing percentage gains."
  [player]
  (combate/antiknockback-active? player))

(defn immune-player?
  "Spawn protection and an active dash both block percentage and impulse."
  [player]
  (combate/immune-target? player))

(defn grant-spawn-protection [player]
  (if (active-player? player)
    (assoc player :protection-seconds-left spawn-protection-duration)
    player))

(defn- remaining-seconds [seconds dt]
  (let [remaining (- seconds dt)]
    (if (<= remaining cooldown-epsilon) 0 remaining)))

(defn- step-protection [player dt]
  (if (protected-player? player)
    (update player :protection-seconds-left remaining-seconds dt)
    player))

(defn- step-respawn [player dt]
  (if (and (= :respawning (:lifecycle player)) (pos? (:stocks player)))
    (let [remaining (remaining-seconds (:respawn-seconds-left player) dt)]
      (if (zero? remaining)
        (-> (make-player (:color player) (:spawn-x player) (:spawn-y player))
            (assoc :stocks (:stocks player)
                   :nova-charge (:nova-charge player 0))
            grant-spawn-protection)
        (assoc player :respawn-seconds-left remaining)))
    player))

(defn resolve-ring-out
  "Consume one active life and clear pending physical/hit effects."
  [player bounds]
  (if (and (active-player? player) (outside-arena? player bounds))
    (let [stocks (max 0 (dec (:stocks player initial-stocks)))]
      (assoc player :stocks stocks
             :lifecycle (if (pos? stocks) :respawning :eliminated)
             :respawn-seconds-left (if (pos? stocks) respawn-delay 0)
             :protection-seconds-left 0
             :dash-ticks-left 0 :dash-stopped? false
             :antiknockback-seconds-left 0 :antiknockback-buffered? false
             :recover-buffered? false
             :nova-windup-ticks-left 0
             :ledge-side nil :ledge-hang-ticks-left 0 :ledge-climb-ticks-left 0
             :ledge-grab-available? true
             :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0
             :spawn-locked? true :air-jumps-left 1
             :drop-through-platform-id nil :melee-cooldown-left 0
             :melee-target-ids #{}
             :melee-resolved-strike-id (:melee-strike-id player 0)))
    player))

(defn apply-jump [player platforms jump?]
  (cond
    (or (not jump?) (:spawn-locked? player)) player
    (colisiones/supporting-platform player platforms) (assoc player :vy jump-velocity :knockback-vy 0)
    (pos? (:air-jumps-left player)) (-> player
                                       (assoc :vy jump-velocity :knockback-vy 0)
                                       (update :air-jumps-left dec))
    :else player))

(defn apply-horizontal-friction [vx dt]
  (let [change (* horizontal-friction dt)]
    (cond
      (pos? vx) (max 0 (- vx change))
      (neg? vx) (min 0 (+ vx change))
      :else 0)))

(defn accelerate-horizontal [vx horizontal dt]
  (if (zero? horizontal)
    (apply-horizontal-friction vx dt)
    (let [target (* horizontal horizontal-speed)
          change (* horizontal-acceleration dt)]
      (cond
        (< vx target) (min target (+ vx change))
        (> vx target) (max target (- vx change))
        :else vx))))

(defn melee-knockback-impulse
  ([facings post-hit-percentage]
   (combate/melee-knockback-impulse facings post-hit-percentage))
  ([facings post-hit-percentage config]
   (combate/melee-knockback-impulse facings post-hit-percentage config)))

(defn melee-target-ids [players attacker-id]
  (if-let [attacker (when (active-player? (get players attacker-id))
                     (get players attacker-id))]
    (reduce-kv
      (fn [targets target-id target]
        (let [dx (- (:x target) (:x attacker))
              dy (- (:y target) (:y attacker))]
          (if (and (active-player? target)
                   (not (immune-player? target))
                   (not= target-id attacker-id)
                   (case (:facing attacker)
                     :right (pos? dx)
                     :left (neg? dx)
                     false)
                   (<= (+ (* dx dx) (* dy dy)) (* melee-reach melee-reach)))
            (conj targets target-id)
            targets)))
      #{} players)
    #{}))

(defn- advance-melee-cooldown [player dt]
  (assoc player
         :melee-cooldown-left (remaining-seconds (:melee-cooldown-left player 0) dt)
         :melee-target-ids #{}))

(defn- melee-ready? [player]
  (and (active-player? player)
       (not (:spawn-locked? player))
       (zero? (:melee-cooldown-left player 0))))

(defn- accept-melee [player]
  (-> player
      (assoc :melee-cooldown-left melee-cooldown)
      (update :melee-strike-id (fnil inc 0))))

(defn step-melee [player attack? dt]
  (if-not (active-player? player)
    player
    (let [player (advance-melee-cooldown player dt)]
      (if (and attack? (melee-ready? player))
        (accept-melee player)
        player))))

(defn- facing-sign [player]
  (if (= :left (:facing player)) -1 1))

(defn- advance-dash
  "Counts down an active dash and its cooldown before this tick's requests."
  [player dt]
  (let [ticks-left (max 0 (dec (:dash-ticks-left player 0)))]
    (assoc player
           :dash-ticks-left ticks-left
           :dash-stopped? (and (pos? ticks-left) (:dash-stopped? player false))
           :dash-cooldown-left (remaining-seconds (:dash-cooldown-left player 0) dt))))

(defn- advance-ability-timers [player dt]
  (assoc player
         :antiknockback-seconds-left (remaining-seconds (:antiknockback-seconds-left player 0) dt)
         :antiknockback-cooldown-left (remaining-seconds (:antiknockback-cooldown-left player 0) dt)
         :recover-cooldown-left (remaining-seconds (:recover-cooldown-left player 0) dt)
         :grenade-cooldown-left (remaining-seconds (:grenade-cooldown-left player 0) dt)))

(defn- resolve-buffered-ability
  "Accepts an ability before movement and damage. A request during an active
  dash is buffered and retried on the first tick after the dash; one that is
  still not ready then is discarded. An active Nova windup discards requests."
  [player requested? dash-active? windup-active? buffered-key ready? activate]
  (let [wanted? (or requested? (get player buffered-key false))]
    (cond
      (not wanted?) player
      windup-active? (assoc player buffered-key false)
      dash-active? (assoc player buffered-key true)
      (and (not (:spawn-locked? player)) (ready? player))
      (assoc (activate player) buffered-key false)
      :else (assoc player buffered-key false))))

(defn- antiknockback-ready? [player]
  (and (not (antiknockback-active? player))
       (zero? (:antiknockback-cooldown-left player 0))))

(defn- activate-antiknockback [player]
  (assoc player :antiknockback-seconds-left antiknockback-duration
         :antiknockback-cooldown-left antiknockback-cooldown))

(defn- recover-ready?
  "E needs a ready cooldown and a positive percentage to reduce."
  [player]
  (and (zero? (:recover-cooldown-left player 0))
       (pos? (:accumulated-percentage player 0))))

(defn- activate-recover [player]
  (-> player
      (update :accumulated-percentage #(max 0 (* % recover-factor)))
      (assoc :recover-cooldown-left recover-cooldown)))

(defn- start-dash [player]
  (assoc player :dash-ticks-left dash-ticks :dash-cooldown-left dash-cooldown
         :dash-stopped? false))

(defn- grenade-ready? [player has-live-grenade?]
  (and (active-player? player)
       (not (:spawn-locked? player))
       (zero? (:grenade-cooldown-left player 0))
       (not has-live-grenade?)))

(defn- accept-grenade [player]
  (assoc player
         :grenade-cooldown-left grenade-cooldown
         :protection-seconds-left 0))

(defn- nova-ready? [player]
  (and (active-player? player)
       (not (:spawn-locked? player))
       (== (:nova-charge player 0) combate/nova-charge-max)))

(defn- accept-nova [player]
  (assoc player
         :nova-charge 0
         :nova-windup-ticks-left nova-windup-ticks
         :protection-seconds-left 0))

(defn- advance-nova-windup
  "Counts down an active Nova windup before this tick's requests.
  Returns [updated-player windup-active? detonating?]."
  [player]
  (let [previous (:nova-windup-ticks-left player 0)
        remaining (max 0 (dec previous))]
    [(assoc player :nova-windup-ticks-left remaining)
     (pos? previous)
     (= 1 previous)]))

(defn- clamp-voluntary-speed [vx]
  (max (- horizontal-speed) (min horizontal-speed vx)))

(defn- release-from-ledge
  "Releases a hanging or climbing body from its current position with cleared
  motion, then resumes one tick of normal physics under the accepted
  horizontal intention."
  [player platforms horizontal dt]
  (let [released (cond-> (assoc (bordes/clear-ledge-state player)
                                :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0)
                   (neg? horizontal) (assoc :facing :left)
                   (pos? horizontal) (assoc :facing :right))
        {:keys [player segments]} (colisiones/collide-platforms-with-segments
                                    (-> released
                                        (assoc :vx (accelerate-horizontal 0 horizontal dt))
                                        (update :vy + (* colisiones/gravity dt)))
                                    platforms dt nil)]
    {:player (colisiones/clear-drop-through player platforms)
     :grenade-cast? false
     :nova-detonating? false
     :segments segments}))

(defn- step-player-with-actions
  [player platforms
   {:keys [horizontal jump? drop? attack? dash? antiknockback? recover? grenade? nova?]
    :or {horizontal 0 jump? false drop? false attack? false dash? false
         antiknockback? false recover? false grenade? false nova? false}}
   dt has-live-grenade?]
  (if-not (active-player? player)
    {:player player :grenade-cast? false :nova-detonating? false :segments []}
    (let [player (colisiones/clear-drop-through player platforms)
          dash-ended? (= 1 (:dash-ticks-left player 0))
          player (-> player (advance-dash dt) (advance-ability-timers dt))
          [player windup-active? nova-detonating?] (advance-nova-windup player)
          dash-active? (pos? (:dash-ticks-left player))
          player (advance-melee-cooldown player dt)]
      (cond
        (bordes/climbing? player)
        (if (or drop? (bordes/held-away? (:ledge-side player) horizontal))
          (release-from-ledge player platforms horizontal dt)
          (let [{:keys [player segment]} (bordes/step-climb player platforms)]
            {:player player
             :grenade-cast? false
             :nova-detonating? false
             :segments [segment]}))

        (bordes/hanging? player)
        (cond
          (or drop? (bordes/held-away? (:ledge-side player) horizontal))
          (release-from-ledge player platforms horizontal dt)

          (and jump? (bordes/climb-path-clear? player platforms))
          (let [climbing (assoc player
                                :ledge-hang-ticks-left 0
                                :ledge-climb-ticks-left bordes/climb-total-ticks
                                :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0)]
            {:player climbing
             :grenade-cast? false
             :nova-detonating? false
             :segments [(colisiones/stationary-segment 0 1 climbing)]})

          :else
          (let [remaining (max 0 (dec (:ledge-hang-ticks-left player 0)))]
            (if (pos? remaining)
              {:player (assoc player
                              :ledge-hang-ticks-left remaining
                              :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0)
               :grenade-cast? false
               :nova-detonating? false
               :segments [(colisiones/stationary-segment 0 1 player)]}
              (release-from-ledge player platforms horizontal dt))))

        :else
        (let [player (-> player
                         (resolve-buffered-ability antiknockback? dash-active? windup-active?
                                                   :antiknockback-buffered?
                                                   antiknockback-ready? activate-antiknockback)
                         (resolve-buffered-ability recover? dash-active? windup-active?
                                                   :recover-buffered?
                                                   recover-ready? activate-recover))
              locked? (:spawn-locked? player)
              horizontal (if (or locked? dash-active?) 0 horizontal)
              player (cond
                       (neg? horizontal) (assoc player :facing :left)
                       (pos? horizontal) (assoc player :facing :right)
                       :else player)
              support (colisiones/supporting-platform player platforms)
              ;; One locomotion action per tick: drop, then jump, then dash.
              dropping? (and (not locked?) (not dash-active?) (not windup-active?) drop?
                             (= :semisolid (:type support)))
              jumping? (and (not locked?) (not dash-active?) (not windup-active?)
                            (not dropping?) jump?
                            (or (some? support) (pos? (:air-jumps-left player))))
              dash-started? (and dash? (not locked?) (not dash-active?) (not windup-active?)
                                 (not dropping?) (not jumping?)
                                 (zero? (:dash-cooldown-left player)))
              dashing-now? (or dash-active? dash-started?)
              offensive-action (combate/select-offensive-action
                                 (or locked? dashing-now? windup-active?)
                                 {:nova (and nova? (nova-ready? player))
                                  :grenade (and grenade? (grenade-ready? player has-live-grenade?))
                                  :melee (and attack? (melee-ready? player))})
              player (case offensive-action
                       :nova (accept-nova player)
                       :grenade (accept-grenade player)
                       :melee (accept-melee player)
                       player)
              player (cond
                       dropping? (assoc player :drop-through-platform-id (:id support))
                       jumping? (apply-jump player platforms true)
                       dash-started? (start-dash player)
                       :else player)
              previous-knockback-vx (:knockback-vx player 0)
              knockback-vx (apply-horizontal-friction previous-knockback-vx dt)
              previous-voluntary-vx (- (:vx player) previous-knockback-vx)
              voluntary-vx (cond
                             (and dashing-now? (:dash-stopped? player)) 0
                             dashing-now? (* (facing-sign player) dash-speed)
                             dash-ended? (accelerate-horizontal
                                           (clamp-voluntary-speed previous-voluntary-vx)
                                           horizontal dt)
                             :else (accelerate-horizontal previous-voluntary-vx horizontal dt))
              moving-player (assoc player :vx (+ voluntary-vx knockback-vx)
                                   :knockback-vx knockback-vx)
              dash-direction (when (and dashing-now? (not (:dash-stopped? player)))
                               (facing-sign player))
              {:keys [player segments]} (colisiones/collide-platforms-with-segments
                                          (update moving-player :vy + (* colisiones/gravity dt))
                                          platforms dt dash-direction)
              cleared-player (colisiones/clear-drop-through player platforms)
              ;; The detonation tick still belongs to the windup, so it cannot grab.
              {:keys [player segments]} (if windup-active?
                                          {:player cleared-player :segments segments}
                                          (bordes/sweep-capture
                                            cleared-player segments platforms horizontal))]
          {:player player
           :grenade-cast? (= :grenade offensive-action)
           :nova-detonating? nova-detonating?
           :segments segments})))))

(defn step-player [player platforms input dt]
  (:player (step-player-with-actions player platforms input dt false)))

(defn- mark-resolved-melee-strikes [players events]
  (reduce (fn [result {:keys [source-kind owner-id source-id]}]
            (if (= :melee source-kind)
              (assoc-in result [owner-id :melee-resolved-strike-id] (nth source-id 2))
              result))
          players
          events))

(defn apply-melee-hits [players]
  (let [events (combate/pending-melee-events players)
        {:keys [players]} (combate/resolve-hits players events)]
    (mark-resolved-melee-strikes players events)))

(defn- spawn-grenades [projectiles next-event-id grenade-casters players bounds]
  (reduce (fn [[projectiles next-id] owner-id]
            (let [grenade (granadas/make-grenade next-id owner-id (get players owner-id))
                  next-projectiles (if (granadas/outside-bounds? grenade bounds)
                                     projectiles
                                     (conj projectiles grenade))]
              [next-projectiles (inc next-id)]))
          [projectiles next-event-id]
          (sort-by pr-str grenade-casters)))

(defn- grenade-blast-events [detonations players]
  (mapv (fn [{:keys [id owner-id x y]}]
          (combate/radial-blast-event
            {:source-id [:grenade id]
             :source-kind :grenade
             :owner-id owner-id
             :center {:x x :y y}
             :radius granadas/grenade-blast-radius
             :percentage granadas/grenade-hit-percentage
             :base-impulse granadas/grenade-base-impulse
             :percentage-scale granadas/grenade-percentage-scale}
            players))
        detonations))

(defn- nova-blast-events [next-event-id nova-detonators players]
  (reduce (fn [[events next-id] owner-id]
            (let [owner (get players owner-id)
                  event (combate/radial-blast-event
                          {:source-id [:nova next-id]
                           :source-kind :nova
                           :owner-id owner-id
                           :center {:x (:x owner) :y (:y owner)}
                           :radius nova-blast-radius
                           :percentage nova-hit-percentage
                           :base-impulse nova-base-impulse
                           :percentage-scale nova-percentage-scale}
                          players)]
              [(conj events event) (inc next-id)]))
          [[] next-event-id]
          (sort-by pr-str nova-detonators)))

(defn- step-world
  [world inputs-by-player dt simulation-tick]
   (let [players (:players world)
         existing-projectiles (:projectiles world [])
         next-event-id (:next-event-id world 1)
         bounds (:blast-bounds world)
         {:keys [stepped-players grenade-casters nova-detonators player-segments]}
         (reduce-kv (fn [{:keys [stepped-players grenade-casters nova-detonators player-segments]}
                         player-id player]
                      (if (active-player? player)
                        (let [has-live? (granadas/owner-has-live-grenade?
                                          existing-projectiles player-id)
                              {:keys [player grenade-cast? nova-detonating? segments]}
                              (step-player-with-actions
                                (step-protection player dt)
                                (:platforms world)
                                (get inputs-by-player player-id)
                                dt
                                has-live?)
                              after-ring-out (resolve-ring-out player bounds)
                              survived? (active-player? after-ring-out)
                              cast? (and grenade-cast? survived?)
                              detonate? (and nova-detonating? survived?)]
                          {:stepped-players (assoc stepped-players player-id after-ring-out)
                           :grenade-casters (cond-> grenade-casters cast? (conj player-id))
                           :nova-detonators (cond-> nova-detonators detonate? (conj player-id))
                           :player-segments (cond-> player-segments
                                              survived? (assoc player-id segments))})
                        (let [respawned (step-respawn player dt)]
                          {:stepped-players (assoc stepped-players player-id respawned)
                           :grenade-casters grenade-casters
                           :nova-detonators nova-detonators
                           :player-segments (cond-> player-segments
                                              (active-player? respawned)
                                              (assoc player-id [(colisiones/stationary-segment 0 1 respawned)]))})))
                    {:stepped-players {} :grenade-casters [] :nova-detonators []
                     :player-segments {}}
                    players)
         active-owner-ids (set (keys player-segments))
         {:keys [projectiles detonations]}
         (granadas/sweep-projectiles existing-projectiles active-owner-ids
                                     player-segments (:platforms world) bounds dt)
         [live-projectiles next-event-id]
         (spawn-grenades projectiles next-event-id grenade-casters stepped-players bounds)
         targeted-players
         (reduce-kv
           (fn [result player-id player]
             (if (and (active-player? (get players player-id))
                      (active-player? player)
                      (> (:melee-strike-id player 0)
                         (:melee-strike-id (get players player-id) 0)))
               (assoc-in result [player-id :melee-target-ids]
                         (melee-target-ids stepped-players player-id))
               result))
           stepped-players stepped-players)
         melee-events (combate/pending-melee-events targeted-players)
         grenade-events (grenade-blast-events detonations targeted-players)
         [nova-events next-event-id]
         (nova-blast-events next-event-id nova-detonators targeted-players)
         all-events (-> melee-events
                        (into grenade-events)
                        (into nova-events))
         {:keys [players]} (combate/resolve-hits targeted-players
                                                all-events
                                                #{}
                                                simulation-tick)
         after-ledge-hits (reduce-kv
                            (fn [result player-id after-player]
                              (let [before-player (get targeted-players player-id)]
                                (if (and (bordes/on-ledge? before-player)
                                         (not (combate/antiknockback-active? before-player))
                                         (or (> (:accumulated-percentage after-player 0)
                                                (:accumulated-percentage before-player 0))
                                             (not= (:knockback-vx after-player 0)
                                                   (:knockback-vx before-player 0))
                                             (not= (:knockback-vy after-player 0)
                                                   (:knockback-vy before-player 0))))
                                  (assoc result player-id (bordes/clear-ledge-state after-player))
                                  result)))
                            players players)
         resolved-players (mark-resolved-melee-strikes after-ledge-hits melee-events)]
     (cond-> (assoc world :players resolved-players)
       (or (contains? world :projectiles)
           (contains? world :next-event-id)
           (seq live-projectiles)
           (seq grenade-casters)
           (seq nova-detonators))
       (assoc :projectiles live-projectiles :next-event-id next-event-id))))

(defn step
  "Advances one simulation tick and forwards optional hit-attribution tick."
  ([world inputs-by-player dt]
   (step-world world inputs-by-player dt (get-in world [:match :simulation-tick])))
  ([world inputs-by-player dt simulation-tick]
   (step-world world inputs-by-player dt simulation-tick)))
