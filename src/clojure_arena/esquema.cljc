(ns clojure-arena.esquema
  (:require [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.bordes :as bordes]
            [clojure-arena.partida :as partida]
            [clojure-arena.granadas :as granadas]))

(def safe-integer-maximum 9007199254740991)

(def platform-fields #{:id :type :x :y :width :height :color})
(def player-fields #{:x :y :vx :vy :knockback-vx :knockback-vy
                     :stocks :lifecycle
                     :spawn-x :spawn-y :respawn-seconds-left :protection-seconds-left
                     :facing :spawn-locked? :air-jumps-left
                     :drop-through-platform-id :melee-cooldown-left
                     :melee-strike-id :melee-resolved-strike-id
                     :melee-target-ids :accumulated-percentage :radius :color
                     :dash-ticks-left :dash-cooldown-left :dash-stopped?
                     :antiknockback-seconds-left :antiknockback-cooldown-left
                     :antiknockback-buffered? :recover-cooldown-left :recover-buffered?
                     :grenade-cooldown-left :nova-charge :nova-windup-ticks-left
                     :ledge-side :ledge-hang-ticks-left :ledge-climb-ticks-left
                     :ledge-grab-available?
                     :last-hit-by :last-hit-tick})
(def projectile-fields #{:id :kind :owner-id :x :y :vx :vy :radius :lifetime-seconds-left})

(defn- safe-nonnegative-integer? [value]
  #?(:clj (and (integer? value)
               (<= 0 value safe-integer-maximum))
     :cljs (and (number? value)
                (js/Number.isSafeInteger value)
                (<= 0 value safe-integer-maximum))))

(defn- finite-number? [value]
  (and (number? value)
       #?(:clj (Double/isFinite (double value))
          :cljs (js/Number.isFinite value))))

(defn- player-id? [value]
  (and (keyword? value)
       (nil? (namespace value))
       (re-matches #"player-[1-9][0-9]*" (name value))))

(defn- platform-id? [value]
  (and (keyword? value)
       (nil? (namespace value))))

(defn- color? [value]
  (and (string? value)
       (re-matches #"#[0-9A-Fa-f]{6}" value)))

(defn- platform? [platform]
  (and (map? platform)
       (= platform-fields (set (keys platform)))
       (platform-id? (:id platform))
       (contains? #{:solid :semisolid} (:type platform))
       (every? finite-number? (map platform [:x :y :width :height]))
       (pos? (:width platform))
       (pos? (:height platform))
       (color? (:color platform))))

(defn- blast-bounds? [bounds]
  (and (map? bounds)
       (= #{:left :right :top :bottom} (set (keys bounds)))
       (every? finite-number? (vals bounds))
       (< (:left bounds) (:right bounds))
       (< (:top bounds) (:bottom bounds))))

(defn- stock-state? [player]
  (let [stocks (:stocks player)
        respawn (:respawn-seconds-left player)
        protection (:protection-seconds-left player)]
    (and (safe-nonnegative-integer? stocks)
         (<= stocks 3)
         (finite-number? respawn)
         (finite-number? protection)
         (<= 0 respawn 3)
         (<= 0 protection 2)
         (case (:lifecycle player)
           :waiting (and (zero? stocks) (zero? respawn) (zero? protection))
           :active (and (pos? stocks) (zero? respawn))
           :respawning (and (pos? stocks) (pos? respawn) (zero? protection))
           :eliminated (and (zero? stocks) (zero? respawn) (zero? protection))
           false))))

(defn- dash-state? [player]
  (let [ticks-left (:dash-ticks-left player)
        cooldown (:dash-cooldown-left player)]
    (and (safe-nonnegative-integer? ticks-left)
         (<= ticks-left mundo/dash-ticks)
         (finite-number? cooldown)
         (<= 0 cooldown mundo/dash-cooldown)
         (boolean? (:dash-stopped? player))
         (or (zero? ticks-left) (= :active (:lifecycle player)))
         (or (pos? ticks-left) (not (:dash-stopped? player))))))

(defn- antiknockback-state? [player]
  (let [seconds-left (:antiknockback-seconds-left player)
        cooldown (:antiknockback-cooldown-left player)
        buffered? (:antiknockback-buffered? player)]
    (and (finite-number? seconds-left)
         (<= 0 seconds-left mundo/antiknockback-duration)
         (finite-number? cooldown)
         (<= 0 cooldown mundo/antiknockback-cooldown)
         (boolean? buffered?)
         (or (zero? seconds-left) (= :active (:lifecycle player)))
         (or (not buffered?) (pos? (:dash-ticks-left player 0))))))

(defn- recover-state? [player]
  (let [cooldown (:recover-cooldown-left player)
        buffered? (:recover-buffered? player)]
    (and (finite-number? cooldown)
         (<= 0 cooldown mundo/recover-cooldown)
         (boolean? buffered?)
         (or (not buffered?) (pos? (:dash-ticks-left player 0))))))

(defn- grenade-state? [player]
  (let [cooldown (:grenade-cooldown-left player)]
    (and (finite-number? cooldown)
         (<= 0 cooldown granadas/grenade-cooldown))))

(defn- nova-state? [player]
  (let [charge (:nova-charge player)
        windup (:nova-windup-ticks-left player)]
    (and (finite-number? charge)
         (<= 0 charge combate/nova-charge-max)
         (or (zero? charge) (not= :waiting (:lifecycle player)))
         (safe-nonnegative-integer? windup)
         (<= windup mundo/nova-windup-ticks)
         (or (zero? windup) (= :active (:lifecycle player))))))

(defn- ledge-state? [player]
  (let [side (:ledge-side player)
        hang-ticks (:ledge-hang-ticks-left player)
        climb-ticks (:ledge-climb-ticks-left player)
        grab-available? (:ledge-grab-available? player)]
    (and (contains? #{nil :left :right} side)
         (safe-nonnegative-integer? hang-ticks)
         (<= hang-ticks bordes/hang-ticks)
         (safe-nonnegative-integer? climb-ticks)
         (<= climb-ticks bordes/climb-total-ticks)
         (boolean? grab-available?)
         (if (some? side)
           (and (= :active (:lifecycle player))
                (not grab-available?)
                (or (pos? hang-ticks) (pos? climb-ticks))
                (not (and (pos? hang-ticks) (pos? climb-ticks))))
           (and (zero? hang-ticks) (zero? climb-ticks))))))

(defn- player? [player semisolid-platform-ids]
  (let [drop-through-id (:drop-through-platform-id player)]
    (and (map? player)
         (= player-fields (set (keys player)))
         (stock-state? player)
         (dash-state? player)
         (antiknockback-state? player)
         (recover-state? player)
         (grenade-state? player)
         (nova-state? player)
         (ledge-state? player)
         (every? finite-number?
                 (map player [:x :y :spawn-x :spawn-y :vx :vy :knockback-vx :knockback-vy
                              :melee-cooldown-left :accumulated-percentage
                              :radius]))
         (pos? (:radius player))
         (not (neg? (:melee-cooldown-left player)))
         (not (neg? (:accumulated-percentage player)))
         (safe-nonnegative-integer? (:air-jumps-left player))
         (safe-nonnegative-integer? (:melee-strike-id player))
         (safe-nonnegative-integer? (:melee-resolved-strike-id player))
         (contains? #{:left :right} (:facing player))
         (boolean? (:spawn-locked? player))
         (or (nil? drop-through-id)
             (contains? semisolid-platform-ids drop-through-id))
         (set? (:melee-target-ids player))
         (every? player-id? (:melee-target-ids player))
         (color? (:color player)))))

(defn- contender-state? [contender]
  (and (map? contender)
       (= #{:color :stocks :accumulated-percentage :forfeited? :eliminations :self-falls}
          (set (keys contender)))
       (color? (:color contender))
       (safe-nonnegative-integer? (:stocks contender))
       (<= (:stocks contender) 3)
       (finite-number? (:accumulated-percentage contender))
       (not (neg? (:accumulated-percentage contender)))
       (boolean? (:forfeited? contender))
       (safe-nonnegative-integer? (:eliminations contender))
       (safe-nonnegative-integer? (:self-falls contender))))

(defn- roster-matches-players? [contenders players]
  (and (every? (fn [[player-id contender]]
                 (if (:forfeited? contender)
                   (not (contains? players player-id))
                   (let [player (get players player-id)]
                     (and player
                          (not= :waiting (:lifecycle player))
                          (= (select-keys contender [:color :stocks :accumulated-percentage])
                             (select-keys player [:color :stocks :accumulated-percentage]))))))
               contenders)
       (every? (fn [[player-id player]]
                 (or (contains? contenders player-id) (= :waiting (:lifecycle player))))
               players)))

(defn- result-state? [result contenders time-seconds-left]
  (let [standings (:standings result)]
    (and (map? result)
         (= #{:reason :winner-id :winner-color :standings} (set (keys result)))
         (contains? #{:last-contender :no-contenders :time-limit} (:reason result))
         (or (and (nil? (:winner-id result)) (nil? (:winner-color result)))
             (and (player-id? (:winner-id result)) (color? (:winner-color result))))
         (vector? standings)
         (= (count contenders) (count standings))
         (every? (fn [standing]
                   (and (map? standing)
                        (player-id? (:player-id standing))
                        (contender-state? (dissoc standing :player-id))))
                 standings)
         (= (set (keys contenders)) (set (map :player-id standings)))
         (every? (fn [{:keys [player-id forfeited?] :as standing}]
                   (let [current (get contenders player-id)]
                     (and (= (select-keys standing [:color :stocks :accumulated-percentage
                                                    :eliminations :self-falls])
                             (select-keys current [:color :stocks :accumulated-percentage
                                                   :eliminations :self-falls]))
                          (or (not forfeited?) (:forfeited? current)))))
                 standings)
         (let [captured (into {} (map (fn [standing]
                                       [(:player-id standing) (dissoc standing :player-id)]))
                              standings)]
           (= result (partida/result-for captured time-seconds-left))))))

(defn- match-state? [match-state players]
  (let [{:keys [id phase countdown-seconds-left time-seconds-left
                intermission-seconds-left simulation-tick result contenders]} match-state]
    (and (map? match-state)
         (= #{:id :phase :countdown-seconds-left :time-seconds-left
              :intermission-seconds-left :simulation-tick :result :contenders}
            (set (keys match-state)))
         (safe-nonnegative-integer? id)
         (contains? #{:waiting :countdown :running :finished} phase)
         (finite-number? countdown-seconds-left)
         (<= 0 countdown-seconds-left 3)
         (finite-number? time-seconds-left)
         (<= 0 time-seconds-left partida/duration)
         (finite-number? intermission-seconds-left)
         (<= 0 intermission-seconds-left partida/intermission-duration)
         (safe-nonnegative-integer? simulation-tick)
         (if (= :finished phase)
           (pos? intermission-seconds-left)
           (zero? intermission-seconds-left))
         (map? contenders)
         (every? player-id? (keys contenders))
         (every? contender-state? (vals contenders))
         (case phase
           :waiting (and (zero? countdown-seconds-left) (zero? time-seconds-left)
                         (zero? simulation-tick)
                         (nil? result) (empty? contenders)
                         (< (count players) 2)
                         (every? #(= :waiting (:lifecycle %)) (vals players)))
           :countdown (and (pos? countdown-seconds-left) (zero? time-seconds-left)
                           (zero? simulation-tick)
                           (nil? result) (empty? contenders)
                           (<= 2 (count players) 4)
                           (every? #(= :waiting (:lifecycle %)) (vals players)))
           :running (and (pos? id) (zero? countdown-seconds-left)
                         (pos? time-seconds-left) (nil? result)
                         (<= 2 (count contenders) 4)
                         (roster-matches-players? contenders players))
           :finished (and (pos? id) (zero? countdown-seconds-left)
                          (<= 2 (count contenders) 4)
                          (roster-matches-players? contenders players)
                          (result-state? result contenders time-seconds-left))
           false))))

(defn- attribution-state? [player-id player match-state]
  (let [by (:last-hit-by player)
        hit-tick (:last-hit-tick player)]
    (or (and (nil? by) (nil? hit-tick))
        (and (not= :waiting (:lifecycle player))
             (player-id? by)
             (not= by player-id)
             (contains? (:contenders match-state) by)
             (safe-nonnegative-integer? hit-tick)
             (<= hit-tick (:simulation-tick match-state))))))

(defn- projectile? [projectile players match-state next-event-id]
  (let [id (:id projectile)
        owner-id (:owner-id projectile)
        owner (get players owner-id)
        contender (get-in match-state [:contenders owner-id])
        life (:lifetime-seconds-left projectile)]
    (and (map? projectile)
         (= projectile-fields (set (keys projectile)))
         (safe-nonnegative-integer? id)
         (pos? id)
         (< id next-event-id)
         (= :grenade (:kind projectile))
         (player-id? owner-id)
         (= :active (:lifecycle owner))
         (some? contender)
         (not (:forfeited? contender))
         (every? finite-number? (map projectile [:x :y :vx :vy]))
         (finite-number? (:radius projectile))
         (== granadas/grenade-radius (:radius projectile))
         (finite-number? life)
         (pos? life)
         (<= life granadas/grenade-lifetime))))

(defn snapshot-message? [message]
  (and (map? message)
       (= #{:type :tick :world} (set (keys message)))
       (= :snapshot (:type message))
       (safe-nonnegative-integer? (:tick message))
       (let [world (:world message)
             platforms (when (map? world) (:platforms world))
             players (when (map? world) (:players world))
             projectiles (when (map? world) (:projectiles world))
             next-event-id (when (map? world) (:next-event-id world))
             match-state (when (map? world) (:match world))
             platform-ids (when (vector? platforms)
                            (set (map :id platforms)))
             semisolid-platform-ids (when (vector? platforms)
                                      (set (map :id
                                                (filter #(= :semisolid (:type %))
                                                        platforms))))]
         (and (map? world)
              (= #{:blast-bounds :platforms :players :projectiles :next-event-id :match}
                 (set (keys world)))
              (blast-bounds? (:blast-bounds world))
              (vector? platforms)
              (every? platform? platforms)
              (= (count platform-ids) (count platforms))
              (map? players)
              (<= (count players) 4)
              (every? player-id? (keys players))
              (every? #(player? % semisolid-platform-ids) (vals players))
              (safe-nonnegative-integer? next-event-id)
              (pos? next-event-id)
              (vector? projectiles)
              (match-state? match-state players)
              (every? (fn [[player-id player]]
                        (attribution-state? player-id player match-state))
                      players)
              (if (= :running (:phase match-state))
                (and (every? #(projectile? % players match-state next-event-id) projectiles)
                     (= (count projectiles) (count (set (map :id projectiles))))
                     (= (count projectiles) (count (set (map :owner-id projectiles)))))
                (and (empty? projectiles)
                     (every? #(zero? (:nova-windup-ticks-left %)) (vals players))
                     (every? #(nil? (:ledge-side %)) (vals players))))))))
