(ns clojure-arena.respawn-delay-test
  (:require [clojure-arena.match-test-helpers :as match-helpers]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(defn- tick [world]
  (mundo/step world {:player-1 {:horizontal 1 :jump? true :attack? true}} 0.025))

(deftest respawn-delay-starts-full-and-reaches-zero-on-the-120th-later-tick
  (let [before (assoc mundo/initial-world :players
                      {:player-1 (mundo/make-player "#22d3ee" 400 160)})
        loss (tick (assoc-in before [:players :player-1 :x] 900))
        at119 (nth (iterate tick loss) 119)
        at120 (tick at119)
        player (get-in at120 [:players :player-1])]
    (is (= 3 (get-in loss [:players :player-1 :respawn-seconds-left])))
    (is (< 0 (get-in at119 [:players :player-1 :respawn-seconds-left]) 0.026))
    (is (= 0 (:respawn-seconds-left player)))
    (is (= :active (:lifecycle player)))
    (is (= 2 (:stocks player)))
    (is (= [400 160] ((juxt :x :y) player)))
    (is (> (get-in (tick at120) [:players :player-1 :y]) (:y player)))
    (is (esquema/snapshot-message? {:type :snapshot :tick 120 :world (match-helpers/running-world at120)}))))

(deftest timer-progress-is-independent-and-zero-stock-records-never-count-down
  (let [a (assoc (mundo/make-player "#22d3ee" 400 160) :lifecycle :respawning
                 :stocks 2 :respawn-seconds-left 3)
        b (assoc (mundo/make-player "#e11d48" 440 160) :lifecycle :respawning
                 :stocks 1 :respawn-seconds-left 1)
        c (assoc (mundo/make-player "#f59e0b" 480 160) :lifecycle :eliminated :stocks 0)
        after (tick (assoc mundo/initial-world :players {:player-1 a :player-2 b :player-3 c}))]
    (is (= [2.975 0.975 0] (mapv :respawn-seconds-left (vals (:players after)))))
    (is (= c (get-in after [:players :player-3])))))

(deftest snapshots-reject-invalid-or-state-inconsistent-respawn-times
  (let [snapshot {:type :snapshot :tick 0 :world (match-helpers/running-world mundo/initial-world)}
        path [:world :players :player-1 :respawn-seconds-left]]
    (doseq [timer [-1 3.01 ##Inf ##NaN nil "3"]]
      (is (not (esquema/snapshot-message? (assoc-in snapshot path timer)))))
    (is (not (esquema/snapshot-message? (assoc-in snapshot path 1))))))
