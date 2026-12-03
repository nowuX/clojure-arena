(ns clojure-arena.snapshot-test
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.match-test-helpers :as match-helpers]
            [clojure-arena.granadas :as granadas]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(deftest snapshot-message-validation-test
  (let [snapshot {:type :snapshot :tick 0 :world (match-helpers/running-world mundo/initial-world)}
        player-id :player-1
        sample-grenade {:id 1 :kind :grenade :owner-id :player-1
                        :x 422 :y 152 :vx 320 :vy -260
                        :radius granadas/grenade-radius
                        :lifetime-seconds-left granadas/grenade-lifetime}
        waiting-world (partida/add-player
                        (assoc mundo/initial-world :players {} :match partida/initial-match)
                        :player-1 (mundo/make-player "#22d3ee" 340 160))
        countdown-world (partida/add-player waiting-world :player-2
                                          (mundo/make-player "#e11d48" 380 160))
        finished-world (-> (:world snapshot)
                           (partida/remove-player :player-2)
                           (partida/remove-player :player-3)
                           (partida/remove-player :player-4))
        infinity #?(:clj Double/POSITIVE_INFINITY :cljs js/Infinity)
        invalid-messages
        [(assoc snapshot :room {:members {}})
         (assoc snapshot :tick nil)
         (assoc snapshot :tick -1)
         (assoc snapshot :tick 1.5)
         (assoc snapshot :tick (inc esquema/safe-integer-maximum))
         (assoc snapshot :world nil)
         (assoc-in snapshot [:world :members] {})
         (assoc-in snapshot [:world :players] nil)
         (assoc-in snapshot [:world :platforms] nil)
         (assoc-in snapshot [:world :platforms] (seq (:platforms mundo/initial-world)))
         (update-in snapshot [:world :platforms 0] dissoc :height)
         (update-in snapshot [:world :platforms 0] assoc :extra true)
         (update-in snapshot [:world :platforms 0] assoc :x infinity)
         (update-in snapshot [:world :platforms 0] assoc :width 0)
         (update-in snapshot [:world :platforms 0] assoc :color nil)
         (update-in snapshot [:world :players player-id] dissoc :radius)
         (update-in snapshot [:world :players player-id] assoc :extra true)
         (update-in snapshot [:world :players player-id] assoc :x infinity)
         (update-in snapshot [:world :players player-id] assoc :vy nil)
         (update-in snapshot [:world :players player-id] assoc :radius 0)
         (update-in snapshot [:world :players player-id] assoc :spawn-locked? nil)
         (update-in snapshot [:world :players player-id] assoc :air-jumps-left -1)
         (update-in snapshot [:world :players player-id]
                    assoc :drop-through-platform-id :main)
         (update-in snapshot [:world :players player-id] assoc :facing :up)
         (update-in snapshot [:world :players player-id] assoc :color "url(javascript:bad)")
         (update-in snapshot [:world :players player-id] dissoc :dash-cooldown-left)
         (update-in snapshot [:world :players player-id] assoc :dash-ticks-left 9)
         (update-in snapshot [:world :players player-id] assoc :dash-ticks-left -1)
         (update-in snapshot [:world :players player-id] assoc :dash-ticks-left 2.5)
         (update-in snapshot [:world :players player-id] assoc :dash-cooldown-left -0.1)
         (update-in snapshot [:world :players player-id] assoc :dash-cooldown-left 2.6)
         (update-in snapshot [:world :players player-id] assoc :dash-cooldown-left infinity)
         (update-in snapshot [:world :players player-id] assoc :dash-stopped? nil)
         (update-in snapshot [:world :players player-id] assoc :dash-stopped? true)
         (update-in snapshot [:world :players player-id]
                    assoc :dash-ticks-left 3 :lifecycle :respawning :respawn-seconds-left 2)
         (update-in snapshot [:world :players player-id] dissoc :antiknockback-buffered?)
         (update-in snapshot [:world :players player-id] assoc :antiknockback-seconds-left 5.1)
         (update-in snapshot [:world :players player-id] assoc :antiknockback-seconds-left -1)
         (update-in snapshot [:world :players player-id] assoc :antiknockback-cooldown-left 10.5)
         (update-in snapshot [:world :players player-id] assoc :antiknockback-cooldown-left nil)
         (update-in snapshot [:world :players player-id] assoc :antiknockback-buffered? true)
         (update-in snapshot [:world :players player-id]
                    assoc :antiknockback-seconds-left 2 :lifecycle :respawning :respawn-seconds-left 2)
         (update-in snapshot [:world :players player-id] dissoc :recover-cooldown-left)
         (update-in snapshot [:world :players player-id] assoc :recover-cooldown-left 12.5)
         (update-in snapshot [:world :players player-id] assoc :recover-cooldown-left -1)
         (update-in snapshot [:world :players player-id] assoc :recover-buffered? nil)
         (update-in snapshot [:world :players player-id] assoc :recover-buffered? true)
         (update-in snapshot [:world :players player-id] dissoc :grenade-cooldown-left)
         (update-in snapshot [:world :players player-id] assoc :grenade-cooldown-left -0.1)
         (update-in snapshot [:world :players player-id] assoc :grenade-cooldown-left 13.5)
         (update-in snapshot [:world :players player-id] assoc :grenade-cooldown-left infinity)
         (update-in snapshot [:world :players player-id] dissoc :nova-charge)
         (update-in snapshot [:world :players player-id] assoc :nova-charge -0.1)
         (update-in snapshot [:world :players player-id] assoc :nova-charge 100.1)
         (update-in snapshot [:world :players player-id] assoc :nova-charge infinity)
         (assoc-in (assoc snapshot :world waiting-world)
                   [:world :players :player-1 :nova-charge] 10)
         (update-in snapshot [:world :players player-id] dissoc :nova-windup-ticks-left)
         (update-in snapshot [:world :players player-id] assoc :nova-windup-ticks-left -1)
         (update-in snapshot [:world :players player-id] assoc :nova-windup-ticks-left 11)
         (update-in snapshot [:world :players player-id] assoc :nova-windup-ticks-left 1.5)
         (update-in snapshot [:world :players player-id]
                    assoc :nova-windup-ticks-left 5 :lifecycle :respawning :respawn-seconds-left 2)
         (assoc-in (assoc snapshot :world waiting-world)
                   [:world :players :player-1 :nova-windup-ticks-left] 5)
         (assoc-in (assoc snapshot :world countdown-world)
                   [:world :players :player-1 :nova-windup-ticks-left] 5)
         (assoc-in (assoc snapshot :world finished-world)
                   [:world :players :player-1 :nova-windup-ticks-left] 5)
         (update-in snapshot [:world :players player-id] dissoc :ledge-side)
         (update-in snapshot [:world :players player-id] assoc :ledge-side :top)
         (update-in snapshot [:world :players player-id] assoc :ledge-hang-ticks-left -1)
         (update-in snapshot [:world :players player-id] assoc :ledge-hang-ticks-left 41)
         (update-in snapshot [:world :players player-id] assoc :ledge-grab-available? nil)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side :left :ledge-hang-ticks-left 0 :ledge-grab-available? false)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side :left :ledge-hang-ticks-left 10 :ledge-grab-available? true)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side nil :ledge-hang-ticks-left 10)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side :left :ledge-hang-ticks-left 10 :ledge-grab-available? false
                    :lifecycle :respawning :respawn-seconds-left 2)
         (assoc-in (assoc snapshot :world finished-world)
                   [:world :players :player-1]
                   (assoc (get-in finished-world [:players :player-1])
                          :ledge-side :left :ledge-hang-ticks-left 10 :ledge-grab-available? false))
         (update-in snapshot [:world :players player-id] dissoc :ledge-climb-ticks-left)
         (update-in snapshot [:world :players player-id] assoc :ledge-climb-ticks-left -1)
         (update-in snapshot [:world :players player-id] assoc :ledge-climb-ticks-left 9)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side :left :ledge-hang-ticks-left 5 :ledge-climb-ticks-left 4
                    :ledge-grab-available? false)
         (update-in snapshot [:world :players player-id]
                    assoc :ledge-side nil :ledge-climb-ticks-left 4)
         (update snapshot :world dissoc :projectiles)
         (update snapshot :world dissoc :next-event-id)
         (assoc-in snapshot [:world :projectiles] nil)
         (assoc-in snapshot [:world :projectiles] (list sample-grenade))
         (assoc-in snapshot [:world :next-event-id] 0)
         (assoc-in snapshot [:world :next-event-id] -1)
         (assoc-in snapshot [:world :next-event-id] 1.5)
         (assoc-in snapshot [:world :next-event-id] nil)
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(dissoc sample-grenade :radius)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :extra true)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :kind :nova)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :radius 5)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :lifetime-seconds-left 0)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :lifetime-seconds-left 1.6)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 1)
             (assoc-in [:world :projectiles] [sample-grenade]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :id 0)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles]
                       [sample-grenade (assoc sample-grenade :owner-id :player-2)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles]
                       [sample-grenade (assoc sample-grenade :id 2)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :projectiles] [(assoc sample-grenade :owner-id :player-99)]))
         (-> snapshot
             (assoc-in [:world :next-event-id] 3)
             (assoc-in [:world :players player-id :lifecycle] :respawning)
             (assoc-in [:world :players player-id :respawn-seconds-left] 2)
             (assoc-in [:world :players player-id :protection-seconds-left] 0)
             (assoc-in [:world :projectiles] [sample-grenade]))
         (assoc snapshot :world (assoc waiting-world :next-event-id 2 :projectiles [sample-grenade]))
         (assoc snapshot :world (assoc countdown-world :next-event-id 2 :projectiles [sample-grenade]))
         (assoc snapshot :world (assoc finished-world :next-event-id 2 :projectiles [sample-grenade]))
         (assoc-in snapshot [:world :match :simulation-tick] -1)
         (assoc-in snapshot [:world :match :simulation-tick] 1.5)
         (update-in snapshot [:world :match] dissoc :simulation-tick)
         (assoc snapshot :world (assoc waiting-world :match (assoc (:match waiting-world) :simulation-tick 1)))
         (assoc snapshot :world (assoc countdown-world :match (assoc (:match countdown-world) :simulation-tick 1)))
         (update-in snapshot [:world :players player-id] dissoc :last-hit-by)
         (update-in snapshot [:world :players player-id] dissoc :last-hit-tick)
         (update-in snapshot [:world :players player-id] assoc :last-hit-by :player-2)
         (update-in snapshot [:world :players player-id] assoc :last-hit-tick 0)
         (update-in snapshot [:world :players player-id] assoc :last-hit-by player-id :last-hit-tick 0)
         (update-in snapshot [:world :players player-id] assoc :last-hit-by :player-99 :last-hit-tick 0)
         (-> snapshot
             (assoc-in [:world :match :simulation-tick] 5)
             (update-in [:world :players player-id] assoc :last-hit-by :player-2 :last-hit-tick 6))
         (-> snapshot
             (assoc-in [:world :match :simulation-tick] 5)
             (update-in [:world :players] dissoc :player-4)
             (assoc-in [:world :match :contenders :player-4 :forfeited?] true)
             (assoc-in [:world :players :player-5]
                       (assoc (mundo/make-player "#22d3ee" 340 160)
                              :lifecycle :waiting :stocks 0
                              :last-hit-by :player-2 :last-hit-tick 5)))
         (assoc-in snapshot [:world :players "player-1"]
                   (get-in snapshot [:world :players player-id]))]]
    (testing "the current game factory scene is a complete snapshot"
      (is (esquema/snapshot-message? snapshot))
      (is (mensajes/server-message? snapshot))
      (is (esquema/snapshot-message?
           (assoc snapshot :tick esquema/safe-integer-maximum)))
      (is (esquema/snapshot-message?
           (assoc-in snapshot [:world :players player-id
                               :drop-through-platform-id] :left)))
      (is (esquema/snapshot-message?
           (update-in snapshot [:world :players player-id]
                      assoc :dash-ticks-left 8 :dash-cooldown-left 2.5 :dash-stopped? true))
          "an active dash at its bounds, stopped by a wall, is a valid state")
      (is (esquema/snapshot-message?
           (update-in snapshot [:world :players player-id]
                      assoc :antiknockback-seconds-left 5 :antiknockback-cooldown-left 10
                      :dash-ticks-left 4 :antiknockback-buffered? true))
          "an active Q at its bounds and a Q buffered during a dash are valid")
      (is (esquema/snapshot-message?
           (-> snapshot
               (update-in [:world :players player-id]
                          assoc :recover-cooldown-left 12 :dash-ticks-left 2 :recover-buffered? true
                          :accumulated-percentage 56.00000000000001)
               (assoc-in [:world :match :contenders player-id :accumulated-percentage]
                         56.00000000000001)))
          "a full E cooldown, an E buffered during a dash and fractional percentages are valid")
      (is (esquema/snapshot-message?
           (-> snapshot
               (update-in [:world :players player-id] assoc :grenade-cooldown-left 13 :nova-charge 17.5)
               (assoc-in [:world :next-event-id] 2)
               (assoc-in [:world :projectiles] [sample-grenade])))
          "a full R cooldown, fractional Nova charge, and one live grenade below next-event-id are valid in running")
      (is (esquema/snapshot-message?
           (assoc-in snapshot [:world :players player-id :nova-charge] 100))
          "full 100 Nova charge is valid")
      (is (esquema/snapshot-message?
           (assoc-in snapshot [:world :players player-id :nova-windup-ticks-left] 10))
          "active Nova windup within 1..10 is valid in running")
      (is (esquema/snapshot-message?
           (update-in snapshot [:world :players player-id]
                      assoc :ledge-side :left :ledge-hang-ticks-left 40 :ledge-grab-available? false))
          "active ledge hang within 1..40 is valid in running")
      (is (esquema/snapshot-message?
           (update-in snapshot [:world :players player-id]
                      assoc :ledge-side :left :ledge-climb-ticks-left 8 :ledge-grab-available? false))
          "active ledge climb within 1..8 is valid in running")
      (is (esquema/snapshot-message? (assoc snapshot :world finished-world))
          "a finished world with empty projectiles is valid")
      (is (esquema/snapshot-message?
           (-> snapshot
               (assoc-in [:world :match :simulation-tick] 10)
               (update-in [:world :players player-id] assoc :last-hit-by :player-2 :last-hit-tick 10)
               (update-in [:world :match :contenders :player-2]
                          assoc :forfeited? true :eliminations 1)
               (update-in [:world :players] dissoc :player-2)))
          "attribution pointing to a forfeited contender remains valid in snapshots")
      (is (nil? (:drop-through-platform-id
                 (get-in snapshot [:world :players player-id])))
          "the valid nullable platform state remains present in factory players"))
    (testing "unknown fields, missing fields, nils, and unsafe values are rejected"
      (doseq [message invalid-messages]
        (is (not (esquema/snapshot-message? message))
            (str "expected invalid snapshot: " (pr-str message)))
        (is (not (mensajes/server-message? message))
            (str "expected invalid server snapshot: " (pr-str message)))))))
