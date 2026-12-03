(ns clojure-arena.nova-charge-test
  (:require [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.mensajes :as mensajes]
            #?(:clj [clojure-arena.sala :as sala])
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(def dt 0.025)

(defn- close-to? [actual expected]
  (< (abs (- actual expected)) 1e-6))

(defn- body [x & {:as overrides}]
  (merge (assoc (mundo/make-player "#22d3ee" x 264)
                :vy 0 :spawn-locked? false :protection-seconds-left 0)
         overrides))

(defn- add-contender [world player-id color x]
  (let [player (assoc (body x) :color color)]
    (-> world
        (assoc-in [:players player-id] player)
        (assoc-in [:match :contenders player-id]
                  {:color color :stocks 3 :accumulated-percentage 0
                   :eliminations 0 :self-falls 0 :forfeited? false}))))

(defn- step-n [world n]
  (nth (iterate #(partida/step % {} dt) world) n))

(deftest melee-and-grenade-damage-charge-rates-and-caps
  (testing "melee adds +5 dealt per target and +2 received per hit capped at +5 per tick"
    (let [world {:platforms []
                 :players {:attacker (body 300 :facing :right)
                           :t1 (body 340)
                           :t2 (body 350)}}
          single (mundo/step (assoc-in world [:players] {:attacker (body 300 :facing :right)
                                                        :t1 (body 340)})
                            {:attacker {:attack? true}} dt 1)
          double (mundo/step world {:attacker {:attack? true}} dt 1)
          triple-hit (combate/resolve-hits
                       {:a1 (body 260 :facing :right)
                        :a2 (body 260 :facing :right)
                        :a3 (body 260 :facing :right)
                        :target (body 300)}
                       [(combate/melee-hit-event :a1 (assoc (body 260 :facing :right)
                                                           :melee-target-ids #{:target}))
                        (combate/melee-hit-event :a2 (assoc (body 260 :facing :right)
                                                           :melee-target-ids #{:target}))
                        (combate/melee-hit-event :a3 (assoc (body 260 :facing :right)
                                                           :melee-target-ids #{:target}))]
                       #{} 1)]
      (is (close-to? 5 (get-in single [:players :attacker :nova-charge])))
      (is (close-to? 2 (get-in single [:players :t1 :nova-charge])))
      (is (close-to? 10 (get-in double [:players :attacker :nova-charge])))
      (is (close-to? 2 (get-in double [:players :t1 :nova-charge])))
      (is (close-to? 2 (get-in double [:players :t2 :nova-charge])))
      (is (close-to? 5 (get-in triple-hit [:players :target :nova-charge]))
          "received damage charge is capped at +5 per tick")))

  (testing "grenade gives +17.5 dealt single-target, +20 event cap multi-target, and +5 received cap"
    (let [wall {:id :wall :type :solid :x 205 :y 0 :width 10 :height 60}
          grenade {:id 1 :kind :grenade :owner-id :bomber
                   :x 195 :y 50 :vx 800 :vy -15 :radius 6 :lifetime-seconds-left 1.0}
          single-world {:blast-bounds (:blast-bounds mundo/initial-world)
                        :platforms [wall]
                        :players {:bomber (body 400) :t1 (body 200 :y 84)}
                        :projectiles [grenade]
                        :next-event-id 2}
          multi-world (assoc-in single-world [:players :t2] (body 210 :y 84))
          single (mundo/step single-world {} dt 1)
          multi (mundo/step multi-world {} dt 1)
          combined (mundo/step (-> multi-world
                                  (assoc-in [:players :bomber] (body 145 :y 84 :facing :right)))
                              {:bomber {:attack? true}} dt 1)]
      (is (close-to? 17.5 (get-in single [:players :bomber :nova-charge])))
      (is (close-to? 5 (get-in single [:players :t1 :nova-charge])))
      (is (close-to? 20 (get-in multi [:players :bomber :nova-charge]))
          "one grenade source event caps dealt charge at +20 across multiple hits")
      (is (close-to? 5 (get-in multi [:players :t1 :nova-charge])))
      (is (close-to? 5 (get-in multi [:players :t2 :nova-charge])))
      (is (close-to? 25 (get-in combined [:players :bomber :nova-charge]))
          "separate melee (+5) and grenade (+20) events in the same tick sum independently")
      (is (close-to? 5 (get-in combined [:players :t1 :nova-charge]))))))

(deftest q-blocked-hits-charge-normally-while-e-immune-nova-and-idle-grant-none
  (testing "Q-blocked hits grant full dealt and received charge"
    (let [world {:platforms []
                 :players {:attacker (body 300 :facing :right)
                           :q-defender (body 340 :antiknockback-seconds-left 3)}}
          struck (mundo/step world {:attacker {:attack? true}} dt 1)]
      (is (zero? (get-in struck [:players :q-defender :knockback-vx])))
      (is (close-to? 5 (get-in struck [:players :attacker :nova-charge])))
      (is (close-to? 2 (get-in struck [:players :q-defender :nova-charge])))))

  (testing "E healing, immune misses, Nova damage, self-falls, forfeits, and non-running time grant zero"
    (let [waiting (partida/add-player (assoc mundo/initial-world :players {} :match partida/initial-match)
                                    :player-1 (mundo/make-player "#22d3ee" 340 160))
          countdown-stepped (step-n (countdown/entrants) 10)
          started (-> (step-n (countdown/entrants) 120)
                      (update-in [:players :player-1] assoc
                                 :x 340 :y 264 :vy 0 :spawn-locked? false :accumulated-percentage 80)
                      (update-in [:players :player-2] assoc
                                 :x 380 :y 264 :vy 0 :spawn-locked? false :protection-seconds-left 2))
          e-healed (partida/step started {:player-1 {:recover? true}} dt)
          immune-shield (partida/step started {:player-1 {:attack? true}} dt)
          immune-dash (partida/step (assoc-in started [:players :player-2 :protection-seconds-left] 0)
                                  {:player-1 {:attack? true} :player-2 {:dash? true}} dt)
          nova-blast (:players (combate/resolve-hits
                                 {:player-1 (body 300) :player-2 (body 340)}
                                 [{:source-id [:nova 1] :source-kind :nova :owner-id :player-1
                                   :hits [{:target-id :player-2 :percentage 65
                                           :impulse (combate/melee-impulse-spec :right)}]}]
                                 #{} 1))
          self-fall (partida/step (assoc-in immune-shield [:players :player-2 :x] 900) {} dt)
          forfeited (partida/remove-player e-healed :player-2)
          intermission (step-n forfeited 5)]
      (is (close-to? 0 (get-in waiting [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in countdown-stepped [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in e-healed [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in immune-shield [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in immune-shield [:players :player-2 :nova-charge])))
      (is (close-to? 0 (get-in immune-dash [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in immune-dash [:players :player-2 :nova-charge])))
      (is (close-to? 65 (get-in nova-blast [:player-2 :accumulated-percentage])))
      (is (close-to? 0 (get-in nova-blast [:player-1 :nova-charge])))
      (is (close-to? 0 (get-in nova-blast [:player-2 :nova-charge])))
      (is (close-to? 0 (get-in self-fall [:players :player-1 :nova-charge])))
      (is (close-to? 0 (get-in self-fall [:players :player-2 :nova-charge])))
      (is (close-to? 0 (get-in intermission [:players :player-1 :nova-charge]))))))

(deftest elimination-credits-clamp-respawn-persistence-and-match-reset
  (let [started (-> (step-n (countdown/entrants) 120)
                    (update-in [:players :player-1] assoc
                               :x 340 :y 264 :vy 0 :spawn-locked? false :protection-seconds-left 0)
                    (update-in [:players :player-2] assoc
                               :x 380 :y 264 :vy 0 :spawn-locked? false :protection-seconds-left 0)
                    (add-contender :player-3 "#f59e0b" 415))
        hit-2 (partida/step started {:player-1 {:attack? true}} dt)
        hit-3 (-> hit-2
                  (assoc-in [:players :player-1 :x] 395)
                  (assoc-in [:players :player-1 :melee-cooldown-left] 0)
                  (partida/step {:player-1 {:attack? true}} dt))
        double-ko (-> hit-3
                      (assoc-in [:players :player-2 :x] 900)
                      (assoc-in [:players :player-3 :x] 900)
                      (partida/step {} dt))
        clamped (-> double-ko
                    (assoc-in [:players :player-1 :nova-charge] 92)
                    (assoc-in [:players :player-1 :x] 340)
                    (assoc-in [:players :player-2 :stocks] 1)
                    (assoc-in [:players :player-2 :lifecycle] :active)
                    (assoc-in [:players :player-2 :respawn-seconds-left] 0)
                    (assoc-in [:players :player-2 :last-hit-by] :player-1)
                    (assoc-in [:players :player-2 :last-hit-tick] 1)
                    (assoc-in [:players :player-2 :x] 900)
                    (partida/step {} dt))
        respawning-attacker (-> started
                                (assoc-in [:players :player-2 :last-hit-by] :player-1)
                                (assoc-in [:players :player-2 :last-hit-tick] 1)
                                (assoc-in [:players :player-1 :nova-charge] 42.5)
                                (assoc-in [:players :player-1 :grenade-cooldown-left] 9)
                                (assoc-in [:players :player-1 :x] 900)
                                (partida/step {} dt)
                                (assoc-in [:players :player-2 :x] 900)
                                (partida/step {} dt))
        attacker-respawned (step-n respawning-attacker 119)
        finished (partida/remove-player clamped :player-3)
        rematch-reset (step-n finished 200)
        rematch-start (step-n rematch-reset 120)]
    (is (close-to? 40 (get-in double-ko [:players :player-1 :nova-charge]))
        "+5 melee on player-2, +5 melee on player-3, and +30 for two credited eliminations")
    (is (close-to? 100 (get-in clamped [:players :player-1 :nova-charge]))
        "charge is clamped strictly at 100")
    (is (= :respawning (get-in respawning-attacker [:players :player-1 :lifecycle])))
    (is (close-to? 57.5 (get-in respawning-attacker [:players :player-1 :nova-charge]))
        "a respawning contender still receives +15 elimination charge")
    (is (= :active (get-in attacker-respawned [:players :player-1 :lifecycle])))
    (is (close-to? 57.5 (get-in attacker-respawned [:players :player-1 :nova-charge]))
        "nova-charge persists across respawn while cooldowns reset")
    (is (zero? (get-in attacker-respawned [:players :player-1 :grenade-cooldown-left])))
    (is (esquema/snapshot-message? {:type :snapshot :tick 10 :world clamped}))
    (is (= clamped (:world (mensajes/decode (pr-str {:type :snapshot :tick 10 :world clamped})))))
    (is (zero? (get-in rematch-reset [:players :player-1 :nova-charge])))
    (is (zero? (get-in rematch-start [:players :player-1 :nova-charge]))))

  #?(:clj
     (testing "a reconnecting client reusing a color starts with 0 charge"
       (let [joined (-> sala/initial-room
                        (sala/apply-room-message {:type :join :connection-token :conn-a}) :room
                        (sala/apply-room-message {:type :join :connection-token :conn-b}) :room
                        (assoc-in [:world :players :player-1 :nova-charge] 75))
             after-leave (:room (sala/apply-room-message joined {:type :leave :connection-token :conn-a}))
             rejoined (:room (sala/apply-room-message after-leave {:type :join :connection-token :conn-c}))]
         (is (= :cyan (get-in rejoined [:members :conn-c :color])))
         (is (= 0 (get-in rejoined [:world :players :player-3 :nova-charge])))))))
