(ns clojure-arena.nova-blast-test
  (:require [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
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

(defn- step-n [world n]
  (nth (iterate #(partida/step % {} dt) world) n))

(deftest nova-gating-priority-and-spawn-protection
  (testing "F below 100 is rejected without consuming charge, ending protection, or blocking R/melee"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:caster (body 300 :nova-charge 99.9 :protection-seconds-left 1.5
                                         :facing :right)
                           :target (body 340 :facing :left)}
                 :projectiles []
                 :next-event-id 1}
          rejected-with-r (mundo/step world {:caster {:nova? true :grenade? true :attack? true}} dt 1)
          rejected-with-melee (mundo/step (assoc-in world [:players :caster :grenade-cooldown-left] 5)
                                         {:caster {:nova? true :grenade? true :attack? true}} dt 1)
          rejected-miss (mundo/step (-> world
                                       (assoc-in [:players :caster :grenade-cooldown-left] 5)
                                       (assoc-in [:players :target :x] 500))
                                   {:caster {:nova? true}} dt 1)]
      (is (close-to? 99.9 (get-in rejected-with-r [:players :caster :nova-charge])))
      (is (zero? (get-in rejected-with-r [:players :caster :nova-windup-ticks-left])))
      (is (= 1 (count (:projectiles rejected-with-r)))
          "unready F falls through to R")
      (is (zero? (get-in rejected-with-r [:players :caster :protection-seconds-left]))
          "accepted R ends spawn protection")
      (is (= 1 (get-in rejected-with-melee [:players :caster :melee-strike-id]))
          "unready F and cooling R fall through to melee")
      (is (= 10 (get-in rejected-with-melee [:players :target :accumulated-percentage])))
      (is (close-to? 99.9 (get-in rejected-miss [:players :caster :nova-charge]))
          "rejected F preserves charge")
      (is (pos? (get-in rejected-miss [:players :caster :protection-seconds-left]))
          "rejected F preserves spawn protection")))

  (testing "F at exact 100 consumes 100 immediately, ends protection, and outprioritizes R and melee"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:caster (body 300 :nova-charge 100 :protection-seconds-left 1.5
                                         :facing :right)
                           :target (body 340 :facing :left)}
                 :projectiles []
                 :next-event-id 1}
          casted (mundo/step world {:caster {:nova? true :grenade? true :attack? true}} dt 1)
          locked (mundo/step (assoc-in world [:players :caster :spawn-locked?] true)
                            {:caster {:nova? true}} dt 1)
          dashing (mundo/step world {:caster {:nova? true :dash? true}} dt 1)]
      (is (zero? (get-in casted [:players :caster :nova-charge])))
      (is (= 10 (get-in casted [:players :caster :nova-windup-ticks-left])))
      (is (zero? (get-in casted [:players :caster :protection-seconds-left])))
      (is (empty? (:projectiles casted)) "F > R")
      (is (zero? (get-in casted [:players :caster :melee-strike-id])) "F > melee")
      (is (zero? (get-in casted [:players :target :accumulated-percentage])))
      (is (= 100 (get-in locked [:players :caster :nova-charge]))
          "spawn-locked player cannot cast Nova")
      (is (zero? (get-in locked [:players :caster :nova-windup-ticks-left])))
      (is (= 100 (get-in dashing [:players :caster :nova-charge]))
          "dash activation blocks offensive F")
      (is (zero? (get-in dashing [:players :caster :nova-windup-ticks-left]))))))

(deftest nova-ten-tick-windup-movement-resilience-and-discards
  (testing "10-tick windup allows normal motion/hits, discards actions, and detonates on 10th later tick"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:caster (body 300 :nova-charge 100 :facing :right)
                           :hitter (body 340 :facing :left)
                           :bystander (body 360 :y 210)}
                 :projectiles []
                 :next-event-id 1}
          tick-0 (mundo/step world {:caster {:nova? true}} dt 1)
          ;; Tick 1: caster tries jump, attack, dash, Q, E, R, F while moving left and taking a melee hit
          tick-1 (mundo/step tick-0
                            {:caster {:horizontal -1 :jump? true :drop? true
                                      :attack? true :dash? true :antiknockback? true
                                      :recover? true :grenade? true :nova? true}
                             :hitter {:attack? true}}
                            dt 2)
          ;; Advance through tick 9 (still winding up, no Nova blast yet)
          tick-9 (nth (iterate #(mundo/step % {:caster {:horizontal 1 :jump? true :dash? true
                                                       :antiknockback? true :recover? true
                                                       :grenade? true :attack? true}}
                                         dt 3)
                               tick-1)
                      8)
          ;; Tick 10 (10th later tick): moves right, then detonates at post-movement center
          tick-10 (mundo/step tick-9 {:caster {:horizontal 1 :jump? true :dash? true}} dt 12)
          ;; Tick 11: windup finished, normal jump/melee work again
          tick-11 (mundo/step tick-10 {:caster {:jump? true :attack? true}} dt 13)]
      (is (= 9 (get-in tick-1 [:players :caster :nova-windup-ticks-left])))
      (is (zero? (get-in tick-1 [:players :caster :melee-strike-id])))
      (is (zero? (get-in tick-1 [:players :caster :dash-ticks-left])))
      (is (zero? (get-in tick-1 [:players :caster :antiknockback-seconds-left])))
      (is (zero? (get-in tick-1 [:players :caster :recover-cooldown-left])))
      (is (empty? (:projectiles tick-1)))
      (is (= 10 (get-in tick-1 [:players :caster :accumulated-percentage]))
          "hit during windup still applies damage and knockback without cancelling windup")
      (is (neg? (get-in tick-1 [:players :caster :knockback-vx])))
      (is (= 1 (get-in tick-9 [:players :caster :nova-windup-ticks-left])))
      (is (zero? (get-in tick-9 [:players :bystander :accumulated-percentage]))
          "detonation does not occur before the 10th later tick")
      (is (zero? (get-in tick-10 [:players :caster :nova-windup-ticks-left])))
      (is (close-to? 65 (get-in tick-10 [:players :bystander :accumulated-percentage]))
          "detonates once on the 10th later tick")
      (is (close-to? 10 (get-in tick-10 [:players :caster :accumulated-percentage]))
          "owner is excluded from own Nova blast")
      (is (close-to? 2 (get-in tick-10 [:players :caster :nova-charge]))
          "Nova blast grants zero damage-based charge (10% received melee gave +2)")
      (is (= 1 (get-in tick-11 [:players :caster :melee-strike-id]))
          "actions work normally on tick 11 after windup ends")
      (is (neg? (get-in tick-11 [:players :caster :vy]))))))

(deftest nova-radius-impulse-falloff-and-zero-damage-charge
  (testing "inclusive 125 px radius, K = (400 + 4P) * (1 - 0.4 * d / 125), Q/immunity, no occlusion"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:caster (body 400 :y 264 :nova-charge 100 :facing :right)
                           ;; Exact 125 px away horizontally (through/above platforms, no LOS check)
                           :edge (body 525 :y 264)
                           ;; Just outside 125 px
                           :outside (body 526 :y 264)
                           ;; d = 0 fallback uses facing
                           :overlap (body 400 :y 264)
                           ;; Q active blocks impulse but still takes +65%
                           :q-target (body 400 :y 264 :antiknockback-seconds-left 2)
                           ;; Spawn protection blocks both
                           :immune (body 420 :y 264 :protection-seconds-left 1)}
                 :projectiles []
                 :next-event-id 1}
          casted (mundo/step world {:caster {:nova? true}} dt 1)
          detonated (nth (iterate #(mundo/step % {} dt 2) casted) 10)
          edge-k (* (+ 400 (* 4 65)) (- 1 (* 0.4 (/ 125.0 125.0))))
          edge-len (Math/sqrt (+ (* 125.0 125.0) (* -43.75 -43.75)))
          expected-edge-vx (* (/ 125.0 edge-len) edge-k)
          expected-edge-vy (* (/ -43.75 edge-len) edge-k)]
      (is (close-to? 65 (get-in detonated [:players :edge :accumulated-percentage])))
      (is (close-to? expected-edge-vx (get-in detonated [:players :edge :knockback-vx])))
      (is (close-to? expected-edge-vy (get-in detonated [:players :edge :knockback-vy])))
      (is (zero? (get-in detonated [:players :outside :accumulated-percentage])))
      (is (close-to? 65 (get-in detonated [:players :overlap :accumulated-percentage])))
      (is (close-to? (* 0.8 660) (get-in detonated [:players :overlap :knockback-vx])))
      (is (close-to? (* -0.6 660) (get-in detonated [:players :overlap :knockback-vy])))
      (is (close-to? 65 (get-in detonated [:players :q-target :accumulated-percentage])))
      (is (zero? (get-in detonated [:players :q-target :knockback-vx])))
      (is (zero? (get-in detonated [:players :q-target :knockback-vy])))
      (is (zero? (get-in detonated [:players :immune :accumulated-percentage])))
      (is (zero? (get-in detonated [:players :caster :nova-charge]))
          "Nova blast grants zero damage-based charge to owner")
      (is (zero? (get-in detonated [:players :edge :nova-charge]))
          "Nova blast grants zero damage-based charge to victims"))))

(deftest nova-cancellation-and-later-elimination-credit
  (testing "ring-out on 10th tick cancels without detonation or refund"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:caster (body 860 :y 264 :nova-charge 100 :vx 100)
                           :target (body 850 :y 264)}
                 :projectiles []
                 :next-event-id 1}
          casted (mundo/step world {:caster {:nova? true}} dt 1)
          ;; Move caster right to ring out on tick 10
          tick-9 (nth (iterate #(mundo/step % {:caster {:horizontal 1}} dt 2) casted) 9)
          ring-out-tick (mundo/step (assoc-in tick-9 [:players :caster :x] 900) {} dt 11)]
      (is (= :respawning (get-in ring-out-tick [:players :caster :lifecycle])))
      (is (zero? (get-in ring-out-tick [:players :caster :nova-windup-ticks-left])))
      (is (zero? (get-in ring-out-tick [:players :caster :nova-charge])))
      (is (zero? (get-in ring-out-tick [:players :target :accumulated-percentage]))
          "ringed-out owner does not detonate")))

  (testing "match finish cancels live windups without refund and produces valid snapshot; credited KO awards +15"
    (let [started (-> (step-n (countdown/entrants) 120)
                      (update-in [:players :player-1] assoc
                                 :x 340 :y 264 :vy 0 :spawn-locked? false
                                 :protection-seconds-left 0 :nova-charge 100)
                      (update-in [:players :player-2] assoc
                                 :x 380 :y 264 :vy 0 :spawn-locked? false
                                 :protection-seconds-left 0))
          winding (partida/step started {:player-1 {:nova? true}} dt)
          finished-by-forfeit (partida/remove-player winding :player-2)
          detonated (step-n winding 10)
          ko-credit (partida/step (assoc-in detonated [:players :player-2 :x] 900) {} dt)]
      (is (= :finished (get-in finished-by-forfeit [:match :phase])))
      (is (zero? (get-in finished-by-forfeit [:players :player-1 :nova-windup-ticks-left])))
      (is (zero? (get-in finished-by-forfeit [:players :player-1 :nova-charge])))
      (is (esquema/snapshot-message? {:type :snapshot :tick 10 :world finished-by-forfeit}))
      (is (close-to? 65 (get-in detonated [:players :player-2 :accumulated-percentage])))
      (is (= :player-1 (get-in detonated [:players :player-2 :last-hit-by])))
      (is (close-to? 15 (get-in ko-credit [:players :player-1 :nova-charge]))
          "later credited elimination from Nova still awards +15 charge"))))
