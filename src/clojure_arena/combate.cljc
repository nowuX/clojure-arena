(ns clojure-arena.combate)

(def melee-hit-percentage 10)
(def melee-knockback-config
  {:base-impulse 200 :percentage-scale 3})
(def offensive-priority [:nova :grenade :melee])
(def radial-upward-bias 0.35)
(def radial-falloff-factor 0.4)
(def nova-charge-max 100)
(def nova-dealt-charge-rate 0.5)
(def nova-dealt-event-cap 20)
(def nova-received-charge-rate 0.2)
(def nova-received-tick-cap 5)
(def nova-elimination-charge 15)
(def damage-charge-source-kinds #{:melee :grenade})

(defn clamp-nova-charge [value]
  (max 0 (min nova-charge-max value)))

(defn add-nova-charge [player delta]
  (if (and (map? player) (pos? (or delta 0)))
    (update player :nova-charge #(clamp-nova-charge (+ (or % 0) delta)))
    player))

(defn sqrt [value]
  #?(:clj (Math/sqrt value)
     :cljs (js/Math.sqrt value)))

(defn player-id-number
  "Extracts the positive integer suffix from canonical :player-N IDs, or nil."
  [player-id]
  (when (and (keyword? player-id) (nil? (namespace player-id)))
    (when-let [[_ digits] (re-matches #"player-([1-9][0-9]*)" (name player-id))]
      #?(:clj (Long/parseLong digits)
         :cljs (js/parseInt digits 10)))))

(defn- attribution-owner-order [owner-id]
  (if-let [number (player-id-number owner-id)]
    [0 number]
    [1 (pr-str owner-id)]))

(defn- to-double [value]
  #?(:clj (double value)
     :cljs value))

(defn select-attribution-owner
  "Chooses the opponent whose hits added the most percentage this tick, breaking
  exact ties by smaller numeric :player-N suffix."
  [hits]
  (->> hits
       (reduce (fn [totals {:keys [owner-id percentage]}]
                 (if (and (some? owner-id) (pos? (or percentage 0)))
                   (update totals owner-id (fnil + 0) percentage)
                   totals))
               {})
       (sort-by (fn [[owner-id total]]
                  [(- (to-double total)) (attribution-owner-order owner-id)]))
       ffirst))

(defn select-offensive-action
  "Returns at most one eligible offensive action keyword using Nova > grenade >
  melee priority, or nil when offensive actions are blocked."
  [blocked? eligible]
  (when-not blocked?
    (first (filter eligible offensive-priority))))

(defn active-target? [player]
  (and (map? player) (= :active (:lifecycle player :active))))

(defn immune-target?
  "Spawn protection and an active dash both block percentage and impulse."
  [player]
  (and (active-target? player)
       (or (pos? (:protection-seconds-left player 0))
           (pos? (:dash-ticks-left player 0)))))

(defn antiknockback-active?
  "Q suppresses new hit impulses while still allowing percentage gains."
  [player]
  (and (active-target? player)
       (pos? (:antiknockback-seconds-left player 0))))

(defn melee-impulse-spec
  "Builds an impulse descriptor for one melee facing."
  ([facing]
   (melee-impulse-spec facing melee-knockback-config))
  ([facing {:keys [base-impulse percentage-scale]}]
   (case facing
     :right {:base-impulse base-impulse :percentage-scale percentage-scale
             :dir-x 0.8 :dir-y -0.6 :falloff 1}
     :left {:base-impulse base-impulse :percentage-scale percentage-scale
            :dir-x -0.8 :dir-y -0.6 :falloff 1}
     {:base-impulse 0 :percentage-scale 0 :dir-x 0 :dir-y 0 :falloff 1})))

(defn hit-impulse
  "Computes {:dvx :dvy} for one impulse spec using the target's final tick
  percentage."
  [{:keys [base-impulse percentage-scale dir-x dir-y falloff]
    :or {base-impulse 0 percentage-scale 0 dir-x 0 dir-y 0 falloff 1}}
   post-hit-percentage]
  (let [magnitude (* (+ base-impulse (* percentage-scale post-hit-percentage))
                     falloff)]
    {:dvx (* dir-x magnitude)
     :dvy (* dir-y magnitude)}))

(defn radial-impulse-spec
  "Computes radial upward-biased impulse parameters for a blast centered at
  `center`. When `d` is zero, falls back to the owner's facing launch vector
  without division by zero."
  [center target owner-facing
   {:keys [radius base-impulse percentage-scale falloff-factor]
    :or {falloff-factor radial-falloff-factor}}]
  (let [dx (- (:x target) (:x center))
        dy (- (:y target) (:y center))
        d (sqrt (+ (* dx dx) (* dy dy)))]
    (if (<= d 1e-12)
      (let [sign (if (= :left owner-facing) -1 1)]
        {:base-impulse base-impulse
         :percentage-scale percentage-scale
         :dir-x (* 0.8 sign)
         :dir-y -0.6
         :falloff 1})
      (let [biased-y (- dy (* radial-upward-bias d))
            length (sqrt (+ (* dx dx) (* biased-y biased-y)))
            falloff (- 1 (* falloff-factor (/ d radius)))]
        {:base-impulse base-impulse
         :percentage-scale percentage-scale
         :dir-x (/ dx length)
         :dir-y (/ biased-y length)
         :falloff falloff}))))

(defn radial-blast-event
  "Builds one radial explosion source event for active non-owner targets
  within inclusive center-to-center `radius`."
  [{:keys [source-id source-kind owner-id center radius percentage
           base-impulse percentage-scale falloff-factor]
    :or {falloff-factor radial-falloff-factor}}
   players]
  (let [owner-facing (:facing (get players owner-id) :right)
        radius-sq (* radius radius)
        spec-config {:radius radius
                     :base-impulse base-impulse
                     :percentage-scale percentage-scale
                     :falloff-factor falloff-factor}
        hits (->> players
                  (sort-by (comp pr-str key))
                  (keep (fn [[target-id target]]
                          (when (and (not= target-id owner-id)
                                     (active-target? target))
                            (let [dx (- (:x target) (:x center))
                                  dy (- (:y target) (:y center))]
                              (when (<= (+ (* dx dx) (* dy dy)) radius-sq)
                                {:target-id target-id
                                 :percentage percentage
                                 :impulse (radial-impulse-spec
                                            center target owner-facing spec-config)})))))
                  vec)]
    {:source-id source-id
     :source-kind source-kind
     :owner-id owner-id
     :hits hits}))

(defn melee-knockback-impulse
  ([facings post-hit-percentage]
   (melee-knockback-impulse facings post-hit-percentage melee-knockback-config))
  ([facings post-hit-percentage {:keys [base-impulse percentage-scale]}]
   ;; Count directions before scaling so hit order cannot change the sum.
   (let [directions (frequencies facings)
         right (get directions :right 0)
         left (get directions :left 0)
         magnitude (+ base-impulse (* percentage-scale post-hit-percentage))]
     {:dvx (* (- right left) 0.8 magnitude)
      :dvy (* (+ right left) -0.6 magnitude)})))

(defn melee-hit-event
  "Creates one source event for an attacker's pending melee strike."
  ([attacker-id attacker]
   (melee-hit-event attacker-id attacker melee-knockback-config))
  ([attacker-id attacker knockback-config]
   (let [spec (melee-impulse-spec (:facing attacker) knockback-config)]
     {:source-id [:melee attacker-id (:melee-strike-id attacker 0)]
      :source-kind :melee
      :owner-id attacker-id
      :hits (mapv (fn [target-id]
                    {:target-id target-id
                     :percentage melee-hit-percentage
                     :impulse spec})
                  (sort-by pr-str (:melee-target-ids attacker)))})))

(defn pending-melee-events
  "Builds pending melee hit events from active attackers whose current strike has
  not been resolved."
  [players]
  (->> players
       (filter (fn [[_ attacker]]
                 (and (active-target? attacker)
                      (> (:melee-strike-id attacker 0)
                         (:melee-resolved-strike-id attacker 0)))))
       (sort-by (comp pr-str key))
       (mapv (fn [[attacker-id attacker]]
               (melee-hit-event attacker-id attacker)))))

(defn- unique-fresh-events [events resolved-source-ids]
  (let [resolved (set resolved-source-ids)]
    (->> events
         (remove #(contains? resolved (:source-id %)))
         (sort-by (comp pr-str :source-id))
         (reduce (fn [{:keys [seen result] :as state} event]
                   (let [source-id (:source-id event)]
                     (if (contains? seen source-id)
                       state
                       {:seen (conj seen source-id)
                        :result (conj result event)})))
                 {:seen #{} :result []})
         :result)))

(defn- eligible-target? [players owner-id target-id]
  (let [target (get players target-id)]
    (and (some? target-id)
         (not= target-id owner-id)
         (active-target? target)
         (not (immune-target? target)))))

(defn- collect-target-hits [players fresh-events]
  (reduce
    (fn [hits-by-target {:keys [source-id source-kind owner-id hits]}]
      (let [unique-hits
            (reduce (fn [acc {:keys [target-id] :as hit}]
                      (if (or (contains? acc target-id)
                              (not (eligible-target? players owner-id target-id)))
                        acc
                        (assoc acc target-id
                               (assoc hit
                                      :source-id source-id
                                      :source-kind source-kind
                                      :owner-id owner-id))))
                    {}
                    (sort-by (comp pr-str :target-id) hits))]
        (reduce-kv (fn [acc target-id hit]
                     (update acc target-id (fnil conj []) hit))
                   hits-by-target
                   unique-hits)))
    {}
    fresh-events))

(defn- sum-impulses [hits final-percentage]
  (reduce (fn [[acc-vx acc-vy] hit]
            (let [{:keys [dvx dvy]} (hit-impulse (:impulse hit) final-percentage)]
              [(+ acc-vx dvx) (+ acc-vy dvy)]))
          [0 0]
          hits))

(defn- damage-charge-hit? [hit]
  (and (contains? damage-charge-source-kinds (:source-kind hit))
       (pos? (:percentage hit 0))))

(defn- dealt-charge-by-owner [hits-by-target]
  (->> (vals hits-by-target)
       (mapcat identity)
       (filter damage-charge-hit?)
       (group-by :source-id)
       (sort-by (comp pr-str key))
       (reduce (fn [totals [_ event-hits]]
                 (let [owner-id (:owner-id (first event-hits))
                       event-charge (min nova-dealt-event-cap
                                         (* (reduce + 0 (map :percentage event-hits))
                                            nova-dealt-charge-rate))]
                   (update totals owner-id (fnil + 0) event-charge)))
               {})))

(defn- received-charge-for-target [hits]
  (let [total-pct (reduce + 0 (map :percentage (filter damage-charge-hit? hits)))]
    (min nova-received-tick-cap (* total-pct nova-received-charge-rate))))

(defn- apply-target-hits [target hits simulation-tick]
  (let [final-percentage (reduce + (:accumulated-percentage target 0)
                                 (map #(:percentage % 0) hits))
        attribution-owner (when (some? simulation-tick)
                            (select-attribution-owner hits))
        updated (if (antiknockback-active? target)
                  (assoc target :accumulated-percentage final-percentage)
                  (let [[dvx dvy] (sum-impulses hits final-percentage)]
                    (-> target
                        (assoc :accumulated-percentage final-percentage)
                        (update :vx (fnil + 0) dvx)
                        (update :vy (fnil + 0) dvy)
                        (update :knockback-vx (fnil + 0) dvx)
                        (update :knockback-vy (fnil + 0) dvy))))
        with-charge (add-nova-charge updated (received-charge-for-target hits))]
    (if attribution-owner
      (assoc with-charge
             :last-hit-by attribution-owner
             :last-hit-tick simulation-tick)
      with-charge)))

(defn resolve-hits
  "Resolves heterogeneous post-movement hit events over one shared snapshot.
  Adds all eligible percentages first, computes each hit's impulse at the
  target's final tick percentage, sums impulses by axis, records hit
  attribution when `simulation-tick` is provided, accumulates damage-based Nova
  charge, and marks every fresh source event resolved."
  ([players events]
   (resolve-hits players events #{} nil))
  ([players events resolved-source-ids]
   (resolve-hits players events resolved-source-ids nil))
  ([players events resolved-source-ids simulation-tick]
   (let [fresh-events (unique-fresh-events events resolved-source-ids)
         hits-by-target (collect-target-hits players fresh-events)
         after-targets (reduce-kv (fn [result target-id hits]
                                    (update result target-id apply-target-hits
                                            hits simulation-tick))
                                  players
                                  hits-by-target)
         dealt-charges (dealt-charge-by-owner hits-by-target)
         updated-players (reduce-kv (fn [result owner-id delta]
                                      (if (active-target? (get result owner-id))
                                        (update result owner-id add-nova-charge delta)
                                        result))
                                    after-targets
                                    dealt-charges)]
     {:players updated-players
      :resolved-source-ids (into (set resolved-source-ids)
                                 (map :source-id fresh-events))})))
