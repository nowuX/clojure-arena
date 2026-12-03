(ns clojure-arena.match-observer-test
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(deftest late-arrival-stays-visible-in-ownership-but-outside-the-match
  (let [started (partida/step (countdown/entrants) {} 3)
        joined (partida/add-player started :player-3 (mundo/make-player "#4ade80" 460 160))
        observer (get-in joined [:players :player-3])
        advanced (partida/step joined {:player-3 {:horizontal -1 :attack? true :jump? true}} 0.025)]
    (is (= (:match started) (:match joined)))
    (is (= [0 :waiting] ((juxt :stocks :lifecycle) observer)))
    (is (not (partida/playing? joined :player-3)))
    (is (= observer (get-in advanced [:players :player-3])))
    (is (esquema/snapshot-message? {:type :snapshot :tick 121 :world advanced}))))

(deftest only-roster-players-enter-physics-even-with-a-faulty-active-observer
  (let [started (partida/step (countdown/entrants) {} 3)
        outsider (assoc (mundo/make-player "#4ade80" 350 264) :spawn-locked? false)
        world (assoc-in started [:players :player-3] outsider)
        next-world (partida/step world {:player-3 {:attack? true :jump? true}} 0.025)]
    (is (= outsider (get-in next-world [:players :player-3])))
    (is (not (partida/playing? world :player-3)))
    (is (every? zero? (map :accumulated-percentage (vals (:players next-world)))))))
