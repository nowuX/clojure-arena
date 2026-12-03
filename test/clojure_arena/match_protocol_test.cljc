(ns clojure-arena.match-protocol-test
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(deftest wire-rejects-inconsistent-phase-clock-and-roster-data
  (let [running (partida/step (countdown/entrants) {} 3)
        snapshot {:type :snapshot :tick 120 :world running}]
    (is (esquema/snapshot-message? snapshot))
    (doseq [[path value] [[[:match :id] 0]
                          [[:match :id] 9007199254740992]
                          [[:match :simulation-tick] -1]
                          [[:match :simulation-tick] 1.5]
                          [[:match :time-seconds-left] 0]
                          [[:match :time-seconds-left] 181]
                          [[:match :countdown-seconds-left] 1]
                          [[:match :intermission-seconds-left] 1]
                          [[:match :contenders :player-1 :stocks] 1]
                          [[:match :contenders :player-1 :accumulated-percentage] 10]
                          [[:match :contenders :player-1 :eliminations] -1]
                          [[:match :contenders :player-1 :self-falls] 1.5]
                          [[:match :contenders :player-1 :forfeited?] true]
                          [[:players :player-3] (mundo/make-player "#4ade80" 460 160)]]]
      (is (not (esquema/snapshot-message? (assoc-in snapshot (into [:world] path) value)))))
    (doseq [timer [nil "3" ##NaN ##Inf -0.025]]
      (is (not (esquema/snapshot-message?
                 (assoc-in snapshot [:world :match :time-seconds-left] timer)))))))

(deftest wire-validates-captured-results-and-allows-a-departed-winner
  (let [running (partida/step (countdown/entrants) {} 3)
        won (partida/remove-player running :player-2)
        departed (partida/remove-player won :player-1)
        snapshot {:type :snapshot :tick 121 :world departed}]
    (is (esquema/snapshot-message? snapshot))
    (is (= snapshot (mensajes/decode (pr-str snapshot))))
    (doseq [invalid [(assoc-in snapshot [:world :match :result :winner-id] :player-2)
                     (assoc-in snapshot [:world :match :result :winner-color] "#4ade80")
                     (assoc-in snapshot [:world :match :result :reason] :time-limit)
                     (assoc-in snapshot [:world :match :result :standings 0 :stocks] 0)
                     (assoc-in snapshot [:world :match :result :standings 0 :eliminations] 1)
                     (assoc-in snapshot [:world :match :result :standings 0 :self-falls] 2)
                     (update-in snapshot [:world :match :result :standings] #(vec (reverse %)))
                     (assoc-in snapshot [:world :match :result :client-command] :reset)
                     (assoc-in snapshot [:world :match :intermission-seconds-left] 0)]]
      (is (not (esquema/snapshot-message? invalid))))))
