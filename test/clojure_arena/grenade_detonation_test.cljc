(ns clojure-arena.grenade-detonation-test
  (:require [clojure-arena.colisiones :as colisiones]
            [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.granadas :as granadas]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(def dt 0.025)
(def bounds {:left -1000 :right 2000 :top -1000 :bottom 1000})
(def floor {:id :floor :type :solid :x 0 :y 100 :width 1200 :height 16})

(defn- close-to? [actual expected]
  (< (abs (- actual expected)) 1e-6))

(defn- body [x y & {:as overrides}]
  (merge (assoc (mundo/make-player "#22d3ee" x y) :spawn-locked? false)
         overrides))

(defn- grenade-at [id owner-id x y vx vy & {:as overrides}]
  (merge {:id id :kind :grenade :owner-id owner-id
          :x x :y y :vx vx :vy vy
          :radius granadas/grenade-radius :lifetime-seconds-left 1.0}
         overrides))

(defn- scene [players & {:keys [platforms blast-bounds projectiles next-event-id]
                         :or {platforms [floor]
                              blast-bounds bounds
                              projectiles []
                              next-event-id 10}}]
  {:blast-bounds blast-bounds
   :platforms platforms
   :players players
   :projectiles projectiles
   :next-event-id next-event-id})

(deftest collide-platforms-with-segments-records-contiguous-transient-paths
  (testing "dash stopped by wall appends a stationary tail and leaks no segments to world"
    (let [wall {:id :wall :type :solid :x 216 :y 0 :width 16 :height 100}
          runner (body 195 84 :facing :right :dash-ticks-left 8)
          {:keys [player segments]} (colisiones/collide-platforms-with-segments
                                      (assoc runner :vx 400 :vy 0) [floor wall] dt 1)
          stepped (mundo/step (scene {:runner (body 195 84 :facing :right)}
                                    :platforms [floor wall])
                             {:runner {:dash? true}} dt)]
      (is (:dash-stopped? player))
      (is (close-to? 200 (:x player)))
      (is (= 2 (count segments)))
      (is (== 0 (:t0 (first segments))))
      (is (== (:t1 (first segments)) (:t0 (second segments))))
      (is (== 1 (:t1 (second segments))))
      (is (close-to? 200 (:x1 (second segments))))
      (is (not (contains? (get-in stepped [:players :runner]) :segments)))
      (is (not (contains? stepped :segments)))))
  (testing "edge departure splits horizontal support from vertical gravity fall"
    (let [short-floor {:id :short :type :solid :x 0 :y 100 :width 100 :height 16}
          walker (body 99 84 :vx 200 :vy 0)
          {:keys [segments]} (colisiones/collide-platforms-with-segments walker [short-floor] dt)]
      (is (= 2 (count segments)))
      (is (close-to? 0.2 (:t1 (first segments))))
      (is (close-to? 100 (:x1 (first segments))))
      (is (close-to? 84 (:y1 (first segments))))
      (is (close-to? 0.2 (:t0 (second segments))))
      (is (== 1 (:t1 (second segments))))
      (is (> (:y1 (second segments)) 84))))
  (testing "landing splits descent from horizontal slide"
    (let [falling (body 100 79 :vx 200 :vy 400)
          {:keys [player segments]} (colisiones/collide-platforms-with-segments falling [floor] dt)]
      (is (close-to? 84 (:y player)))
      (is (= 2 (count segments)))
      (is (close-to? 0.5 (:t1 (first segments))))
      (is (close-to? 84 (:y1 (first segments))))
      (is (close-to? 84 (:y1 (second segments)))))))

(deftest swept-moving-opponent-hit-prevents-tunneling-and-uses-post-contact-segment
  (testing "opposing fast grenade and moving opponent swap sides without tunneling"
    (let [g (grenade-at 1 :owner 80 84 3000 -15)
          w (scene {:owner (body 500 84)
                    :target (body 130 84 :vx -400 :knockback-vx -400)}
                   :platforms []
                   :projectiles [g])
          after (mundo/step w {} dt)]
      (is (empty? (:projectiles after)) "mid-tick intersection detonates despite non-overlapping endpoints")
      (is (= 35 (get-in after [:players :target :accumulated-percentage])))
      (is (pos? (get-in after [:players :target :knockback-vx])))))
  (testing "opponent deflected by a solid wall is swept at its wall-stopped segment"
    (let [wall {:id :wall :type :solid :x 130 :y 0 :width 16 :height 100}
          g (grenade-at 1 :owner 114 40 0 985)
          w (scene {:owner (body 500 84)
                    :target (body 112 84 :vx 1200 :knockback-vx 1200)}
                   :platforms [floor wall]
                   :projectiles [g])
          after (mundo/step w {} dt)]
      ;; Without the wall, target would reach x ~ 141 and escape; wall stops it at x = 114.
      (is (empty? (:projectiles after)))
      (is (= 35 (get-in after [:players :target :accumulated-percentage]))))))

(deftest bounds-exit-ties-precede-contacts-and-expiry-without-detonation
  (let [tight {:left -100 :right 400 :top -1000 :bottom 1000}]
    (testing "exact tie with a solid wall removes without detonation"
      ;; right + radius = 406. Wall at x = 412 -> contact at x = 406. At t = 0.5 both meet at 406.
      (let [wall {:id :wall :type :solid :x 412 :y 0 :width 20 :height 200}
            w (scene {:owner (body 100 84) :near (body 340 84)}
                     :platforms [floor wall]
                     :blast-bounds tight
                     :projectiles [(grenade-at 1 :owner 396 84 800 -15)])
            after (mundo/step w {} dt)]
        (is (empty? (:projectiles after)))
        (is (zero? (get-in after [:players :near :accumulated-percentage])))))
    (testing "exact tie with lifetime expiry removes without detonation"
      ;; x = 396, dx = 20 -> exits at t = 0.5; lifetime = 0.5*dt -> expires at t = 0.5.
      (let [w (scene {:owner (body 100 84) :near (body 340 84)}
                     :platforms []
                     :blast-bounds tight
                     :projectiles [(grenade-at 1 :owner 396 84 800 -15
                                               :lifetime-seconds-left (* 0.5 dt))])
            after (mundo/step w {} dt)]
        (is (empty? (:projectiles after)))
        (is (zero? (get-in after [:players :near :accumulated-percentage])))))
    (testing "contact strictly before bounds-exit detonates normally"
      (let [wall {:id :wall :type :solid :x 410 :y 0 :width 20 :height 200}
            w (scene {:owner (body 100 84) :near (body 340 84)}
                     :platforms [floor wall]
                     :blast-bounds tight
                     :projectiles [(grenade-at 1 :owner 396 84 800 -15)])
            after (mundo/step w {} dt)]
        (is (empty? (:projectiles after)))
        (is (= 35 (get-in after [:players :near :accumulated-percentage])))))))

(deftest platform-surfaces-occlusion-and-no-chain-reactions
  (testing "descending semisolid top detonates while rising, side, and underside pass through"
    (let [semi {:id :semi :type :semisolid :x 200 :y 200 :width 120 :height 8}
          descending (scene {:owner (body 100 84) :near (body 220 184)}
                            :platforms [semi]
                            :projectiles [(grenade-at 1 :owner 260 190 0 385)])
          rising (scene {:owner (body 100 84) :near (body 220 184)}
                        :platforms [semi]
                        :projectiles [(grenade-at 1 :owner 260 212 0 -415)])
          side (scene {:owner (body 100 84) :near (body 220 184)}
                      :platforms [semi]
                      :projectiles [(grenade-at 1 :owner 192 204 600 -15)])]
      (is (empty? (:projectiles (mundo/step descending {} dt))))
      (is (= 35 (get-in (mundo/step descending {} dt) [:players :near :accumulated-percentage])))
      (is (= 1 (count (:projectiles (mundo/step rising {} dt)))))
      (is (zero? (get-in (mundo/step rising {} dt) [:players :near :accumulated-percentage])))
      (is (= 1 (count (:projectiles (mundo/step side {} dt)))))))
  (testing "solid platforms do not occlude blast radius and grenades do not chain-detonate"
    (let [wall {:id :wall :type :solid :x 250 :y 0 :width 16 :height 200}
          w (scene {:owner (body 100 84)
                    :owner2 (body 500 84)
                    :target (body 280 84)}
                   :platforms [floor wall]
                   :projectiles [(grenade-at 1 :owner 232 84 600 -15)
                                 (grenade-at 2 :owner2 238 84 0 -15)])
          after (mundo/step w {} dt)]
      (is (= 1 (count (:projectiles after))) "grenade 1 passes grenade 2 and detonates on wall")
      (is (= 2 (get-in after [:projectiles 0 :id])))
      (is (= 35 (get-in after [:players :target :accumulated-percentage]))))))

(deftest protected-opponents-trigger-physically-with-zero-self-effect-while-exiting-opponents-do-not
  (let [shielded-trigger (scene {:owner (body 500 84)
                                 :shielded (body 200 84 :protection-seconds-left 2)
                                 :bystander (body 260 84)}
                                :projectiles [(grenade-at 1 :owner 170 84 400 -15)])
        dashing-trigger (scene {:owner (body 500 84)
                                :dasher (body 200 84 :facing :left :dash-ticks-left 4)
                                :bystander (body 260 84)}
                               :projectiles [(grenade-at 1 :owner 170 84 400 -15)])
        after-shield (mundo/step shielded-trigger {} dt)
        after-dash (mundo/step dashing-trigger {} dt)]
    (is (empty? (:projectiles after-shield)))
    (is (zero? (get-in after-shield [:players :shielded :accumulated-percentage])))
    (is (zero? (get-in after-shield [:players :shielded :knockback-vx])))
    (is (= 35 (get-in after-shield [:players :bystander :accumulated-percentage])))
    (is (pos? (get-in after-shield [:players :bystander :knockback-vx])))
    (is (empty? (:projectiles after-dash)))
    (is (zero? (get-in after-dash [:players :dasher :accumulated-percentage])))
    (is (= 35 (get-in after-dash [:players :bystander :accumulated-percentage]))))
  (testing "an opponent ringing out on this tick does not physically trigger a grenade"
    (let [edge {:left -100 :right 300 :top -1000 :bottom 1000}
          w (scene {:owner (body 100 84)
                    :exiting (body 350 84)}
                   :blast-bounds edge
                   :platforms []
                   :projectiles [(grenade-at 1 :owner 280 84 -400 -15)])
          after (mundo/step w {} dt)]
      (is (= 1 (count (:projectiles after))))
      (is (= :respawning (get-in after [:players :exiting :lifecycle]))))))

(deftest radial-direction-falloff-d0-fallback-and-owner-exclusion
  (testing "radial upward-bias angles and d = 0 fallback without division by zero"
    (let [center {:x 200 :y 200}
          cfg {:radius 100 :base-impulse 300 :percentage-scale 4}
          spec-right (combate/radial-impulse-spec center {:x 250 :y 200} :right cfg)
          spec-left (combate/radial-impulse-spec center {:x 150 :y 200} :right cfg)
          spec-above (combate/radial-impulse-spec center {:x 200 :y 150} :right cfg)
          spec-below (combate/radial-impulse-spec center {:x 200 :y 260} :right cfg)
          spec-zero-r (combate/radial-impulse-spec center {:x 200 :y 200} :right cfg)
          spec-zero-l (combate/radial-impulse-spec center {:x 200 :y 200} :left cfg)
          norm-right (combate/sqrt (+ 1 (* 0.35 0.35)))]
      (is (close-to? (/ 1 norm-right) (:dir-x spec-right)))
      (is (close-to? (/ -0.35 norm-right) (:dir-y spec-right)))
      (is (close-to? (/ -1 norm-right) (:dir-x spec-left)))
      (is (close-to? (/ -0.35 norm-right) (:dir-y spec-left)))
      (is (close-to? 0 (:dir-x spec-above)))
      (is (close-to? -1 (:dir-y spec-above)))
      (is (close-to? 0 (:dir-x spec-below)))
      (is (close-to? 1 (:dir-y spec-below)) "far-below target still launches downward")
      (is (close-to? 0.8 (:dir-x spec-zero-r)))
      (is (close-to? -0.6 (:dir-y spec-zero-r)))
      (is (close-to? 1 (:falloff spec-zero-r)))
      (is (close-to? -0.8 (:dir-x spec-zero-l)))
      (is (close-to? -0.6 (:dir-y spec-zero-l)))))
  (testing "distance falloff at d = 0, d = 100 inclusive, and outside d > 100, plus owner exclusion"
    ;; Grenade detonates on expiry right at (200, 100).
    (let [g-center (grenade-at 1 :owner 200 100 0 -15 :lifetime-seconds-left dt)
          w (scene {:owner (body 200 100 :facing :left)
                    :at-zero (body 200 100)
                    :at-edge (body 300 100)
                    :outside (body 300.01 100)}
                   :platforms []
                   :projectiles [g-center])
          ;; Prevent physical trigger before expiry by testing direct radial-blast-event + resolve-hits,
          ;; and also test owner exclusion at d = 0 through mundo/step!
          owner-only (mundo/step (scene {:owner (body 200 84 :facing :right)}
                                       :platforms [floor]
                                       :projectiles [(grenade-at 1 :owner 200 84 0 -15
                                                                 :lifetime-seconds-left dt)])
                                {} dt)
          blast-event (combate/radial-blast-event
                        {:source-id [:grenade 1] :source-kind :grenade :owner-id :owner
                         :center {:x 200 :y 100} :radius 100 :percentage 35
                         :base-impulse 300 :percentage-scale 4}
                        (:players w))
          resolved (:players (combate/resolve-hits (:players w) [blast-event]))
          at-zero (:at-zero resolved)
          at-edge (:at-edge resolved)
          outside (:outside resolved)
          norm-edge (combate/sqrt (+ 1 (* 0.35 0.35)))]
      (is (empty? (:projectiles owner-only)))
      (is (zero? (get-in owner-only [:players :owner :accumulated-percentage])))
      (is (zero? (get-in owner-only [:players :owner :knockback-vx])))
      (is (= 35 (:accumulated-percentage at-zero)))
      (is (close-to? (* -0.8 440) (:knockback-vx at-zero)))
      (is (close-to? (* -0.6 440) (:knockback-vy at-zero)))
      (is (= 35 (:accumulated-percentage at-edge)))
      (is (close-to? (* (/ 1 norm-edge) 264) (:knockback-vx at-edge)))
      (is (close-to? (* (/ -0.35 norm-edge) 264) (:knockback-vy at-edge)))
      (is (zero? (:accumulated-percentage outside)))
      (is (zero? (:knockback-vx outside))))))

(deftest simultaneous-melee-and-grenade-use-final-percentage-independent-of-order
  (let [wall {:id :wall :type :solid :x 205 :y 0 :width 10 :height 60}
        make-world (fn [entries]
                     (scene (into (array-map) entries)
                            :platforms [floor wall]
                            :projectiles [(grenade-at 1 :bomber 180 50 800 -15)]))
        entries [[:bomber (body 400 84)]
                 [:striker (body 160 84 :facing :right)]
                 [:target (body 200 84 :accumulated-percentage 20)]
                 [:q-target (body 200 84 :accumulated-percentage 20
                                  :antiknockback-seconds-left 4
                                  :vx 100 :knockback-vx 100)]]
        inputs {:striker {:attack? true}}
        forward (mundo/step (make-world entries) inputs dt)
        reversed (mundo/step (make-world (reverse entries)) inputs dt)
        target (get-in forward [:players :target])
        q-target (get-in forward [:players :q-target])
        ;; Grenade hits wall face at (199, 50); target is at (200, 84) -> dx = 1, dy = 34.
        ;; Final P = 20 + 10 + 35 = 65.
        dx 1
        dy 34
        d (combate/sqrt (+ (* dx dx) (* dy dy)))
        biased-y (- dy (* 0.35 d))
        length (combate/sqrt (+ (* dx dx) (* biased-y biased-y)))
        k-melee (+ 200 (* 3 65))
        k-grenade (* (+ 300 (* 4 65)) (- 1 (* 0.4 (/ d 100))))
        expected-dvx (+ (* 0.8 k-melee) (* (/ dx length) k-grenade))
        expected-dvy (+ (* -0.6 k-melee) (* (/ biased-y length) k-grenade))]
    (is (= (:players forward) (:players reversed)))
    (is (= 65 (:accumulated-percentage target)))
    (is (close-to? expected-dvx (:knockback-vx target)))
    (is (close-to? expected-dvy (:knockback-vy target)))
    (is (= 65 (:accumulated-percentage q-target)))
    (is (close-to? (- 100 (* mundo/horizontal-friction dt)) (:knockback-vx q-target))
        "Q suppresses both melee and grenade impulses while preserving damped prior knockback")))

(deftest contact-ties-break-deterministically-across-platforms-and-opponents
  (let [p-left {:id :a-wall :type :solid :x 220 :y 0 :width 16 :height 200}
        p-right {:id :b-wall :type :solid :x 180 :y 0 :width 16 :height 200}
        g (grenade-at 1 :owner 200 84 0 -15)
        w1 (scene (array-map :owner (body 500 84) :a-opp (body 160 84 :vx 400 :knockback-vx 400)
                             :b-opp (body 240 84 :vx -400 :knockback-vx -400))
                  :platforms [p-left p-right] :projectiles [g])
        w2 (scene (array-map :b-opp (body 240 84 :vx -400 :knockback-vx -400)
                             :a-opp (body 160 84 :vx 400 :knockback-vx 400)
                             :owner (body 500 84))
                  :platforms [p-right p-left] :projectiles [g])
        r1 (mundo/step w1 {} dt)
        r2 (mundo/step w2 {} dt)]
    (is (= (dissoc r1 :platforms) (dissoc r2 :platforms)))
    (is (= (granadas/sweep-projectiles [g] #{:owner} {} [p-left p-right] bounds dt)
           (granadas/sweep-projectiles [g] #{:owner} {} [p-right p-left] bounds dt)))))
