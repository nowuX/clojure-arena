(ns clojure-arena.blast-bounds-test
  (:require [clojure-arena.colisiones :as colisiones]
            [clojure-arena.match-test-helpers :as match-helpers]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(deftest whole-circle-exits-are-strict-on-every-edge
  (let [bounds (:blast-bounds mundo/initial-world)
        player (mundo/make-player "#22d3ee" 400 160)]
    (doseq [[x y] [[-96 160] [896 160] [400 -176] [400 576]]]
      (is (false? (mundo/outside-arena? (assoc player :x x :y y) bounds))))
    (doseq [[x y] [[-96.01 160] [896.01 160] [400 -176.01] [400 576.01]]]
      (is (mundo/outside-arena? (assoc player :x x :y y) bounds)))
    (doseq [[x y] [[-81 160] [881 160] [400 -161] [400 561] [820 160]]]
      (is (false? (mundo/outside-arena? (assoc player :x x :y y) bounds))))
    (is (false? (mundo/outside-arena? player nil)))
    (is (mundo/outside-arena? (colisiones/move-player (assoc player :vx 10000) 0.1) bounds))
    (is (= player (mundo/make-player "#22d3ee" 400 160)))))

(deftest snapshot-bounds-require-exact-finite-noninverted-data
  (let [snapshot {:type :snapshot :tick 0 :world (match-helpers/running-world mundo/initial-world)}
        bounds (:blast-bounds mundo/initial-world)]
    (is (esquema/snapshot-message? snapshot))
    (is (= snapshot (mensajes/decode (pr-str snapshot))))
    (doseq [invalid [nil {} (dissoc bounds :left) (assoc bounds :extra 1)
                     (assoc bounds :left 880) (assoc bounds :top 600)
                     (assoc bounds :right ##Inf) (assoc bounds :top ##NaN)
                     (assoc bounds :bottom "560")]]
      (is (not (esquema/snapshot-message? (assoc-in snapshot [:world :blast-bounds] invalid)))))
    (is (not (esquema/snapshot-message? (update snapshot :world dissoc :blast-bounds))))))
