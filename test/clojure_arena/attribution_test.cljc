(ns clojure-arena.attribution-test
  (:require [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(def dt 0.025)

(defn- running-duel []
  (-> (partida/step (countdown/entrants) {} 3)
      (update-in [:players :player-1] assoc
                 :x 340 :y 264 :vy 0 :spawn-locked? false :protection-seconds-left 0)
      (update-in [:players :player-2] assoc
                 :x 380 :y 264 :vy 0 :spawn-locked? false :protection-seconds-left 0)))

(defn- add-contender [world player-id color x y]
  (let [player (assoc (mundo/make-player color x y)
                      :vy 0 :spawn-locked? false :protection-seconds-left 0)]
    (-> world
        (assoc-in [:players player-id] player)
        (assoc-in [:match :contenders player-id]
                  {:color color :stocks 3 :accumulated-percentage 0
                   :eliminations 0 :self-falls 0 :forfeited? false}))))

(defn- step-n [world n]
  (nth (iterate #(partida/step % {} dt) world) n))

(deftest simulation-tick-counts-only-running-ticks-and-resets-on-rematch
  (let [waiting (partida/add-player (assoc mundo/initial-world :players {} :match partida/initial-match)
                                  :player-1 (mundo/make-player "#22d3ee" 340 160))
        countdown-world (countdown/entrants)
        after-countdown (partida/step countdown-world {} 1)
        started (partida/step (step-n countdown-world 119) {} dt)
        ticked (step-n started 5)
        finished (partida/remove-player ticked :player-2)
        during-intermission (step-n finished 10)
        rematch-countdown (step-n finished 200)
        rematch-started (step-n rematch-countdown 120)]
    (is (= 0 (get-in waiting [:match :simulation-tick])))
    (is (= 0 (get-in after-countdown [:match :simulation-tick])))
    (is (= 0 (get-in started [:match :simulation-tick])))
    (is (= 5 (get-in ticked [:match :simulation-tick])))
    (is (= 5 (get-in during-intermission [:match :simulation-tick]))
        "finished phase freezes simulation-tick")
    (is (= 0 (get-in rematch-countdown [:match :simulation-tick])))
    (is (= 0 (get-in rematch-started [:match :simulation-tick])))))

(deftest exact-320-tick-attribution-cutoff-and-history-rules
  (let [base (running-duel)
        hit-tick-1 (partida/step base {:player-1 {:attack? true}} dt)
        before-cutoff (step-n hit-tick-1 319)
        ;; Next tick increments simulation-tick from 320 -> 321 (age = 321 - 1 = 320).
        at-320-loss (partida/step (assoc-in before-cutoff [:players :player-2 :x] 900) {} dt)
        at-321-ready (step-n hit-tick-1 320)
        ;; Next tick increments simulation-tick from 321 -> 322 (age = 322 - 1 = 321).
        at-321-loss (partida/step (assoc-in at-321-ready [:players :player-2 :x] 900) {} dt)]
    (is (= 1 (get-in hit-tick-1 [:match :simulation-tick])))
    (is (= :player-1 (get-in hit-tick-1 [:players :player-2 :last-hit-by])))
    (is (= 1 (get-in hit-tick-1 [:players :player-2 :last-hit-tick])))
    (is (= 1 (get-in at-320-loss [:match :contenders :player-1 :eliminations])))
    (is (= 0 (get-in at-320-loss [:match :contenders :player-2 :self-falls])))
    (is (= 0 (get-in at-321-loss [:match :contenders :player-1 :eliminations])))
    (is (= 1 (get-in at-321-loss [:match :contenders :player-2 :self-falls])))
    (is (esquema/snapshot-message? {:type :snapshot :tick 1 :world at-320-loss}))
    (is (esquema/snapshot-message? {:type :snapshot :tick 2 :world at-321-loss})))

  (testing "Q-blocked hits record attribution, immune hits do not, E/Q preserve, and respawn clears"
    (let [q-victim (-> (running-duel)
                       (partida/step {:player-2 {:antiknockback? true} :player-1 {:attack? true}} dt))
          q-loss (partida/step (assoc-in q-victim [:players :player-2 :x] 900) {} dt)
          e-and-q-after (-> q-victim
                            (partida/step {:player-2 {:recover? true}} dt)
                            (assoc-in [:players :player-2 :antiknockback-cooldown-left] 0)
                            (assoc-in [:players :player-2 :antiknockback-seconds-left] 0)
                            (partida/step {:player-2 {:antiknockback? true}} dt))
          immune-shielded (-> q-victim
                              (assoc-in [:players :player-2 :protection-seconds-left] 2)
                              (add-contender :player-3 "#f59e0b" 415 264)
                              (update-in [:players :player-3] assoc :facing :left)
                              (partida/step {:player-3 {:attack? true}} dt))
          immune-dashing (-> q-victim
                             (add-contender :player-3 "#f59e0b" 415 264)
                             (update-in [:players :player-3] assoc :facing :left)
                             (partida/step {:player-2 {:dash? true} :player-3 {:attack? true}} dt))
          respawned (step-n q-loss 120)
          after-respawn-fall (partida/step (assoc-in respawned [:players :player-2 :x] 900) {} dt)]
      (is (= 10 (get-in q-victim [:players :player-2 :accumulated-percentage])))
      (is (= :player-1 (get-in q-victim [:players :player-2 :last-hit-by])))
      (is (= 1 (get-in q-loss [:match :contenders :player-1 :eliminations])))
      (is (= [:player-1 1]
             ((juxt :last-hit-by :last-hit-tick) (get-in e-and-q-after [:players :player-2])))
          "E and Q activations preserve existing hit attribution")
      (is (= [:player-1 1]
             ((juxt :last-hit-by :last-hit-tick) (get-in immune-shielded [:players :player-2])))
          "spawn protection prevents recording or overwriting attribution")
      (is (= [:player-1 1]
             ((juxt :last-hit-by :last-hit-tick) (get-in immune-dashing [:players :player-2])))
          "dash immunity prevents recording or overwriting attribution")
      (is (= :active (get-in respawned [:players :player-2 :lifecycle])))
      (is (= [nil nil]
             ((juxt :last-hit-by :last-hit-tick) (get-in respawned [:players :player-2])))
          "respawn clears attribution history")
      (is (= 1 (get-in after-respawn-fall [:match :contenders :player-2 :self-falls])))
      (is (= 1 (get-in after-respawn-fall [:match :contenders :player-1 :eliminations]))))))

(deftest multi-attacker-tiebreak-uses-max-percentage-then-smallest-numeric-player-id
  (testing "larger combined tick damage wins regardless of player-ID order"
    (let [players {:player-1 (assoc (mundo/make-player "#22d3ee" 200 264) :spawn-locked? false)
                   :player-2 (assoc (mundo/make-player "#e11d48" 200 264) :spawn-locked? false)
                   :player-10 (assoc (mundo/make-player "#4ade80" 200 264) :spawn-locked? false)}
          events [{:source-id [:grenade 1] :source-kind :grenade :owner-id :player-1
                   :hits [{:target-id :player-2 :percentage 35
                           :impulse (combate/melee-impulse-spec :right)}]}
                  {:source-id [:melee :player-10 1] :source-kind :melee :owner-id :player-10
                   :hits [{:target-id :player-2 :percentage 10
                           :impulse (combate/melee-impulse-spec :left)}]}
                  {:source-id [:grenade 2] :source-kind :grenade :owner-id :player-10
                   :hits [{:target-id :player-2 :percentage 35
                           :impulse (combate/melee-impulse-spec :left)}]}]
          resolved (:players (combate/resolve-hits players events #{} 7))]
      (is (= :player-10 (get-in resolved [:player-2 :last-hit-by])))
      (is (= 7 (get-in resolved [:player-2 :last-hit-tick])))))

  (testing "exact tie selects smaller numeric suffix (:player-2 < :player-10), independent of map order"
    (let [entries [[:player-10 (assoc (mundo/make-player "#4ade80" 380 264)
                                      :spawn-locked? false :facing :left)]
                   [:player-2 (assoc (mundo/make-player "#e11d48" 310 264)
                                     :spawn-locked? false :facing :right)]
                   [:player-1 (assoc (mundo/make-player "#22d3ee" 345 264)
                                     :spawn-locked? false :protection-seconds-left 0)]]
          inputs {:player-10 {:attack? true} :player-2 {:attack? true}}
          world-a (assoc mundo/initial-world :players (into (array-map) entries))
          world-b (assoc mundo/initial-world :players (into (array-map) (reverse entries)))
          step-a (mundo/step world-a inputs dt 9)
          step-b (mundo/step world-b inputs dt 9)]
      (is (= :player-2 (get-in step-a [:players :player-1 :last-hit-by])))
      (is (= 9 (get-in step-a [:players :player-1 :last-hit-tick])))
      (is (= (:players step-a) (:players step-b))))))

(deftest forfeited-attacker-no-fallback-and-forfeit-awards-neither
  (let [world (-> (running-duel)
                  (add-contender :player-3 "#f59e0b" 415 264)
                  (update-in [:players :player-3] assoc :facing :left))
        hit-by-1 (partida/step (assoc-in world [:players :player-3 :x] 360)
                             {:player-1 {:attack? true}} dt)
        hit-by-2 (partida/step (update-in hit-by-1 [:players :player-2] assoc :facing :left)
                             {:player-2 {:attack? true}} dt)
        forfeited-2 (partida/remove-player hit-by-2 :player-2)
        victim-falls (partida/step (assoc-in forfeited-2 [:players :player-3 :x] 900) {} dt)]
    (is (= :player-2 (get-in forfeited-2 [:players :player-3 :last-hit-by])))
    (is (= 0 (get-in forfeited-2 [:match :contenders :player-1 :eliminations])))
    (is (= 0 (get-in forfeited-2 [:match :contenders :player-2 :self-falls]))
        "forfeiting awards neither elimination nor self-fall")
    (is (= 0 (get-in victim-falls [:match :contenders :player-1 :eliminations]))
        "no fallback to older nonforfeited attacker")
    (is (= 0 (get-in victim-falls [:match :contenders :player-2 :eliminations])))
    (is (= 1 (get-in victim-falls [:match :contenders :player-3 :self-falls])))
    (is (esquema/snapshot-message? {:type :snapshot :tick 10 :world victim-falls}))))

(deftest simultaneous-final-stock-eliminations-and-exiting-attacker-exclusion
  (testing "mutual last-stock ring-outs credit both from pre-loss roster and preserve standings"
    (let [hit-1 (partida/step (running-duel) {:player-1 {:attack? true}} dt)
          hit-2 (partida/step (assoc-in hit-1 [:players :player-2 :facing] :left)
                            {:player-2 {:attack? true}} dt)
          mutual-exit (-> hit-2
                          (assoc-in [:players :player-1 :stocks] 1)
                          (assoc-in [:players :player-2 :stocks] 1)
                          (assoc-in [:players :player-1 :x] 900)
                          (assoc-in [:players :player-2 :x] -120)
                          (partida/step {} dt))
          result (get-in mutual-exit [:match :result])]
      (is (= :finished (get-in mutual-exit [:match :phase])))
      (is (= :no-contenders (:reason result)))
      (is (nil? (:winner-id result)))
      (is (= 1 (get-in mutual-exit [:match :contenders :player-1 :eliminations])))
      (is (= 1 (get-in mutual-exit [:match :contenders :player-2 :eliminations])))
      (is (= [0 0] (mapv :self-falls (:standings result))))
      (is (= [1 1] (mapv :eliminations (:standings result))))
      (is (= mutual-exit (:world (mensajes/decode (pr-str {:type :snapshot :tick 4 :world mutual-exit})))))
      (is (esquema/snapshot-message? {:type :snapshot :tick 4 :world mutual-exit}))))

  (testing "exiting attacker cannot gain credit from pending melee or grenade on its exit tick"
    (let [grenade {:id 1 :kind :grenade :owner-id :player-1
                   :x 865 :y 264 :vx 0 :vy -15 :radius 6 :lifetime-seconds-left 0.025}
          prepared (-> (running-duel)
                       (assoc :projectiles [grenade] :next-event-id 2)
                       (update-in [:players :player-1] assoc :x 900 :facing :left)
                       (update-in [:players :player-2] assoc :x 870 :stocks 1))
          after (partida/step prepared {:player-1 {:attack? true}} dt)]
      (is (= :respawning (get-in after [:players :player-1 :lifecycle])))
      (is (empty? (:projectiles after)))
      (is (= 0 (get-in after [:players :player-2 :accumulated-percentage])))
      (is (nil? (get-in after [:players :player-2 :last-hit-by])))
      (is (= 0 (get-in after [:match :contenders :player-1 :eliminations]))))))

(deftest victory-ranking-remains-unchanged-regardless-of-eliminations
  (let [contenders {:player-1 {:color "#22d3ee" :stocks 2 :accumulated-percentage 56.04
                               :eliminations 9 :self-falls 0 :forfeited? false}
                    :player-2 {:color "#e11d48" :stocks 2 :accumulated-percentage 56.0
                               :eliminations 0 :self-falls 1 :forfeited? false}}
        by-percentage (partida/result-for contenders 0)
        more-stocks (partida/result-for (assoc-in contenders [:player-2 :stocks] 3) 0)
        exact-tie (partida/result-for (assoc-in contenders [:player-1 :accumulated-percentage] 56.0) 0)]
    (is (= :player-2 (:winner-id by-percentage)))
    (is (= :player-2 (:winner-id more-stocks)))
    (is (= :time-limit (:reason exact-tie)))
    (is (nil? (:winner-id exact-tie)))
    (is (= [9 0] (mapv :eliminations (:standings exact-tie))))))
