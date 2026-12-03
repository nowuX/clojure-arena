(ns clojure-arena.ledge-test
  (:require [clojure-arena.colisiones :as colisiones]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.bordes :as bordes]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-countdown-test :as countdown]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(def dt 0.025)

(defn- close-to? [actual expected]
  (< (abs (- actual expected)) 1e-6))

(defn- body [x y & {:as overrides}]
  (merge (assoc (mundo/make-player "#22d3ee" x y)
                :vy 0 :spawn-locked? false :protection-seconds-left 0)
         overrides))

(defn- step-n [world n]
  (nth (iterate #(partida/step % {} dt) world) n))

(deftest swept-capture-geometry-and-input-gating
  (testing "fast downward sweep captures left and right :main corners without skipping"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:left-fast (body 150 270 :vy 1600 :air-jumps-left 0)
                           :right-fast (body 650 270 :vy 1600 :air-jumps-left 0)}
                 :projectiles []
                 :next-event-id 1}
          stepped (mundo/step world {:left-fast {:horizontal 0}
                                    :right-fast {:horizontal -1}} dt 1)]
      (is (= :left (get-in stepped [:players :left-fast :ledge-side])))
      (is (= 40 (get-in stepped [:players :left-fast :ledge-hang-ticks-left])))
      (is (false? (get-in stepped [:players :left-fast :ledge-grab-available?])))
      (is (close-to? 154 (get-in stepped [:players :left-fast :x])))
      (is (close-to? 296 (get-in stepped [:players :left-fast :y])))
      (is (zero? (get-in stepped [:players :left-fast :vy])))
      (is (zero? (get-in stepped [:players :left-fast :air-jumps-left]))
          "grabbing does not restore air jump")
      (is (= :right (get-in stepped [:players :right-fast :ledge-side])))
      (is (close-to? 646 (get-in stepped [:players :right-fast :x])))
      (is (close-to? 296 (get-in stepped [:players :right-fast :y])))))

  (testing "holding away blocks capture while neutral or toward allows it"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:away-left (body 150 290 :vy 40)
                           :away-right (body 650 290 :vy 40)}
                 :projectiles []
                 :next-event-id 1}
          stepped (mundo/step world {:away-left {:horizontal -1}
                                    :away-right {:horizontal 1}} dt 1)]
      (is (nil? (get-in stepped [:players :away-left :ledge-side])))
      (is (true? (get-in stepped [:players :away-left :ledge-grab-available?])))
      (is (nil? (get-in stepped [:players :away-right :ledge-side])))))

  (testing "semisolid corners, solid-blocked interior, rising, spawn-lock, dash, nova windup, and drop cannot grab"
    (let [wall {:id :wall :type :solid :x 130 :y 260 :width 10 :height 60}
          semi {:id :semi :type :semisolid :x 130 :y 270 :width 40 :height 30 :color "#9c9c9c"}
          world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (conj (:platforms mundo/initial-world) wall semi)
                 :players {:semisolid (body 184 215 :vy 40)
                           :rising (body 150 295 :vy -100)
                           :locked (body 150 290 :vy 40 :spawn-locked? true)
                           :dashing (body 150 290 :vy 40 :dash-ticks-left 4)
                           :windup (body 150 290 :vy 40 :nova-windup-ticks-left 5)
                           :dropping (body 150 285 :vy 40 :drop-through-platform-id :semi)
                           :wall-blocked (body 110 290 :vx 2000 :vy 40)}
                 :projectiles []
                 :next-event-id 1}
          stepped (mundo/step world {} dt 1)]
      (doseq [id [:semisolid :rising :locked :dashing :windup :dropping :wall-blocked]]
        (is (nil? (get-in stepped [:players id :ledge-side])) (str id " should not grab"))))))

(deftest hang-deadline-action-lock-and-single-grab-per-landing
  (testing "40-tick hang deadline releases with vy=0 and resumes gravity; melee/abilities ignored; timers tick"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:hanger (body 150 290 :vy 40
                                         :melee-cooldown-left 0.25
                                         :protection-seconds-left 1.0)}
                 :projectiles []
                 :next-event-id 1}
          grabbed (mundo/step world {} dt 1)
          tick-1 (mundo/step grabbed
                            {:hanger {:attack? true :dash? true :antiknockback? true
                                      :recover? true :grenade? true :nova? true}}
                            dt 2)
          tick-39 (nth (iterate #(mundo/step % {:hanger {:attack? true :dash? true}} dt 3)
                                tick-1)
                       38)
          tick-40 (mundo/step tick-39 {} dt 41)
          regrab-attempt (mundo/step (assoc-in tick-40 [:players :hanger :y] 290) {} dt 42)
          landed (mundo/step (assoc-in regrab-attempt [:players :hanger]
                                      (body 400 264 :vy 40 :ledge-grab-available? false))
                            {} dt 43)]
      (is (= :left (get-in grabbed [:players :hanger :ledge-side])))
      (is (= 40 (get-in grabbed [:players :hanger :ledge-hang-ticks-left])))
      (is (= 39 (get-in tick-1 [:players :hanger :ledge-hang-ticks-left])))
      (is (close-to? 154 (get-in tick-1 [:players :hanger :x])))
      (is (close-to? 296 (get-in tick-1 [:players :hanger :y])))
      (is (zero? (get-in tick-1 [:players :hanger :melee-strike-id])))
      (is (zero? (get-in tick-1 [:players :hanger :dash-ticks-left])))
      (is (close-to? 0.2 (get-in tick-1 [:players :hanger :melee-cooldown-left])))
      (is (close-to? 0.95 (get-in tick-1 [:players :hanger :protection-seconds-left])))
      (is (= 1 (get-in tick-39 [:players :hanger :ledge-hang-ticks-left])))
      (is (= :left (get-in tick-39 [:players :hanger :ledge-side])))
      (is (nil? (get-in tick-40 [:players :hanger :ledge-side])))
      (is (zero? (get-in tick-40 [:players :hanger :ledge-hang-ticks-left])))
      (is (> (get-in tick-40 [:players :hanger :y]) 296))
      (is (close-to? (* colisiones/gravity dt) (get-in tick-40 [:players :hanger :vy])))
      (is (nil? (get-in regrab-attempt [:players :hanger :ledge-side]))
          "cannot re-grab without a supported top landing")
      (is (true? (get-in landed [:players :hanger :ledge-grab-available?]))
          "supported top landing restores grab availability"))))

(deftest unblocked-hit-releases-hang-while-q-retains-and-match-finish-clears
  (testing "unblocked hit releases hang with percentage/impulse; Q-blocked hit retains hang"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:hanger (body 154 296 :ledge-side :left
                                         :ledge-hang-ticks-left 30 :ledge-grab-available? false)
                           :q-hanger (body 154 296 :ledge-side :left
                                           :ledge-hang-ticks-left 30 :ledge-grab-available? false
                                           :antiknockback-seconds-left 2)
                           :attacker (body 185 264 :facing :left)}
                 :projectiles []
                 :next-event-id 1}
          unblocked (mundo/step (update world :players dissoc :q-hanger)
                               {:attacker {:attack? true}} dt 1)
          q-blocked (mundo/step (update world :players dissoc :hanger)
                               {:attacker {:attack? true}} dt 1)]
      (is (nil? (get-in unblocked [:players :hanger :ledge-side])))
      (is (zero? (get-in unblocked [:players :hanger :ledge-hang-ticks-left])))
      (is (= 10 (get-in unblocked [:players :hanger :accumulated-percentage])))
      (is (neg? (get-in unblocked [:players :hanger :knockback-vx])))
      (is (= :left (get-in q-blocked [:players :q-hanger :ledge-side])))
      (is (= 29 (get-in q-blocked [:players :q-hanger :ledge-hang-ticks-left])))
      (is (= 10 (get-in q-blocked [:players :q-hanger :accumulated-percentage])))
      (is (zero? (get-in q-blocked [:players :q-hanger :knockback-vx])))))

  (testing "match finish clears live ledge hang and produces valid snapshot"
    (let [started (-> (step-n (countdown/entrants) 120)
                      (update-in [:players :player-1] assoc
                                 :x 154 :y 296 :vy 0 :spawn-locked? false
                                 :ledge-side :left :ledge-hang-ticks-left 25
                                 :ledge-grab-available? false))
          finished (partida/remove-player started :player-2)]
      (is (= :finished (get-in finished [:match :phase])))
      (is (nil? (get-in finished [:players :player-1 :ledge-side])))
      (is (zero? (get-in finished [:players :player-1 :ledge-hang-ticks-left])))
      (is (esquema/snapshot-message? {:type :snapshot :tick 10 :world finished})))))

(deftest two-stage-climb-completion-clearance-and-release-rules
  (testing "S has priority over W and held-away releases with vy=0"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:s-over-w (body 154 296 :ledge-side :left
                                           :ledge-hang-ticks-left 20 :ledge-grab-available? false)
                           :away (body 646 296 :ledge-side :right
                                       :ledge-hang-ticks-left 20 :ledge-grab-available? false)}
                 :projectiles []
                 :next-event-id 1}
          stepped (mundo/step world {:s-over-w {:drop? true :jump? true}
                                    :away {:horizontal 1}} dt 1)]
      (is (nil? (get-in stepped [:players :s-over-w :ledge-side])))
      (is (zero? (get-in stepped [:players :s-over-w :ledge-climb-ticks-left])))
      (is (close-to? (* colisiones/gravity dt) (get-in stepped [:players :s-over-w :vy])))
      (is (nil? (get-in stepped [:players :away :ledge-side])))
      (is (close-to? (* colisiones/gravity dt) (get-in stepped [:players :away :vy])))))

  (testing "W climbs in two stages (0.10s up, 0.10s across), finishes at (186,264)/(614,264), restores air jump and grab"
    (let [world {:blast-bounds (:blast-bounds mundo/initial-world)
                 :platforms (:platforms mundo/initial-world)
                 :players {:left-climber (body 154 296 :ledge-side :left
                                               :ledge-hang-ticks-left 1 :ledge-grab-available? false
                                               :air-jumps-left 0)
                           :right-climber (body 646 296 :ledge-side :right
                                                :ledge-hang-ticks-left 10 :ledge-grab-available? false
                                                :air-jumps-left 0)}
                 :projectiles []
                 :next-event-id 1}
          started (mundo/step world {:left-climber {:jump? true}
                                    :right-climber {:jump? true}} dt 1)
          after-stage-1 (nth (iterate #(mundo/step % {:left-climber {:attack? true :dash? true}} dt 2)
                                      started)
                             4)
          finished (nth (iterate #(mundo/step % {} dt 3) after-stage-1) 4)]
      (is (= 8 (get-in started [:players :left-climber :ledge-climb-ticks-left])))
      (is (zero? (get-in started [:players :left-climber :ledge-hang-ticks-left])))
      (is (close-to? 154 (get-in after-stage-1 [:players :left-climber :x])))
      (is (close-to? 264 (get-in after-stage-1 [:players :left-climber :y])))
      (is (= 4 (get-in after-stage-1 [:players :left-climber :ledge-climb-ticks-left])))
      (is (zero? (get-in after-stage-1 [:players :left-climber :melee-strike-id])))
      (is (nil? (get-in finished [:players :left-climber :ledge-side])))
      (is (zero? (get-in finished [:players :left-climber :ledge-climb-ticks-left])))
      (is (close-to? 186 (get-in finished [:players :left-climber :x])))
      (is (close-to? 264 (get-in finished [:players :left-climber :y])))
      (is (= 1 (get-in finished [:players :left-climber :air-jumps-left])))
      (is (true? (get-in finished [:players :left-climber :ledge-grab-available?])))
      (is (close-to? 614 (get-in finished [:players :right-climber :x])))
      (is (close-to? 264 (get-in finished [:players :right-climber :y])))
      (is (= 1 (get-in finished [:players :right-climber :air-jumps-left])))))

  (testing "blocked climb stays hanging; mid-climb cancel releases from current position without snap-back; unblocked hit releases climb"
    (let [blocker {:id :blocker :type :solid :x 175 :y 250 :width 20 :height 30 :color "#9c9c9c"}
          blocked-world {:blast-bounds (:blast-bounds mundo/initial-world)
                         :platforms (conj (:platforms mundo/initial-world) blocker)
                         :players {:hanger (body 154 296 :ledge-side :left
                                                 :ledge-hang-ticks-left 10 :ledge-grab-available? false)}
                         :projectiles []
                         :next-event-id 1}
          blocked-step (mundo/step blocked-world {:hanger {:jump? true}} dt 1)
          climb-world {:blast-bounds (:blast-bounds mundo/initial-world)
                       :platforms (:platforms mundo/initial-world)
                       :players {:canceller (body 154 280 :ledge-side :left
                                                  :ledge-climb-ticks-left 6 :ledge-grab-available? false)
                                 :victim (body 162 264 :ledge-side :left
                                               :ledge-climb-ticks-left 3 :ledge-grab-available? false)
                                 :attacker (body 190 264 :facing :left)}
                       :projectiles []
                       :next-event-id 1}
          cancelled (mundo/step (update climb-world :players select-keys [:canceller])
                               {:canceller {:drop? true}} dt 1)
          hit-climb (mundo/step (update climb-world :players select-keys [:victim :attacker])
                               {:attacker {:attack? true}} dt 1)]
      (is (= :left (get-in blocked-step [:players :hanger :ledge-side])))
      (is (= 9 (get-in blocked-step [:players :hanger :ledge-hang-ticks-left])))
      (is (zero? (get-in blocked-step [:players :hanger :ledge-climb-ticks-left])))
      (is (nil? (get-in cancelled [:players :canceller :ledge-side])))
      (is (zero? (get-in cancelled [:players :canceller :ledge-climb-ticks-left])))
      (is (close-to? 154 (get-in cancelled [:players :canceller :x])))
      (is (> (get-in cancelled [:players :canceller :y]) 280))
      (is (< (get-in cancelled [:players :canceller :y]) 282))
      (is (nil? (get-in hit-climb [:players :victim :ledge-side])))
      (is (zero? (get-in hit-climb [:players :victim :ledge-climb-ticks-left])))
      (is (= 10 (get-in hit-climb [:players :victim :accumulated-percentage])))
      (is (neg? (get-in hit-climb [:players :victim :knockback-vx]))))))

(defn- solo-step [player input]
  (-> {:blast-bounds (:blast-bounds mundo/initial-world)
       :platforms (:platforms mundo/initial-world)
       :players {:p player}
       :projectiles []
       :next-event-id 1}
      (mundo/step {:p input} dt 1)
      (get-in [:players :p])))

(deftest windup-detonation-tick-and-ascending-segments-cannot-grab
  (testing "a body inside the capture area grabs only outside the Nova windup"
    (is (= :left (:ledge-side (solo-step (body 150 285 :vy 40) {:horizontal 0}))))
    (let [caster (solo-step (body 150 285 :vy 40 :nova-windup-ticks-left 1) {:horizontal 0})]
      (is (nil? (:ledge-side caster))
          "the detonation tick still belongs to the windup")
      (is (true? (:ledge-grab-available? caster)))))
  (testing "a rising body deflected by the corner keeps rising motion ineligible"
    (let [rising (solo-step (body 154 302 :vx 220 :vy -40) {:horizontal 1})]
      (is (pos? (:vy rising))
          "the final body is nonascending, so only the segment check rejects it")
      (is (nil? (:ledge-side rising)))
      (is (true? (:ledge-grab-available? rising))))))

(deftest ledge-release-follows-accepted-horizontal-intention
  (let [hanging (body 154 296 :ledge-side :left :ledge-hang-ticks-left 20
                      :ledge-grab-available? false)]
    (testing "held-away release turns toward the accepted direction"
      (let [released (solo-step (assoc hanging :facing :right) {:horizontal -1})]
        (is (nil? (:ledge-side released)))
        (is (= :left (:facing released)))
        (is (neg? (:vx released)))))
    (testing "hang expiry resumes normal steering on its release tick"
      (let [expired (solo-step (assoc hanging :facing :left :ledge-hang-ticks-left 1)
                               {:horizontal 1})]
        (is (nil? (:ledge-side expired)))
        (is (= :right (:facing expired)))
        (is (zero? (:vx expired)) ":main's side wall blocks steering toward it")
        (is (pos? (:vy expired)))))))
