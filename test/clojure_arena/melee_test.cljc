(ns clojure-arena.melee-test
  (:require [clojure-arena.mundo :as mundo]
            #?(:clj [clojure.test :refer [deftest is]]
               :cljs [cljs.test :refer-macros [deftest is]])))

(def dt 0.025)
(defn player [] (assoc (mundo/make-player "#22d3ee" 100 100) :spawn-locked? false))
(defn near? [a b] (< (abs (- a b)) 1e-8))

(deftest a-miss-still-accepts-a-strike-and-sets-its-cooldown
  (let [before (player)
        struck (mundo/step-player before [] {:attack? true} dt)]
    (is (= 1 (:melee-strike-id struck)))
    (is (= 0.25 (:melee-cooldown-left struck)))
    (is (= 0 (:melee-strike-id before)))))

(deftest cooldown-expires-on-the-tenth-later-tick
  (let [first-strike (mundo/step-melee (player) true dt)
        early (nth (iterate #(mundo/step-melee % false dt) first-strike) 9)
        rejected (mundo/step-melee early true 0)
        second-strike (mundo/step-melee early true dt)]
    (is (near? 0.025 (:melee-cooldown-left early)))
    (is (= 1 (:melee-strike-id rejected)))
    (is (= 2 (:melee-strike-id second-strike)))
    (is (= 0.25 (:melee-cooldown-left second-strike)))))

(deftest early-clicks-are-discarded-without-replay
  (let [struck (mundo/step-melee (player) true dt)
        rejected (mundo/step-melee struck true dt)
        expired (nth (iterate #(mundo/step-melee % false dt) rejected) 20)]
    (is (= 1 (:melee-strike-id rejected)))
    (is (= 1 (:melee-strike-id expired)))
    (is (zero? (:melee-cooldown-left expired)))
    (is (= 2 (:melee-strike-id (mundo/step-melee expired true dt))))))

(deftest expiry-tolerance-does-not-accept-a-whole-tick-early
  (is (= 1 (:melee-strike-id
            (mundo/step-melee (assoc (player) :melee-cooldown-left (+ dt 5e-10)) true dt))))
  (is (= 0 (:melee-strike-id
            (mundo/step-melee (assoc (player) :melee-cooldown-left 0.05) true dt)))))

(deftest landing-tick-rejects-a-locked-attack
  (let [floor {:id :floor :type :solid :x 0 :y 200 :width 300 :height 8}
        locked (assoc (player) :y 184 :spawn-locked? true)
        landed (mundo/step-player locked [floor] {:attack? true} dt)
        next-player (mundo/step-player landed [floor] {} dt)]
    (is (false? (:spawn-locked? landed)))
    (is (= 0 (:melee-strike-id landed)))
    (is (= 0 (:melee-strike-id next-player)))
    (is (= 1 (:melee-strike-id (mundo/step-player next-player [floor] {:attack? true} dt))))))

(deftest attackers-own-their-cooldowns-and-preserve-other-controls
  (let [world {:platforms [] :players {:a (player) :b (player)}}
        struck (mundo/step world {:a {:attack? true :horizontal -1 :jump? true}} dt)
        next-world (mundo/step struck {:a {:attack? true} :b {:attack? true}} dt)]
    (is (= :left (get-in struck [:players :a :facing])))
    (is (== -22 (get-in struck [:players :a :vx])))
    (is (= -395.5 (get-in struck [:players :a :vy])))
    (is (= 0 (get-in struck [:players :a :air-jumps-left])))
    (is (= 1 (get-in next-world [:players :a :melee-strike-id])))
    (is (= 1 (get-in next-world [:players :b :melee-strike-id])))
    (is (near? 0.225 (get-in next-world [:players :a :melee-cooldown-left])))
    (is (= 0.25 (get-in next-world [:players :b :melee-cooldown-left])))))
