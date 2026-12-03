(ns clojure-arena.room-match-regression-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure-arena.combate :as combate]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.partida :as partida]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.sala :as sala]
            [clojure-arena.esquema :as esquema])
  (:import [java.util.concurrent CountDownLatch TimeUnit]))

(defn- apply-room [state message]
  (:room (sala/apply-room-message state message)))

(defn- join [state token]
  (apply-room state {:type :join :connection-token token}))

(defn- leave [state token]
  (apply-room state {:type :leave :connection-token token}))

(defn- tick [state]
  (apply-room state {:type :tick}))

(defn- ticks [state n]
  (nth (iterate tick state) n))

(defn- join-many [tokens]
  (reduce join sala/initial-room tokens))

(defn- set-player-state [state player-id fields]
  (-> state
      (update-in [:world :players player-id] merge fields)
      (update-in [:world :match :contenders player-id]
                 merge (select-keys fields [:stocks :accumulated-percentage]))))

(defn- member-players [state]
  (into {}
        (map (fn [[_ {:keys [player-id color]}]]
               [player-id (-> (sala/make-spawn-player color)
                              (assoc :lifecycle :waiting :stocks 0))]))
        (:members state)))

(defn- close-to? [actual expected]
  (<= (Math/abs (- (double actual) (double expected))) 1e-8))

(defn- await-room-agent! [room-agent]
  (is (await-for 4000 room-agent) "queued room actions should settle")
  (is (nil? (agent-error room-agent)) "the room agent should remain healthy"))

(deftest concurrent-agent-admissions-produce-one-shared-snapshot
  (let [delivered (atom [])
        room-agent (sala/make-room #(swap! delivered conj %))
        tokens [:connection-a :connection-b :connection-c :connection-d]
        ready (CountDownLatch. (count tokens))
        release (CountDownLatch. 1)
        workers (mapv (fn [token]
                        (future
                          (.countDown ready)
                          (.await release)
                          (sala/enqueue-room-message!
                           room-agent {:type :join :connection-token token})))
                      tokens)]
    (try
      (is (.await ready 2 TimeUnit/SECONDS) "all callers should reach the barrier")
      (.countDown release)
      (doseq [worker workers]
        (is (not= ::timeout (deref worker 4000 ::timeout))))
      (await-room-agent! room-agent)
      (sala/enqueue-room-message! room-agent {:type :tick})
      (await-room-agent! room-agent)
      (let [state (:room @room-agent)
            members (:members state)
            ids (set (map :player-id (vals members)))
            effect (first (peek @delivered))
            snapshot (:message effect)]
        (is (= (set tokens) (set (keys members))))
        (is (= #{:player-1 :player-2 :player-3 :player-4} ids))
        (is (= ids (set (keys (get-in state [:world :players])))))
        (is (= #{:cyan :crimson :amber :green} (set (map :color (vals members)))))
        (is (= (set tokens) (set (:connection-tokens effect))))
        (is (= (:world state) (:world snapshot)))
        (is (esquema/snapshot-message? snapshot))
        (is (= (mensajes/decode (pr-str snapshot)) snapshot)))
      (finally
        (.countDown release)
        (await-for 4000 room-agent)))))

(deftest snapshots-observers-forfeits-and-current-rematch-membership
  (let [two-entrants (ticks (join-many [:connection-a :connection-b]) 120)
        running-snapshot {:type :snapshot :tick (:tick two-entrants)
                          :world (:world two-entrants)}
        with-observers (-> two-entrants
                           (join :connection-c)
                           (join :connection-d))
        observer-d-input
        (:room (sala/apply-room-message
                with-observers
                {:type :input :connection-token :connection-d
                 :input (assoc mensajes/neutral-input :horizontal 1 :jump? true :drop? true :attack? true)}))
        ready-to-forfeit (set-player-state observer-d-input :player-1
                                           {:stocks 2 :accumulated-percentage 37})
        forfeited (leave ready-to-forfeit :connection-a)
        observer-left (leave forfeited :connection-c)
        before-reset (ticks observer-left 199)
        reset-room (tick before-reset)
        before-rematch (ticks reset-room 119)
        rematch (tick before-rematch)
        result (get-in forfeited [:world :match :result])]
    (testing "countdown expiry publishes a complete, wire-valid running world"
      (is (= :countdown (get-in (ticks (join-many [:connection-a :connection-b]) 119)
                                [:world :match :phase])))
      (is (= :running (get-in two-entrants [:world :match :phase])))
      (is (= 1 (get-in two-entrants [:world :match :id])))
      (is (= 180 (get-in two-entrants [:world :match :time-seconds-left])))
      (is (esquema/snapshot-message? running-snapshot)))
    (testing "late arrivals own snapshots but cannot enter the frozen contender roster"
      (is (= #{:player-1 :player-2}
             (set (keys (get-in with-observers [:world :match :contenders])))))
      (is (= :waiting (get-in with-observers [:world :players :player-3 :lifecycle])))
      (is (= 0 (get-in with-observers [:world :players :player-4 :stocks])))
      (is (= :green (get-in with-observers [:members :connection-d :color])))
      (is (= (assoc mensajes/neutral-input :horizontal 1)
             (get-in observer-d-input [:inputs-by-player :player-4])))
      (is (esquema/snapshot-message?
           {:type :snapshot :tick 120 :world (:world observer-d-input)})))
    (testing "a departing contender forfeits captured stats and decides the result"
      (is (= :finished (get-in forfeited [:world :match :phase])))
      (is (= [:last-contender :player-2]
             ((juxt :reason :winner-id) result)))
      (is (= {:color "#22d3ee" :stocks 2 :accumulated-percentage 37
              :eliminations 0 :self-falls 0 :forfeited? true}
             (get-in forfeited [:world :match :contenders :player-1])))
      (is (nil? (get-in forfeited [:world :players :player-1])))
      (is (= result (get-in observer-left [:world :match :result])))
      (is (not (contains? (get-in observer-left [:world :match :contenders])
                          :player-3)))
      (is (esquema/snapshot-message?
           {:type :snapshot :tick 120 :world (:world observer-left)})))
    (testing "intermission reset includes only currently connected members"
      (is (= :finished (get-in before-reset [:world :match :phase])))
      (is (= result (get-in before-reset [:world :match :result])))
      (is (= 1 (get-in before-reset [:world :match :id])))
      (is (close-to? (get-in before-reset [:world :match :intermission-seconds-left])
                     0.025))
      (is (= 320 (:tick reset-room)))
      (is (= :countdown (get-in reset-room [:world :match :phase])))
      (is (= 1 (get-in reset-room [:world :match :id])))
      (is (= 3 (get-in reset-room [:world :match :countdown-seconds-left])))
      (is (= #{:player-2 :player-4}
             (set (keys (get-in reset-room [:world :players])))))
      (is (= (member-players reset-room) (get-in reset-room [:world :players])))
      (is (= (:members observer-left) (:members reset-room)))
      (is (empty? (get-in reset-room [:world :match :contenders])))
      (is (nil? (get-in reset-room [:world :match :result])))
      (is (esquema/snapshot-message?
           {:type :snapshot :tick 320 :world (:world reset-room)})))
    (testing "the rematch starts with fresh protection and a new match ID"
      (is (= :countdown (get-in before-rematch [:world :match :phase])))
      (is (< 0.024 (get-in before-rematch [:world :match :countdown-seconds-left])
             0.026))
      (is (= :running (get-in rematch [:world :match :phase])))
      (is (= 2 (get-in rematch [:world :match :id])))
      (is (= #{:player-2 :player-4}
             (set (keys (get-in rematch [:world :match :contenders])))))
      (doseq [[player-id player] (get-in rematch [:world :players])]
        (is (= 2 (:protection-seconds-left player)))
        (is (= (:spawn-x player) (:x player)))
        (is (= (:spawn-y player) (:y player))))
      (is (esquema/snapshot-message?
           {:type :snapshot :tick 440 :world (:world rematch)})))))

(deftest time-limit-ranks-stocks-before-percentage-and-draws-exact-ties
  (let [contenders {:player-1 {:color "#22d3ee" :stocks 2
                               :accumulated-percentage 10 :forfeited? false}
                    :player-2 {:color "#e11d48" :stocks 3
                               :accumulated-percentage 90 :forfeited? false}}
        winner (partida/result-for contenders 0)
        tied (partida/result-for
              (assoc contenders
                     :player-1 {:color "#22d3ee" :stocks 2
                                :accumulated-percentage 10 :forfeited? false}
                     :player-2 {:color "#e11d48" :stocks 2
                                :accumulated-percentage 10 :forfeited? false})
              0)]
    (is (= [:time-limit :player-2 "#e11d48"]
           ((juxt :reason :winner-id :winner-color) winner)))
    (is (= :time-limit (:reason tied)))
    (is (nil? (:winner-id tied)))))

(defn- send-input [state token input-overrides]
  (apply-room state {:type :input
                     :connection-token token
                     :input (merge mensajes/neutral-input input-overrides)}))

(deftest room-abilities-cooldowns-nonrepeat-respawn-and-phase-pause
  (let [started (ticks (join-many [:connection-a :connection-b]) 120)
        landed (-> started
                   (set-player-state :player-1 {:x 340 :y 264 :vy 0 :spawn-locked? false
                                                :protection-seconds-left 0
                                                :accumulated-percentage 80
                                                :vx 120 :knockback-vx 120})
                   (set-player-state :player-2 {:x 420 :y 264 :vy 0 :spawn-locked? false
                                                :protection-seconds-left 0}))
        ;; E reduces percentage by 30% without changing stocks or velocity; Q preserves prior knockback
        after-qe (-> landed
                     (send-input :connection-a {:recover? true :antiknockback? true})
                     tick)
        ;; Next tick with no new input must NOT repeat Q/E/dash
        after-no-repeat (tick after-qe)
        ;; Buffered Q during dash does not leak across ring-out/respawn
        dashed (-> after-no-repeat
                   (send-input :connection-a {:dash? true})
                   tick
                   (send-input :connection-a {:antiknockback? true}))
        ringed-out (-> dashed
                       (set-player-state :player-1 {:x 900})
                       tick)
        ;; Respawn completes on the 120th later tick (3 s at 40 Hz)
        respawned (ticks ringed-out 120)
        ;; A finished match freezes body cooldowns through intermission ticks
        finished (leave after-no-repeat :connection-b)
        finished-later (ticks finished 10)]
    (testing "E preserves stocks/velocity and Q preserves prior knockback while consuming one-shot pulses"
      (is (close-to? 56 (get-in after-qe [:world :players :player-1 :accumulated-percentage])))
      (is (= 3 (get-in after-qe [:world :players :player-1 :stocks])))
      (is (pos? (get-in after-qe [:world :players :player-1 :knockback-vx])))
      (is (close-to? 12 (get-in after-qe [:world :players :player-1 :recover-cooldown-left])))
      (is (close-to? 10 (get-in after-qe [:world :players :player-1 :antiknockback-cooldown-left])))
      (is (close-to? 5 (get-in after-qe [:world :players :player-1 :antiknockback-seconds-left])))
      (is (close-to? 11.975 (get-in after-no-repeat [:world :players :player-1 :recover-cooldown-left]))))
    (testing "respawn resets physical cooldowns and buffered ability flags"
      (is (= :respawning (get-in ringed-out [:world :players :player-1 :lifecycle])))
      (is (false? (get-in ringed-out [:world :players :player-1 :antiknockback-buffered?])))
      (is (= :active (get-in respawned [:world :players :player-1 :lifecycle])))
      (is (zero? (get-in respawned [:world :players :player-1 :recover-cooldown-left])))
      (is (zero? (get-in respawned [:world :players :player-1 :antiknockback-cooldown-left])))
      (is (zero? (get-in respawned [:world :players :player-1 :dash-cooldown-left]))))
    (testing "cooldowns pause outside running ticks"
      (is (= :finished (get-in finished-later [:world :match :phase])))
      (doseq [k [:recover-cooldown-left :antiknockback-cooldown-left
                 :antiknockback-seconds-left]]
        (is (= (get-in finished [:world :players :player-1 k])
               (get-in finished-later [:world :players :player-1 k])))))))

(deftest room-dash-grenade-nova-multihit-and-finish-cancellation
  (let [started (ticks (join-many [:connection-a :connection-b :connection-c :connection-d]) 120)
        ;; Dash against solid :main side from outside left cannot tunnel through
        wall-dash (-> started
                      (set-player-state :player-1 {:x 145 :y 288 :vy 0 :facing :right
                                                   :spawn-locked? false :protection-seconds-left 0})
                      (send-input :connection-a {:dash? true})
                      (ticks 8))
        ;; Single swept grenade detonation and bounds-exit priority
        grenade-cast (-> started
                         (set-player-state :player-1 {:x 300 :y 264 :vy 0 :facing :right
                                                      :spawn-locked? false :protection-seconds-left 0})
                         (set-player-state :player-2 {:x 340 :y 264 :vy 0 :facing :left
                                                      :spawn-locked? false :protection-seconds-left 0})
                         (send-input :connection-a {:grenade? true})
                         tick)
        ;; Nova windup cancelled on match finish without frozen windup/projectiles
        nova-windup (-> started
                        (set-player-state :player-1 {:x 340 :y 264 :vy 0 :spawn-locked? false
                                                     :protection-seconds-left 0 :nova-charge 100})
                        (set-player-state :player-2 {:x 380 :y 264 :vy 0 :spawn-locked? false
                                                     :protection-seconds-left 0})
                        (send-input :connection-a {:nova? true})
                        tick)
        detonated (ticks nova-windup 10)
        finished-mid-windup (-> nova-windup
                                (leave :connection-b)
                                (leave :connection-c)
                                (leave :connection-d))]
    (testing "dash stops at solid :main without tunneling"
      (is (<= (get-in wall-dash [:world :players :player-1 :x]) 154))
      (is (true? (get-in wall-dash [:world :players :player-1 :dash-stopped?]))))
    (testing "grenade spawns once and Nova detonates once at 10th later tick"
      (is (= 1 (count (get-in grenade-cast [:world :projectiles]))))
      (is (close-to? 65 (get-in detonated [:world :players :player-2 :accumulated-percentage])))
      (is (zero? (get-in detonated [:world :players :player-1 :nova-charge]))))
    (testing "match finish clears live windups and projectiles for wire-valid :finished snapshot"
      (is (= :finished (get-in finished-mid-windup [:world :match :phase])))
      (is (empty? (get-in finished-mid-windup [:world :projectiles])))
      (is (zero? (get-in finished-mid-windup [:world :players :player-1 :nova-windup-ticks-left])))
      (is (esquema/snapshot-message?
           {:type :snapshot :tick (:tick finished-mid-windup)
            :world (:world finished-mid-windup)})))))

(deftest room-ledge-recovery-attribution-cutoff-and-four-client-snapshots
  (let [delivered (atom [])
        room-agent (sala/make-room #(swap! delivered conj %))
        tokens [:conn-1 :conn-2 :conn-3 :conn-4]]
    (try
      (doseq [t tokens]
        (sala/enqueue-room-message! room-agent {:type :join :connection-token t}))
      (dotimes [_ 120]
        (sala/enqueue-room-message! room-agent {:type :tick}))
      (await-room-agent! room-agent)
      (let [world-snap {:type :snapshot
                        :tick (:tick (:room @room-agent))
                        :world (get-in @room-agent [:room :world])}
            last-effect (first (peek @delivered))]
        (is (= (set tokens) (set (:connection-tokens last-effect))))
        (is (= (:world world-snap) (get-in last-effect [:message :world])))
        (is (esquema/snapshot-message? (:message last-effect)))
        (is (= (:message last-effect)
               (mensajes/decode (pr-str (:message last-effect))))))
      (finally
        (await-for 4000 room-agent)))
    (let [started (ticks (join-many [:c1 :c2 :c3]) 120)
          ;; Ledge capture, 40-tick hang, no regrab until climb/landing
          ledge-grab (-> started
                         (set-player-state :player-1 {:x 150 :y 290 :vy 40 :spawn-locked? false
                                                      :protection-seconds-left 0})
                         tick)
          expired (ticks ledge-grab 40)
          climbed (-> ledge-grab
                      (send-input :c1 {:jump? true})
                      (ticks 9))
          ;; 8-second (320-tick) attribution cutoff vs simultaneous ring-outs
          hit-world (-> started
                        (set-player-state :player-1 {:x 340 :y 264 :vy 0 :spawn-locked? false
                                                     :protection-seconds-left 0 :facing :right})
                        (set-player-state :player-2 {:x 380 :y 264 :vy 0 :spawn-locked? false
                                                     :protection-seconds-left 0})
                        (set-player-state :player-3 {:x 400 :y 264 :vy 0 :spawn-locked? false
                                                     :protection-seconds-left 0})
                        (send-input :c1 {:attack? true})
                        tick)
          stale (ticks hit-world 321)
          simultaneous-ko (-> stale
                              (set-player-state :player-2 {:x 900})
                              (set-player-state :player-3 {:x 900})
                              tick)]
      (is (= :left (get-in ledge-grab [:world :players :player-1 :ledge-side])))
      (is (nil? (get-in expired [:world :players :player-1 :ledge-side])))
      (is (false? (get-in expired [:world :players :player-1 :ledge-grab-available?])))
      (is (nil? (get-in climbed [:world :players :player-1 :ledge-side])))
      (is (true? (get-in climbed [:world :players :player-1 :ledge-grab-available?])))
      (is (= 1 (get-in simultaneous-ko [:world :match :contenders :player-2 :self-falls])))
      (is (= 1 (get-in simultaneous-ko [:world :match :contenders :player-3 :self-falls])))
      (is (zero? (get-in simultaneous-ko [:world :match :contenders :player-1 :eliminations]))))))
