(ns clojure-arena.combat-test
  (:require [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(defn- close-to? [actual expected]
  #?(:clj (<= (Math/abs (double (- actual expected))) 1e-9)
     :cljs (<= (js/Math.abs (- actual expected)) 1e-9)))

(defn- body [x y & {:as overrides}]
  (merge (assoc (mundo/make-player "#22d3ee" x y) :spawn-locked? false)
         overrides))

(deftest offensive-selection-prioritizes-nova-then-grenade-then-melee
  (is (= :nova (combate/select-offensive-action false {:nova true :grenade true :melee true})))
  (is (= :grenade (combate/select-offensive-action false {:nova false :grenade true :melee true})))
  (is (= :melee (combate/select-offensive-action false {:nova false :grenade false :melee true})))
  (is (nil? (combate/select-offensive-action false {:nova false :grenade false :melee false})))
  (is (nil? (combate/select-offensive-action true {:nova true :grenade true :melee true})))
  (testing "unimplemented nova intention does not block melee while dash and lock do"
    (let [world {:platforms []
                 :players {:attacker (body 100 100 :facing :right)
                           :target (body 140 100)}}
          struck (mundo/step world {:attacker {:attack? true :nova? true}} 0)
          dashed (mundo/step world {:attacker {:attack? true :dash? true}} 0.025)
          locked (mundo/step (assoc-in world [:players :attacker :spawn-locked?] true)
                            {:attacker {:attack? true}} 0)]
      (is (= 1 (get-in struck [:players :attacker :melee-strike-id])))
      (is (= 10 (get-in struck [:players :target :accumulated-percentage])))
      (is (zero? (get-in dashed [:players :attacker :melee-strike-id])))
      (is (zero? (get-in locked [:players :attacker :melee-strike-id]))))))

(deftest heterogeneous-hits-add-percentages-first-and-ignore-order
  (let [players-forward (array-map
                          :attacker-a (body 160 100 :facing :right)
                          :attacker-b (body 260 100 :facing :left)
                          :target (body 200 100 :accumulated-percentage 20
                                        :vx 25 :vy 10 :knockback-vx 15 :knockback-vy 5))
        players-reversed (into (array-map) (reverse (seq players-forward)))
        melee-event {:source-id [:melee :attacker-a 1]
                     :source-kind :melee
                     :owner-id :attacker-a
                     :hits [{:target-id :target
                             :percentage 10
                             :impulse (combate/melee-impulse-spec :right)}]}
        blast-event {:source-id [:blast :attacker-b 1]
                     :source-kind :blast
                     :owner-id :attacker-b
                     :hits [{:target-id :target
                             :percentage 35
                             :impulse {:base-impulse 300 :percentage-scale 4
                                       :dir-x -0.6 :dir-y -0.8 :falloff 0.8}}]}
        r1 (combate/resolve-hits players-forward [melee-event blast-event])
        r2 (combate/resolve-hits players-forward [blast-event melee-event])
        r3 (combate/resolve-hits players-reversed [blast-event melee-event])
        target (get-in r1 [:players :target])]
    (is (= (:players r1) (:players r2) (:players r3)))
    (is (= (:resolved-source-ids r1) (:resolved-source-ids r2) (:resolved-source-ids r3)))
    (is (= 65 (:accumulated-percentage target)))
    ;; Final P = 65 -> melee (316, -237) + blast (-268.8, -358.4) = (47.2, -595.4).
    (is (close-to? (:vx target) (+ 25 47.2)))
    (is (close-to? (:vy target) (+ 10 -595.4)))
    (is (close-to? (:knockback-vx target) (+ 15 47.2)))
    (is (close-to? (:knockback-vy target) (+ 5 -595.4)))
    (is (= [200 100] [(:x target) (:y target)]))))

(deftest simultaneous-multi-attacker-melee-at-fractional-percentage-ignores-order
  (let [entries [[:right-high (body 155 70 :facing :right)]
                 [:right-low (body 155 130 :facing :right)]
                 [:left (body 245 100 :facing :left)]
                 [:target (body 200 100 :accumulated-percentage 39.2)]]
        inputs (into (array-map)
                     (map (fn [[id _]] [id {:attack? true}]) (butlast entries)))
        forward (mundo/step {:platforms [] :players (into (array-map) entries)} inputs 0)
        reversed (mundo/step {:platforms [] :players (into (array-map) (reverse entries))}
                            (into (array-map) (reverse inputs)) 0)]
    (is (= (:players forward) (:players reversed)))
    (is (close-to? 69.2 (get-in forward [:players :target :accumulated-percentage])))))

(deftest sources-consume-once-per-opponent-and-never-replay-after-expiry
  (testing "duplicate targets and duplicate source IDs apply once and do not replay"
    (let [players {:owner (body 100 100)
                   :target (body 140 100)}
          blast-spec {:base-impulse 300 :percentage-scale 4 :dir-x 0.8 :dir-y -0.6 :falloff 1}
          dup-target-event {:source-id [:blast :owner 1]
                            :source-kind :blast
                            :owner-id :owner
                            :hits [{:target-id :target :percentage 35 :impulse blast-spec}
                                   {:target-id :target :percentage 35 :impulse blast-spec}]}
          first-pass (combate/resolve-hits players [dup-target-event dup-target-event])
          replay (combate/resolve-hits (:players first-pass)
                                      [dup-target-event]
                                      (:resolved-source-ids first-pass))
          second-source (assoc dup-target-event :source-id [:blast :owner 2])
          next-pass (combate/resolve-hits (:players first-pass)
                                         [second-source]
                                         (:resolved-source-ids first-pass))]
      (is (= 35 (get-in first-pass [:players :target :accumulated-percentage])))
      (is (= #{[:blast :owner 1]} (:resolved-source-ids first-pass)))
      (is (= (:players first-pass) (:players replay)))
      (is (= 70 (get-in next-pass [:players :target :accumulated-percentage])))))
  (testing "misses, missing targets, self-hits, inactive and immune targets consume the source"
    (let [players {:owner (body 100 100)
                   :immune (body 140 100 :protection-seconds-left 2)
                   :down (body 160 100 :lifecycle :respawning :stocks 2 :respawn-seconds-left 1)}
          spec (combate/melee-impulse-spec :right)
          events [{:source-id [:blast :owner 1] :source-kind :blast :owner-id :owner :hits []}
                  {:source-id [:blast :owner 2] :source-kind :blast :owner-id :owner
                   :hits [{:target-id :missing :percentage 35 :impulse spec}
                          {:target-id :owner :percentage 35 :impulse spec}
                          {:target-id :immune :percentage 35 :impulse spec}
                          {:target-id :down :percentage 35 :impulse spec}]}]
          first-pass (combate/resolve-hits players events)
          exposed-players (-> (:players first-pass)
                              (assoc-in [:immune :protection-seconds-left] 0)
                              (assoc-in [:down :lifecycle] :active)
                              (assoc-in [:down :respawn-seconds-left] 0))
          replay (combate/resolve-hits exposed-players events (:resolved-source-ids first-pass))]
      (is (= #{[:blast :owner 1] [:blast :owner 2]} (:resolved-source-ids first-pass)))
      (is (= #{:owner :immune :down} (set (keys (:players first-pass)))))
      (is (= [0 0 0] (mapv #(get-in first-pass [:players % :accumulated-percentage])
                           [:owner :immune :down])))
      (is (= exposed-players (:players replay))))))

(deftest immunity-precedes-q-on-heterogeneous-hits
  (let [events [{:source-id [:melee :a 1]
                 :source-kind :melee
                 :owner-id :a
                 :hits [{:target-id :target :percentage 10
                         :impulse (combate/melee-impulse-spec :right)}]}
                {:source-id [:blast :b 1]
                 :source-kind :blast
                 :owner-id :b
                 :hits [{:target-id :target :percentage 35
                         :impulse {:base-impulse 300 :percentage-scale 4
                                   :dir-x -0.6 :dir-y -0.8 :falloff 1}}]}]]
    (testing "spawn protection plus Q blocks both percentage and impulse"
      (let [players {:a (body 100 100) :b (body 200 100)
                     :target (body 150 100 :accumulated-percentage 20
                                   :protection-seconds-left 2
                                   :antiknockback-seconds-left 3
                                   :vx 30 :knockback-vx 15)}
            {:keys [players resolved-source-ids]} (combate/resolve-hits players events)]
        (is (= 20 (get-in players [:target :accumulated-percentage])))
        (is (= 30 (get-in players [:target :vx])))
        (is (= 15 (get-in players [:target :knockback-vx])))
        (is (= #{[:melee :a 1] [:blast :b 1]} resolved-source-ids))))
    (testing "active dash plus Q blocks both percentage and impulse"
      (let [players {:a (body 100 100) :b (body 200 100)
                     :target (body 150 100 :accumulated-percentage 20
                                   :dash-ticks-left 3
                                   :antiknockback-seconds-left 3)}
            {:keys [players resolved-source-ids]} (combate/resolve-hits players events)]
        (is (= 20 (get-in players [:target :accumulated-percentage])))
        (is (= [0 0] [(:vx (:target players)) (:knockback-vx (:target players))]))
        (is (= #{[:melee :a 1] [:blast :b 1]} resolved-source-ids))))
    (testing "active Q alone applies combined percentage while suppressing all new impulses"
      (let [players {:a (body 100 100) :b (body 200 100)
                     :target (body 150 100 :accumulated-percentage 20
                                   :antiknockback-seconds-left 3
                                   :vx 30 :vy -10 :knockback-vx 15 :knockback-vy -5)}
            {:keys [players]} (combate/resolve-hits players events)
            target (:target players)]
        (is (= 65 (:accumulated-percentage target)))
        (is (= [30 -10 15 -5]
               ((juxt :vx :vy :knockback-vx :knockback-vy) target)))))))

(deftest mutual-hits-read-the-same-snapshot-and-exclude-owners
  (let [spec-right (combate/melee-impulse-spec :right)
        spec-left (combate/melee-impulse-spec :left)
        players-ab (array-map :a (body 100 100 :facing :right)
                              :b (body 140 100 :facing :left))
        players-ba (array-map :b (:b players-ab) :a (:a players-ab))
        event-a {:source-id [:blast :a 1] :source-kind :blast :owner-id :a
                 :hits [{:target-id :a :percentage 35 :impulse spec-right}
                        {:target-id :b :percentage 35 :impulse spec-right}]}
        event-b {:source-id [:blast :b 1] :source-kind :blast :owner-id :b
                 :hits [{:target-id :a :percentage 35 :impulse spec-left}
                        {:target-id :b :percentage 35 :impulse spec-left}]}
        forward (combate/resolve-hits players-ab [event-a event-b])
        reversed (combate/resolve-hits players-ba [event-b event-a])]
    (is (= (:players forward) (:players reversed)))
    (is (= 35 (get-in forward [:players :a :accumulated-percentage])))
    (is (= 35 (get-in forward [:players :b :accumulated-percentage])))
    (is (close-to? -244 (get-in forward [:players :a :knockback-vx])))
    (is (close-to? 244 (get-in forward [:players :b :knockback-vx])))))
