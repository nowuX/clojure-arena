(ns clojure-arena.projectile-test
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.granadas :as granadas]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(def dt 0.025)
(def bounds {:left -1000 :right 2000 :top -1000 :bottom 1000})
(def floor {:id :floor :type :solid :x 0 :y 100 :width 1200 :height 16})

(defn- close-to? [actual expected]
  (< (abs (- actual expected)) 1e-6))

(defn- body [x & {:as overrides}]
  (merge (assoc (mundo/make-player "#22d3ee" x 84) :spawn-locked? false)
         overrides))

(defn- scene [players & {:keys [platforms blast-bounds]
                         :or {platforms [floor] blast-bounds bounds}}]
  {:blast-bounds blast-bounds
   :platforms platforms
   :players players
   :projectiles []
   :next-event-id 1})

(defn- run-ticks [world inputs]
  (reductions (fn [w input] (mundo/step w input dt)) world inputs))

(deftest spawn-geometry-creation-stillness-and-ballistic-flight
  (testing "spawn offsets, initial velocities, radius, and stillness on creation tick"
    (doseq [[facing sign] [[:right 1] [:left -1]]]
      (let [world (scene {:caster (body 300 :facing facing)})
            cast-world (mundo/step world {:caster {:grenade? true}} dt)
            [grenade] (:projectiles cast-world)]
        (is (= 2 (:next-event-id cast-world)))
        (is (= {:id 1 :kind :grenade :owner-id :caster
                :vx (* sign 320) :vy -260
                :radius 6 :lifetime-seconds-left 1.5}
               (dissoc grenade :x :y)))
        (is (close-to? (+ 300 (* sign 22)) (:x grenade)))
        (is (close-to? 76 (:y grenade))))))
  (testing "flight follows projectile gravity and passes rising through semisolids"
    (let [overhead {:id :overhead :type :semisolid :x 315 :y 68 :width 40 :height 8}
          world (scene {:caster (body 300 :facing :right)
                        :bystander (body 600)}
                       :platforms [floor overhead])
          cast-world (mundo/step world {:caster {:grenade? true}} dt)
          flight-1 (mundo/step cast-world {} dt)
          flight-2 (mundo/step flight-1 {} dt)
          g1 (first (:projectiles flight-1))
          g2 (first (:projectiles flight-2))
          expected-vy1 (+ -260 (* 600 dt))
          expected-x1 (+ 322 (* 320 dt))
          expected-y1 (+ 76 (* expected-vy1 dt))
          expected-vy2 (+ expected-vy1 (* 600 dt))
          expected-x2 (+ expected-x1 (* 320 dt))
          expected-y2 (+ expected-y1 (* expected-vy2 dt))]
      (is (close-to? expected-vy1 (:vy g1)))
      (is (close-to? expected-x1 (:x g1)))
      (is (close-to? expected-y1 (:y g1)))
      (is (close-to? (- 1.5 dt) (:lifetime-seconds-left g1)))
      (is (close-to? expected-vy2 (:vy g2)))
      (is (close-to? expected-x2 (:x g2)))
      (is (close-to? expected-y2 (:y g2)))
      (is (zero? (get-in flight-2 [:players :bystander :accumulated-percentage]))))))

(deftest grenade-detonates-on-expiry-at-60th-flight-tick
  (let [caster-floor {:id :caster-floor :type :solid :x 0 :y 100 :width 340 :height 16}
        far-floor {:id :far-floor :type :solid :x 750 :y 400 :width 300 :height 16}
        world (scene {:caster (body 300 :facing :right)
                      :near (assoc (body 850) :y 384)
                      :far (assoc (body 910) :y 384)}
                     :platforms [caster-floor far-floor])
        worlds (vec (run-ticks world (cons {:caster {:grenade? true}} (repeat 62 {}))))
        at-59 (nth worlds 60)
        at-60 (nth worlds 61)]
    (is (= 1 (count (:projectiles (nth worlds 1)))))
    (is (= 1 (count (:projectiles at-59))))
    (is (close-to? dt (get-in at-59 [:projectiles 0 :lifetime-seconds-left])))
    (is (zero? (get-in at-59 [:players :near :accumulated-percentage])))
    (is (empty? (:projectiles at-60)) "detonated and removed on the 60th flight tick")
    (is (= 35 (get-in at-60 [:players :near :accumulated-percentage])))
    (is (pos? (get-in at-60 [:players :near :knockback-vx])))
    (is (zero? (get-in at-60 [:players :far :accumulated-percentage])))
    (is (zero? (get-in at-60 [:players :far :knockback-vx])))))

(deftest cooldown-lasts-520-ticks-and-locked-or-dashing-requests-spend-nothing
  (let [world (scene {:caster (body 300 :facing :right)})
        worlds (vec (run-ticks world (repeat 522 {:caster {:grenade? true}})))
        casts (keep-indexed (fn [idx w]
                              (when (= mundo/grenade-cooldown
                                       (get-in w [:players :caster :grenade-cooldown-left]))
                                idx))
                            worlds)]
    (is (= [1 521] casts) "accepted on tick 1 and next on tick 521 (520 ticks later)")
    (is (= 3 (:next-event-id (nth worlds 521))))
    (is (= 2 (get-in (nth worlds 521) [:projectiles 0 :id]))))
  (testing "spawn lock and dash reject R without spending cooldown or ending protection"
    (let [locked (mundo/step (scene {:caster (body 300 :spawn-locked? true :protection-seconds-left 2)})
                            {:caster {:grenade? true}} dt)
          dash-start (mundo/step (scene {:caster (body 300 :protection-seconds-left 2)})
                                {:caster {:dash? true :grenade? true}} dt)
          mid-dash (-> (scene {:caster (body 300 :protection-seconds-left 2)})
                       (mundo/step {:caster {:dash? true}} dt)
                       (mundo/step {:caster {:grenade? true}} dt))]
      (doseq [w [locked dash-start mid-dash]]
        (is (empty? (:projectiles w)))
        (is (zero? (get-in w [:players :caster :grenade-cooldown-left])))
        (is (pos? (get-in w [:players :caster :protection-seconds-left])))))))

(deftest one-live-grenade-per-owner-and-deterministic-event-ids
  (testing "a second R is rejected while the owner still has a live grenade"
    (let [first-cast (mundo/step (scene {:a (body 300) :b (body 500)})
                                {:a {:grenade? true}} dt)
          forced-ready (assoc-in first-cast [:players :a :grenade-cooldown-left] 0)
          second-attempt (mundo/step forced-ready {:a {:grenade? true} :b {:grenade? true}} dt)]
      (is (= [1 2] (mapv :id (:projectiles second-attempt))))
      (is (= [:a :b] (mapv :owner-id (:projectiles second-attempt))))
      (is (zero? (get-in second-attempt [:players :a :grenade-cooldown-left]))
          "rejected second R spends no cooldown")))
  (testing "simultaneous casts allocate IDs independent of player map order"
    (let [entries [[:a (body 200)] [:b (body 600)]]
          inputs {:a {:grenade? true} :b {:grenade? true}}
          forward (mundo/step (scene (into (array-map) entries)) inputs dt)
          reversed (mundo/step (scene (into (array-map) (reverse entries))) inputs dt)]
      (is (= forward reversed))
      (is (= [{:owner :a :id 1} {:owner :b :id 2}]
             (mapv (fn [p] {:owner (:owner-id p) :id (:id p)}) (:projectiles forward)))))))

(deftest offensive-priority-prefers-grenade-over-melee-and-falls-back-when-unready
  (let [duel (fn [caster-overrides]
               (scene {:caster (apply body 100 :facing :right (mapcat identity caster-overrides))
                       :target (body 140)}))
        with-r (mundo/step (duel {}) {:caster {:grenade? true :attack? true}} dt)
        cooling-r (mundo/step (duel {:grenade-cooldown-left 5}) {:caster {:grenade? true :attack? true}} dt)
        live-r (-> (duel {})
                   (mundo/step {:caster {:grenade? true}} dt)
                   (assoc-in [:players :caster :grenade-cooldown-left] 0)
                   (assoc-in [:projectiles 0 :x] 500)
                   (mundo/step {:caster {:grenade? true :attack? true}} dt))]
    (is (= 1 (count (:projectiles with-r))))
    (is (zero? (get-in with-r [:players :caster :melee-strike-id])))
    (is (zero? (get-in with-r [:players :target :accumulated-percentage])))
    (is (empty? (:projectiles cooling-r)))
    (is (= 1 (get-in cooling-r [:players :caster :melee-strike-id])))
    (is (= 10 (get-in cooling-r [:players :target :accumulated-percentage])))
    (is (= 1 (count (:projectiles live-r))))
    (is (= 1 (get-in live-r [:players :caster :melee-strike-id])))
    (is (= 10 (get-in live-r [:players :target :accumulated-percentage])))))

(deftest accepted-grenade-ends-spawn-protection-before-same-tick-targeting
  (let [world (scene {:caster (body 140 :protection-seconds-left 2)
                      :attacker (body 100 :facing :right)})
        hit-on-cast (mundo/step world {:caster {:grenade? true} :attacker {:attack? true}} dt)
        rejected-cast (mundo/step (assoc-in world [:players :caster :grenade-cooldown-left] 4)
                                 {:caster {:grenade? true} :attacker {:attack? true}} dt)]
    (is (= 1 (count (:projectiles hit-on-cast))))
    (is (zero? (get-in hit-on-cast [:players :caster :protection-seconds-left])))
    (is (= 10 (get-in hit-on-cast [:players :caster :accumulated-percentage])))
    (is (pos? (get-in hit-on-cast [:players :caster :knockback-vx])))
    (is (empty? (:projectiles rejected-cast)))
    (is (close-to? (- 2 dt) (get-in rejected-cast [:players :caster :protection-seconds-left])))
    (is (zero? (get-in rejected-cast [:players :caster :accumulated-percentage])))))

(deftest strict-whole-circle-blast-bounds-exit-removes-grenades-without-detonation
  (let [tight-bounds {:left -100 :right 400 :top -1000 :bottom 1000}
        make-g (fn [x]
                 {:id 1 :kind :grenade :owner-id :caster
                  :x x :y 0 :vx 320 :vy 0 :radius 6 :lifetime-seconds-left 1.0})
        touching-world (assoc (scene {:caster (body 100)} :blast-bounds tight-bounds)
                              :projectiles [(make-g (- 406 (* 320 dt)))])
        beyond-world (assoc (scene {:caster (body 100)} :blast-bounds tight-bounds)
                            :projectiles [(make-g (- 406.01 (* 320 dt)))])
        after-touch (mundo/step touching-world {} dt)
        after-exit (mundo/step beyond-world {} dt)]
    (is (= 1 (count (:projectiles after-touch)))
        "touching the edge with radius 6 stays inside")
    (is (close-to? 406 (get-in after-touch [:projectiles 0 :x])))
    (is (empty? (:projectiles after-exit))
        "strict whole-circle exit past right + 6 removes without detonation")))

(deftest owner-loss-departure-and-match-finish-remove-grenades-without-detonation
  (testing "owner stock loss removes only that owner's grenade, and exiting casters spawn none"
    (let [small-bounds {:left -100 :right 400 :top -1000 :bottom 1000}
          launched (mundo/step (scene {:a (body 200) :b (body 100)} :blast-bounds small-bounds)
                              {:a {:grenade? true} :b {:grenade? true}} dt)
          moved-out (assoc-in launched [:players :a :x] 450)
          after-loss (mundo/step moved-out {} dt)
          exiting-cast (mundo/step (scene {:a (body 416 :vx 400)} :blast-bounds small-bounds)
                                  {:a {:grenade? true}} dt)]
      (is (= [:b] (mapv :owner-id (:projectiles after-loss))))
      (is (= :respawning (get-in after-loss [:players :a :lifecycle])))
      (is (empty? (:projectiles exiting-cast)))
      (is (= :respawning (get-in exiting-cast [:players :a :lifecycle])))))
  (testing "departure removes only the departed ID's grenade and color reuse cannot inherit it"
    (let [three-entrants (partida/add-player (countdown/entrants) :player-3
                                           (mundo/make-player "#f59e0b" 420 160))
          running (-> (partida/step three-entrants {} 3)
                      (update-in [:players :player-1] assoc :spawn-locked? false)
                      (update-in [:players :player-2] assoc :spawn-locked? false))
          launched (partida/step running {:player-1 {:grenade? true} :player-2 {:grenade? true}} dt)
          observer (partida/add-player launched :player-4 (mundo/make-player "#4ade80" 460 160))
          departed (partida/remove-player observer :player-1)
          reused-cyan (partida/add-player departed :player-5 (mundo/make-player "#22d3ee" 340 160))]
      (is (= :running (get-in departed [:match :phase])))
      (is (= [:player-2] (mapv :owner-id (:projectiles departed))))
      (is (= [:player-2] (mapv :owner-id (:projectiles reused-cyan))))
      (is (esquema/snapshot-message? {:type :snapshot :tick 10 :world reused-cyan}))))
  (testing "match finish clears live grenades on both last-contender and time-limit"
    (let [running (-> (partida/step (countdown/entrants) {} 3)
                      (update-in [:players :player-1] assoc :spawn-locked? false))
          with-grenade (partida/step running {:player-1 {:grenade? true}} dt)
          by-forfeit (partida/remove-player with-grenade :player-2)
          near-timeout (assoc-in with-grenade [:match :time-seconds-left] dt)
          by-timeout (partida/step near-timeout {} dt)]
      (is (= 1 (count (:projectiles with-grenade))))
      (is (= :finished (get-in by-forfeit [:match :phase])))
      (is (empty? (:projectiles by-forfeit)))
      (is (esquema/snapshot-message? {:type :snapshot :tick 11 :world by-forfeit}))
      (is (= :finished (get-in by-timeout [:match :phase])))
      (is (empty? (:projectiles by-timeout)))
      (is (esquema/snapshot-message? {:type :snapshot :tick 12 :world by-timeout})))))
