(ns clojure-arena.match-forfeit-test
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(deftest departure-captures-latest-score-for-every-contender-lifecycle
  (doseq [[state stocks respawn] [[:active 2 0] [:respawning 1 2] [:eliminated 0 0]]]
    (let [running (-> (partida/step (countdown/entrants) {} 3)
                      (update-in [:players :player-1] assoc :lifecycle state :stocks stocks
                                 :accumulated-percentage 70 :respawn-seconds-left respawn
                                 :protection-seconds-left 0))
          left (partida/remove-player running :player-1)]
      (is (not (contains? (:players left) :player-1)))
      (is (= {:color "#22d3ee" :stocks stocks :accumulated-percentage 70
              :eliminations 0 :self-falls 0 :forfeited? true}
             (get-in left [:match :contenders :player-1])))
      (is (= left (partida/remove-player left :player-1)))
      (is (not (partida/contender? left :player-1)))
      (is (esquema/snapshot-message? {:type :snapshot :tick 121 :world left})))))

(deftest observer-leave-and-color-reuse-do-not-alter-the-retired-contender
  (let [running (partida/step (countdown/entrants) {} 3)
        observer (partida/add-player running :player-3 (mundo/make-player "#4ade80" 460 160))
        departed (partida/remove-player observer :player-1)
        replacement (partida/add-player departed :player-4 (mundo/make-player "#22d3ee" 340 160))
        left (partida/remove-player replacement :player-3)]
    (is (= (:match replacement) (:match left)))
    (is (true? (get-in left [:match :contenders :player-1 :forfeited?])))
    (is (not (contains? (get-in left [:match :contenders]) :player-4)))
    (is (= :waiting (get-in left [:players :player-4 :lifecycle])))
    (is (esquema/snapshot-message? {:type :snapshot :tick 122 :world left}))))
