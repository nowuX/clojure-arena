(ns clojure-arena.fixtures
  (:require [clojure-arena.mundo :as mundo]))

(def player-path [:players :player-1])

(defn player-of [world]
  (get-in world player-path))

(def single-platform-world
  (-> mundo/initial-world
      (update :platforms (fn [platforms] (filterv #(= :main (:id %)) platforms)))
      (update :players select-keys [:player-1])))

(defn step [world inputs dt]
  (mundo/step world {:player-1 inputs} dt))
