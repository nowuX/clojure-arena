(ns clojure-arena.client-test
  (:require [cljs.test :refer-macros [deftest is use-fixtures]]
            [clojure-arena.cliente :as cliente]
            [clojure-arena.colisiones :as colisiones]
            [clojure-arena.panel :as panel]
            [clojure-arena.controles :as controles]
            [clojure-arena.mensajes :as mensajes]
            [clojure-arena.dibujo :as dibujo]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.fixtures :as fixtures]))

(def playable-world
  (assoc-in fixtures/single-platform-world [:players :player-1 :spawn-locked?] false))

(def draw-scene dibujo/draw-world)
(defn label-canvas []
  #js {:getContext (fn [_] #js {:fillText (fn [& _])})})
(def render-panel panel/render-players!)

(def callbacks (atom {}))
(def next-id (atom 0))
(def listeners (atom {}))
(def target (atom nil))
(def canvas-target (atom nil))

(defn fire-frame! [timestamp]
  (let [[id callback] (first @callbacks)]
    (assert callback "No RAF scheduled")
    (swap! callbacks dissoc id)
    (callback timestamp)))

(defn key-event! [type code & [repeat?]]
  (let [event (js/Event. type #js {:cancelable true})]
    (aset event "code" code)
    (aset event "repeat" (boolean repeat?))
    (.dispatchEvent @target event)))

(use-fixtures :each
  (fn [run]
    (let [names ["window" "document" "requestAnimationFrame" "cancelAnimationFrame"]
          saved (mapv #(aget js/globalThis %) names)
          event-target (js/EventTarget.)
          add (.-addEventListener event-target)
          remove (.-removeEventListener event-target)]
      (reset! callbacks {})
      (reset! listeners {})
      (reset! target event-target)
      (reset! canvas-target (js/EventTarget.))
      (set! (.-addEventListener event-target)
            (fn [type listener]
              (swap! listeners update type (fnil conj #{}) listener)
              (.call add event-target type listener)))
      (set! (.-removeEventListener event-target)
            (fn [type listener]
              (swap! listeners update type disj listener)
              (.call remove event-target type listener)))
      (aset js/globalThis "window" event-target)
      (aset js/globalThis "document" #js {:getElementById (fn [id] (case id "arena" @canvas-target "status" #js {} nil))})
      (aset js/globalThis "requestAnimationFrame"
            (fn [callback]
              (let [id (swap! next-id inc)]
                (swap! callbacks assoc id callback)
                id)))
      (aset js/globalThis "cancelAnimationFrame" #(swap! callbacks dissoc %))
      (reset! cliente/world playable-world)
      (try
        (with-redefs [dibujo/draw-world (fn [& _])
                      panel/render-players! (fn [& _])]
          (cliente/stop!)
          (run)
          (cliente/stop!))
        (finally
          (doseq [[name value] (map vector names saved)]
            (if (undefined? value)
              (js/Reflect.deleteProperty js/globalThis name)
              (aset js/globalThis name value))))))))

(deftest fixed-ticks-carry-subticks-and-bound-pauses
  (let [ticks (atom [])]
    (with-redefs [mundo/step (fn [world inputs dt]
                              (swap! ticks conj [inputs dt]) world)]
      (cliente/init)
      (fire-frame! 0)
      (fire-frame! 10)
      (is (empty? @ticks))
      (fire-frame! 30)
      (is (= 1 (count @ticks)))
      (fire-frame! 125)
      (is (= 5 (count @ticks)))
      (fire-frame! 10000)
      (is (= 9 (count @ticks)))
      (is (every? #(= 0.025 (second %)) @ticks))
      (is (= 1 (count @callbacks))))))

(deftest repeated-init-leaves-one-loop-and-resets-time
  (let [ticks (atom 0)]
    (with-redefs [mundo/step (fn [world _ _] (swap! ticks inc) world)]
      (dotimes [_ 4] (cliente/init) (is (= 1 (count @callbacks))))
      (fire-frame! 5000)
      (is (zero? @ticks))
      (fire-frame! 5100)
      (is (= 4 @ticks))
      (cliente/stop!)
      (is (empty? @callbacks)))))

(deftest horizontal-key-lifetimes-and-clean-listeners
  (cliente/init)
  (key-event! "keydown" "KeyD")
  (key-event! "keydown" "KeyD" true)
  (is (= (assoc mensajes/neutral-input :horizontal 1) (controles/read-inputs)))
  (key-event! "keydown" "KeyA")
  (is (= 0 (controles/horizontal-input)))
  (key-event! "keyup" "KeyD")
  (is (= -1 (controles/horizontal-input)))
  (.dispatchEvent @target (js/Event. "blur"))
  (is (= 0 (controles/horizontal-input)))
  (key-event! "keydown" "KeyD")
  (cliente/init)
  (is (= 0 (controles/horizontal-input)))
  (is (= {"keydown" 1 "keyup" 1 "blur" 1} (update-vals @listeners count)))
  (cliente/stop!)
  (is (every? empty? (vals @listeners))))

(deftest equivalent-ticks-across-render-cadences
  (let [simulate (fn [timestamps]
                   (reset! cliente/world playable-world)
                   (cliente/init)
                   (key-event! "keydown" "KeyD")
                   (doseq [timestamp timestamps] (fire-frame! timestamp))
                   @cliente/world)
        fast (simulate (range 0 1001 10))
        slow (simulate (range 0 1001 100))]
    (is (= fast slow))
    (is (< (abs (- 595.25 (get-in fast [:players :player-1 :x]))) 1e-8))))

(deftest blur-and-both-directions-brake-the-existing-motion
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "KeyD")
  (doseq [timestamp (range 25 251 25)] (fire-frame! timestamp))
  (is (= 220 (get-in @cliente/world [:players :player-1 :vx])))
  (key-event! "keydown" "KeyA")
  (fire-frame! 275)
  (is (= 192.5 (get-in @cliente/world [:players :player-1 :vx])))
  (key-event! "keyup" "KeyA")
  (.dispatchEvent @target (js/Event. "blur"))
  (fire-frame! 300)
  (is (= 165 (get-in @cliente/world [:players :player-1 :vx])))
  (doseq [timestamp (range 325 476 25)] (fire-frame! timestamp))
  (is (zero? (get-in @cliente/world [:players :player-1 :vx])))
  (cliente/stop!)
  (key-event! "keydown" "KeyD")
  (is (zero? (controles/horizontal-input)))
  (is (empty? @callbacks)))

(deftest per-tick-directions-agree-across-render-cadences
  (let [script (vec (concat (repeat 12 1) (repeat 16 -1) (repeat 12 0)))
        simulate (fn [timestamps]
                   (let [tick (atom -1)]
                     (cliente/stop!)
                     (reset! cliente/world playable-world)
                     (with-redefs [controles/read-inputs
                                   (fn [] {:horizontal (get script (swap! tick inc) 0)})]
                       (cliente/init)
                       (doseq [timestamp timestamps] (fire-frame! timestamp))
                       (is (= 39 @tick))
                       @cliente/world)))
        fast (simulate (range 0 1001 10))
        slow (simulate (range 0 1001 100))]
    (is (= fast slow))))

(deftest fast-jump-tap-survives-reads-and-subtick-frame
  (let [seen (atom [])]
    (with-redefs [mundo/step (fn [world inputs _] (swap! seen conj inputs) world)]
      (cliente/init)
      (fire-frame! 0)
      (key-event! "keydown" "KeyW")
      (key-event! "keyup" "KeyW")
      (is (:jump? (controles/read-inputs)))
      (is (:jump? (controles/read-inputs)))
      (fire-frame! 10)
      (is (:jump? (controles/read-inputs)))
      (fire-frame! 100)
      (is (= [true false false false] (mapv #(get-in % [:player-1 :jump?]) @seen)))
      (is (false? (:jump? (controles/read-inputs)))))))

(deftest held-w-requires-a-fresh-press
  (cliente/init)
  (key-event! "keydown" "KeyW")
  (is (:jump? (controles/consume-inputs!)))
  (key-event! "keydown" "KeyW" true)
  (key-event! "keydown" "KeyW")
  (is (false? (:jump? (controles/consume-inputs!))))
  (key-event! "keyup" "KeyW")
  (key-event! "keydown" "KeyW")
  (is (:jump? (controles/consume-inputs!))))

(deftest blur-stop-and-restart-discard-pending-actions
  (cliente/init)
  (doseq [reset-input! [#(.dispatchEvent @target (js/Event. "blur"))
                       cliente/stop! cliente/init]]
    (cliente/init)
    (key-event! "keydown" "KeyW")
    (key-event! "keydown" "KeyD")
    (reset-input!)
    (is (= mensajes/neutral-input (controles/read-inputs)))))

(deftest held-spawn-input-waits-for-landing-and-discards-old-w
  (reset! cliente/world fixtures/single-platform-world)
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "KeyD")
  (key-event! "keydown" "KeyW")
  (let [landed-at (loop [tick 1]
                    (assert (< tick 50))
                    (fire-frame! (* 25 tick))
                    (if (get-in @cliente/world [:players :player-1 :spawn-locked?])
                      (do (is (= 400 (get-in @cliente/world [:players :player-1 :x])))
                          (recur (inc tick)))
                      tick))]
    (is (= 400 (get-in @cliente/world [:players :player-1 :x])))
    (is (false? (:jump? (controles/read-inputs))))
    (fire-frame! (* 25 (inc landed-at)))
    (is (> (get-in @cliente/world [:players :player-1 :x]) 400))
    (is (colisiones/grounded? (fixtures/player-of @cliente/world) (first (:platforms @cliente/world))))))

(deftest real-key-jump-sequence-agrees-across-frame-cadences
  (let [consume controles/consume-inputs!
        step mundo/step
        simulate (fn [timestamps]
                   (let [tick (atom 0)
                         seen (atom [])]
                     (cliente/stop!)
                     (reset! cliente/world fixtures/single-platform-world)
                     (with-redefs
                       [controles/consume-inputs!
                        (fn []
                          (case (swap! tick inc)
                            1 (do (key-event! "keydown" "KeyD")
                                  (key-event! "keydown" "KeyW"))
                            2 (key-event! "keyup" "KeyW")
                            20 (do (key-event! "keyup" "KeyD")
                                   (key-event! "keydown" "KeyA")
                                   (key-event! "keydown" "KeyW"))
                            21 (key-event! "keyup" "KeyW")
                            30 (do (key-event! "keyup" "KeyA")
                                   (key-event! "keydown" "KeyD")
                                   (key-event! "keydown" "KeyW"))
                            31 (key-event! "keyup" "KeyW")
                            40 (key-event! "keyup" "KeyD")
                            60 (key-event! "keydown" "KeyW")
                            61 (key-event! "keyup" "KeyW")
                            nil)
                          (consume))
                        mundo/step
                        (fn [world inputs dt]
                          (let [next-world (step world inputs dt)]
                            (swap! seen conj {:input inputs :world next-world})
                            next-world))]
                       (cliente/init)
                       (doseq [timestamp timestamps] (fire-frame! timestamp))
                       (is (= 80 @tick))
                       @seen)))
        fast (simulate (range 0 2001 10))
        slow (simulate (range 0 2001 100))]
    (is (= fast slow))
    (is (= -395.5 (get-in fast [19 :world :players :player-1 :vy])))
    (is (= -395.5 (get-in fast [29 :world :players :player-1 :vy])))
    (is (zero? (get-in fast [29 :world :players :player-1 :air-jumps-left])))
    (is (true? (get-in fast [59 :input :player-1 :jump?])))
    (is (pos? (get-in fast [59 :world :players :player-1 :vy])))
    (is (= 1 (get-in (last fast) [:world :players :player-1 :air-jumps-left])))))

(deftest repeated-lifecycle-clears-stale-jumps-and-allows-a-fresh-launch
  (dotimes [_ 4]
    (cliente/init)
    (is (= 1 (count @callbacks)))
    (is (= {"keydown" 1 "keyup" 1 "blur" 1} (update-vals @listeners count)))
    (key-event! "keydown" "KeyD")
    (key-event! "keydown" "KeyW")
    (cliente/stop!)
    (is (empty? @callbacks))
    (is (every? empty? (vals @listeners)))
    (is (= mensajes/neutral-input (controles/read-inputs))))
  (reset! cliente/world (update-in playable-world [:players :player-1] assoc :y 264 :vy 0))
  (cliente/init)
  (fire-frame! 0)
  (fire-frame! 25)
  (is (zero? (get-in @cliente/world [:players :player-1 :vy])))
  (key-event! "keydown" "KeyW")
  (key-event! "keyup" "KeyW")
  (fire-frame! 50)
  (is (= -395.5 (get-in @cliente/world [:players :player-1 :vy]))))

(deftest focus-loss-discards-a-jump-before-its-tick
  (reset! cliente/world (update-in playable-world [:players :player-1] assoc :y 264 :vy 0))
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "KeyW")
  (key-event! "keyup" "KeyW")
  (.dispatchEvent @target (js/Event. "blur"))
  (fire-frame! 25)
  (is (colisiones/grounded? (fixtures/player-of @cliente/world) (first (:platforms @cliente/world))))
  (key-event! "keydown" "KeyW")
  (fire-frame! 50)
  (is (= -395.5 (get-in @cliente/world [:players :player-1 :vy]))))

(deftest renderer-uses-each-platform-entry-once
  (let [drawn (atom [])
        snapshot mundo/initial-world]
    (with-redefs [dibujo/draw-background (fn [_])
                  dibujo/draw-player (fn [_ _])
                  dibujo/draw-platform (fn [_ platform] (swap! drawn conj platform))]
      (draw-scene (label-canvas) snapshot)
      (is (= (:platforms snapshot) @drawn))
      (is (= mundo/initial-world snapshot)))))

(deftest quick-drop-tap-survives-until-one-of-four-ticks
  (let [seen (atom [])]
    (with-redefs [mundo/step (fn [world inputs _] (swap! seen conj inputs) world)]
      (cliente/init)
      (fire-frame! 0)
      (key-event! "keydown" "KeyS")
      (key-event! "keyup" "KeyS")
      (is (:drop? (controles/read-inputs)))
      (is (:drop? (controles/read-inputs)))
      (fire-frame! 10)
      (is (:drop? (controles/read-inputs)))
      (fire-frame! 100)
      (is (= [true false false false] (mapv #(get-in % [:player-1 :drop?]) @seen)))
      (is (false? (:drop? (controles/read-inputs)))))))

(deftest held-s-and-autorepeat-need-a-fresh-press
  (cliente/init)
  (key-event! "keydown" "KeyS")
  (is (:drop? (controles/consume-inputs!)))
  (key-event! "keydown" "KeyS" true)
  (key-event! "keydown" "KeyS")
  (is (false? (:drop? (controles/consume-inputs!))))
  (key-event! "keyup" "KeyS")
  (key-event! "keydown" "KeyS")
  (is (:drop? (controles/consume-inputs!))))

(deftest jump-drop-and-held-direction-have-independent-lifetimes
  (cliente/init)
  (doseq [code ["KeyW" "KeyS" "KeyA" "KeyD"]]
    (key-event! "keydown" code))
  (is (= (assoc mensajes/neutral-input :jump? true :drop? true) (controles/consume-inputs!)))
  (is (= mensajes/neutral-input (controles/read-inputs)))
  (key-event! "keyup" "KeyA")
  (is (= (assoc mensajes/neutral-input :horizontal 1) (controles/consume-inputs!)))
  (is (= 1 (controles/horizontal-input))))

(deftest lifecycle-clears-s-w-and-directions-together
  (doseq [clear-input! [#(.dispatchEvent @target (js/Event. "blur"))
                       cliente/stop! cliente/init]]
    (cliente/init)
    (doseq [code ["KeyW" "KeyS" "KeyD"]] (key-event! "keydown" code))
    (clear-input!)
    (is (= mensajes/neutral-input (controles/read-inputs)))))

(deftest captured-drop-leaves-the-supporting-semisolid
  (let [platform (first (filter #(= :left (:id %)) (:platforms mundo/initial-world)))]
    (reset! cliente/world (update-in mundo/initial-world [:players :player-1] assoc
                                 :x 260 :y 194 :vy 0 :spawn-locked? false))
    (cliente/init)
    (fire-frame! 0)
    (key-event! "keydown" "KeyS")
    (fire-frame! 25)
    (is (not (colisiones/grounded? (fixtures/player-of @cliente/world) platform)))
    (is (= :left (get-in @cliente/world [:players :player-1 :drop-through-platform-id])))
    (is (> (get-in @cliente/world [:players :player-1 :y]) 194))
    (is (false? (:drop? (controles/read-inputs))))))

(deftest holding-s-does-not-drop-again-after-landing-on-the-next-semisolid
  (let [upper {:id :upper :type :semisolid :x 100 :y 200 :width 100 :height 8}
        lower (assoc upper :id :lower :y 260)]
    (reset! cliente/world {:platforms [upper lower]
                          :players {:player-1 (assoc (fixtures/player-of mundo/initial-world)
                                         :x 150 :y 184 :vy 0 :vx 0 :spawn-locked? false)}})
    (cliente/init)
    (fire-frame! 0)
    (key-event! "keydown" "KeyS")
    (fire-frame! 25)
    (is (= :upper (get-in @cliente/world [:players :player-1 :drop-through-platform-id])))
    (doseq [timestamp (range 50 1001 25)] (fire-frame! timestamp))
    (is (= :lower (:id (colisiones/supporting-platform (fixtures/player-of @cliente/world)
                                                (:platforms @cliente/world)))))
    (key-event! "keydown" "KeyS" true)
    (fire-frame! 1025)
    (is (colisiones/grounded? (fixtures/player-of @cliente/world) lower))
    (key-event! "keyup" "KeyS")
    (key-event! "keydown" "KeyS")
    (fire-frame! 1050)
    (is (= :lower (get-in @cliente/world [:players :player-1 :drop-through-platform-id])))
    (is (> (get-in @cliente/world [:players :player-1 :y]) 244))))

(deftest a-drop-tap-lost-on-blur-does-not-cross-the-platform
  (let [semi (first (filter #(= :left (:id %)) (:platforms mundo/initial-world)))]
    (reset! cliente/world (update-in mundo/initial-world [:players :player-1] assoc
                                 :x 260 :y 194 :vy 0 :spawn-locked? false))
    (cliente/init)
    (fire-frame! 0)
    (key-event! "keydown" "KeyS")
    (key-event! "keyup" "KeyS")
    (.dispatchEvent @target (js/Event. "blur"))
    (fire-frame! 25)
    (is (colisiones/grounded? (fixtures/player-of @cliente/world) semi))
    (is (nil? (get-in @cliente/world [:players :player-1 :drop-through-platform-id])))))

(deftest renderer-draws-one-to-four-independent-bodies-without-changing-state
  (doseq [n (range 1 5)]
    (let [players (into {} (take n (:players mundo/initial-world)))
          snapshot (assoc mundo/initial-world :players players)
          drawn (atom [])]
      (with-redefs [dibujo/draw-background (fn [_])
                    dibujo/draw-platform (fn [_ _])
                    dibujo/draw-player (fn [_ player] (swap! drawn conj player))]
        (draw-scene (label-canvas) snapshot)
        (is (= n (count @drawn)))
        (is (= (set (vals players)) (set @drawn)))
        (is (= players (:players snapshot)))))))

(deftest local-controls-reach-only-player-1-while-every-body-advances
  (reset! cliente/world (-> mundo/initial-world
                           (assoc :platforms [])
                           (update :players update-vals #(assoc % :spawn-locked? false))))
  (cliente/init)
  (fire-frame! 0)
  (doseq [code ["KeyD" "KeyW" "KeyS"]] (key-event! "keydown" code))
  (fire-frame! 25)
  (let [players (:players @cliente/world)]
    (is (= 22 (get-in players [:player-1 :vx])))
    (is (= -395.5 (get-in players [:player-1 :vy])))
    (is (= 0 (get-in players [:player-1 :air-jumps-left])))
    (doseq [id [:player-2 :player-3 :player-4]]
      (is (zero? (get-in players [id :vx])))
      (is (= 24.5 (get-in players [id :vy])))
      (is (= 1 (get-in players [id :air-jumps-left]))))
  (is (= (assoc mensajes/neutral-input :horizontal 1) (controles/read-inputs)))))

(deftest local-controls-do-not-create-a-missing-player-1
  (reset! cliente/world (-> mundo/initial-world
                           (assoc :platforms [])
                           (update :players dissoc :player-1)))
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "KeyD")
  (key-event! "keydown" "KeyW")
  (fire-frame! 25)
  (is (= #{:player-2 :player-3 :player-4} (set (keys (:players @cliente/world)))))
  (doseq [player (vals (:players @cliente/world))]
    (is (zero? (:vx player)))
    (is (= 24.5 (:vy player))))
  (is (false? (:jump? (controles/read-inputs)))))

(deftest key-intention-changes-facing-before-momentum-and-neutral-input-keeps-it
  (reset! cliente/world (-> playable-world
                           (assoc :platforms [])
                           (update-in [:players :player-1] assoc :vx 100)))
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "KeyA")
  (fire-frame! 25)
  (is (= :left (get-in @cliente/world [:players :player-1 :facing])))
  (is (= 78 (get-in @cliente/world [:players :player-1 :vx])))
  (key-event! "keydown" "KeyD")
  (fire-frame! 50)
  (is (= :left (get-in @cliente/world [:players :player-1 :facing])))
  (is (= 50.5 (get-in @cliente/world [:players :player-1 :vx])))
  (.dispatchEvent @target (js/Event. "blur"))
  (fire-frame! 75)
  (is (= :left (get-in @cliente/world [:players :player-1 :facing])))
  (is (= 23 (get-in @cliente/world [:players :player-1 :vx])))
  (key-event! "keydown" "KeyD")
  (fire-frame! 100)
  (is (= :right (get-in @cliente/world [:players :player-1 :facing]))))

(deftest renderer-places-a-neutral-dot-on-the-remembered-side
  (doseq [[facing dot-x] [[:left 392] [:right 408]]]
    (let [arcs (atom [])
          context #js {:beginPath (fn [])
                       :arc (fn [x y radius _start _end]
                              (this-as ctx
                                (swap! arcs conj [x y radius (.-fillStyle ctx)])))
                       :fill (fn [])}
          canvas #js {:getContext (fn [_] context)}
          player (assoc (mundo/make-player "#22d3ee" 400 160) :facing facing)]
      (dibujo/draw-player canvas player)
      (is (= [[400 160 16 "#22d3ee"] [dot-x 160 3 "#f2f2f2"]] @arcs))
      (is (= facing (:facing player)))
      (is (= 400 (:x player))))))

(defn pointer-event! [event-target button]
  (let [event (js/Event. "pointerdown" #js {:cancelable true})]
    (aset event "button" button)
    (.dispatchEvent event-target event)))

(deftest short-primary-clicks-coalesce-and-reach-only-one-of-four-ticks
  (let [seen (atom [])]
    (with-redefs [mundo/step (fn [world inputs _] (swap! seen conj inputs) world)]
      (cliente/init)
      (fire-frame! 0)
      (pointer-event! @canvas-target 0)
      (pointer-event! @canvas-target 0)
      (is (:attack? (controles/read-inputs)))
      (is (:attack? (controles/read-inputs)))
      (fire-frame! 10)
      (is (:attack? (controles/read-inputs)))
      (fire-frame! 100)
      (is (= [true false false false] (mapv #(get-in % [:player-1 :attack?]) @seen)))
      (fire-frame! 200)
      (is (= 1 (count (filter #(get-in % [:player-1 :attack?]) @seen)))))))

(deftest other-buttons-and-outside-canvas-do-not-request-melee
  (cliente/init)
  (doseq [button [1 2]] (pointer-event! @canvas-target button))
  (pointer-event! @target 0)
  (pointer-event! (js/EventTarget.) 0)
  (is (false? (:attack? (controles/consume-inputs!)))))

(deftest blur-stop-and-restart-discard-pending-melee
  (doseq [clear! [#(.dispatchEvent @target (js/Event. "blur"))
                 cliente/stop! cliente/init]]
    (cliente/init)
    (pointer-event! @canvas-target 0)
    (is (:attack? (controles/read-inputs)))
    (clear!)
    (is (false? (:attack? (controles/read-inputs))))))

(deftest replacing-the-canvas-removes-the-old-pointer-listener
  (cliente/init)
  (let [old-canvas @canvas-target]
    (reset! canvas-target (js/EventTarget.))
    (cliente/init)
    (pointer-event! old-canvas 0)
    (is (false? (:attack? (controles/read-inputs))))
    (pointer-event! @canvas-target 0)
    (is (:attack? (controles/consume-inputs!)))
    (cliente/stop!)
    (pointer-event! @canvas-target 0)
    (is (false? (:attack? (controles/read-inputs))))))

(deftest attack-jump-drop-and-direction-have-independent-input-lifetimes
  (cliente/init)
  (doseq [code ["KeyD" "KeyW" "KeyS"]] (key-event! "keydown" code))
  (pointer-event! @canvas-target 0)
  (is (= (assoc mensajes/neutral-input :horizontal 1 :jump? true :drop? true :attack? true)
         (controles/consume-inputs!)))
  (is (= (assoc mensajes/neutral-input :horizontal 1)
         (controles/read-inputs))))

(defn panel-node []
  (let [children (atom [])
        attributes (atom {})
        node #js {:style #js {} :children children
                  :setAttribute (fn [key value] (swap! attributes assoc key value))
                  :getAttribute (fn [key] (get @attributes key))
                  :appendChild #(swap! children conj %)
                  :replaceChildren #(reset! children [])}]
    node))

(deftest player-panel-uses-identities-swatches-and-unbounded-values
  (let [players-panel (panel-node)
        doc #js {:getElementById (fn [id] (when (= id "players") players-panel))
                 :createElement (fn [_] (panel-node))}
        snapshot (assoc mundo/initial-world :players
                        {:player-2 (assoc (get-in mundo/initial-world [:players :player-2]) :accumulated-percentage 140)
                         :player-1 (assoc (get-in mundo/initial-world [:players :player-1]) :accumulated-percentage 50)})]
    (with-redefs [js/document doc]
      (render-panel snapshot)
      (let [rows @(.-children players-panel)
            fields (mapv #(deref (.-children %)) rows)]
        (is (= ["player-1" "player-2"] (mapv #(.-textContent (nth % 1)) fields)))
        (is (= ["50 %" "140 %"] (mapv #(.-textContent (nth % 2)) fields)))
        (is (= ["#22d3ee" "#e11d48"]
               (mapv #(.-backgroundColor (.-style (first %))) fields))))
      (render-panel (assoc snapshot :players {}))
      (is (empty? @(.-children players-panel))))
    (is (= 140 (get-in snapshot [:players :player-2 :accumulated-percentage])))))

(deftest canvas-and-player-panel-read-the-same-world-for-a-frame
  (let [seen (atom [])]
    (with-redefs [dibujo/draw-world (fn [_ snapshot] (swap! seen conj snapshot))
                  panel/render-players! (fn [snapshot] (swap! seen conj snapshot))]
      (cliente/init)
      (fire-frame! 0)
      (fire-frame! 25)
      (doseq [[drawn displayed] (partition 2 @seen)]
        (is (identical? drawn displayed))))))

(deftest local-combat-and-jumps-agree-across-render-cadences
  (let [consume controles/consume-inputs!
        step mundo/step
        settled (nth (iterate #(mundo/step % {} 0.025) mundo/initial-world) 40)
        simulate
        (fn [timestamps]
          (let [tick (atom 0) seen (atom [])]
            (cliente/stop!)
            (reset! cliente/world settled)
            (with-redefs
              [controles/consume-inputs!
               (fn []
                 (case (swap! tick inc)
                   1 (do (key-event! "keydown" "KeyA")
                         (key-event! "keydown" "KeyW")
                         (pointer-event! @canvas-target 0))
                   2 (key-event! "keyup" "KeyW")
                   10 (key-event! "keyup" "KeyA")
                   12 (key-event! "keydown" "KeyW")
                   13 (key-event! "keyup" "KeyW")
                   20 (key-event! "keydown" "KeyD")
                   21 (pointer-event! @canvas-target 0)
                   22 (key-event! "keyup" "KeyD")
                   25 (key-event! "keydown" "KeyS")
                   26 (key-event! "keyup" "KeyS")
                   nil)
                 (consume))
               mundo/step
               (fn [world inputs dt]
                 (let [next-world (step world inputs dt)]
                   (swap! seen conj next-world)
                   next-world))]
              (cliente/init)
              (doseq [timestamp timestamps] (fire-frame! timestamp))
              (is (= 40 @tick))
              @seen)))
        fast (simulate (range 0 1001 10))
        slow (simulate (range 0 1001 100))
        first-world (first fast)]
    (is (= fast slow))
    (is (= :left (get-in first-world [:players :player-1 :facing])))
    (is (= 1 (get-in first-world [:players :player-1 :air-jumps-left])))
    (is (= 10 (get-in first-world [:players :player-4 :accumulated-percentage])))
    (is (< (abs (+ 184 (get-in first-world [:players :player-4 :knockback-vx]))) 1e-8))
    (is (= 0 (get-in fast [11 :players :player-1 :air-jumps-left])))))

(deftest simultaneous-direction-jump-drop-and-click-use-one-frame-world
  (let [ledge {:id :ledge :type :semisolid :x 100 :y 200 :width 200 :height 8}
        a (assoc (mundo/make-player "#22d3ee" 150 184) :spawn-locked? false)
        b (assoc (mundo/make-player "#e11d48" 190 184) :spawn-locked? false)
        players-panel (panel-node)
        status #js {}
        doc #js {:getElementById (fn [id] (case id "arena" @canvas-target "players" players-panel "status" status nil))
                 :createElement (fn [_] (panel-node))}
        drawn (atom nil)]
    (reset! cliente/world {:platforms [ledge] :players {:player-1 a :player-2 b}})
    (with-redefs [js/document doc
                  dibujo/draw-world (fn [_ snapshot] (reset! drawn snapshot))
                  panel/render-players! render-panel]
      (cliente/init)
      (fire-frame! 0)
      (doseq [code ["KeyD" "KeyW" "KeyS"]] (key-event! "keydown" code))
      (pointer-event! @canvas-target 0)
      (fire-frame! 25)
      (let [snapshot @drawn
            attacker (get-in snapshot [:players :player-1])
            target-player (get-in snapshot [:players :player-2])
            rows @(.-children players-panel)]
        (is (identical? snapshot @cliente/world))
        (is (= :ledge (:drop-through-platform-id attacker)))
        (is (= 1 (:air-jumps-left attacker)) "drop wins over the simultaneous jump")
        (is (> (:y attacker) 184))
        (is (= :right (:facing attacker)))
        (is (= 1 (:melee-resolved-strike-id attacker)))
        (is (= 10 (:accumulated-percentage target-player)))
        (is (= 184 (:y target-player)) "the new impulse does not move position twice")
        (is (= "10 %" (.-textContent (nth @(.-children (second rows)) 2))))))))

(deftest locked-clicks-and-early-clicks-do-not-replay-after-readiness
  (let [floor {:id :floor :type :solid :x 0 :y 200 :width 300 :height 8}
        a (mundo/make-player "#22d3ee" 100 184)
        b (mundo/make-player "#e11d48" 140 184)]
    (reset! cliente/world {:platforms [floor] :players {:player-1 a :player-2 b}})
    (cliente/init)
    (fire-frame! 0)
    (pointer-event! @canvas-target 0)
    (fire-frame! 25)
    (fire-frame! 50)
    (is (= 0 (get-in @cliente/world [:players :player-1 :melee-strike-id])))
    (is (false? (get-in @cliente/world [:players :player-1 :spawn-locked?])))
    (pointer-event! @canvas-target 0)
    (fire-frame! 75)
    (is (= 1 (get-in @cliente/world [:players :player-1 :melee-strike-id])))
    (is (= 10 (get-in @cliente/world [:players :player-2 :accumulated-percentage])))
    (pointer-event! @canvas-target 0)
    (fire-frame! 100)
    (doseq [timestamp (range 125 501 25)] (fire-frame! timestamp))
    (is (= 1 (get-in @cliente/world [:players :player-1 :melee-strike-id])))
    (is (false? (:attack? (controles/read-inputs))))))


(deftest inactive-bodies-stay-in-the-panel-with-independent-stocks
  (let [players-panel (panel-node)
        doc #js {:getElementById (fn [id] (when (= id "players") players-panel))
                 :createElement (fn [_] (panel-node))}
        states [[:active 3] [:active 2] [:respawning 1] [:eliminated 0]]
        players (into {} (map (fn [[id [state stocks]]]
                               [id (assoc (mundo/make-player "#22d3ee" 400 160)
                                          :stocks stocks :lifecycle state :accumulated-percentage 140
                                          :respawn-seconds-left (if (= state :respawning) 3 0))])
                             (map vector [:player-1 :player-2 :player-3 :player-4] states)))
        snapshot (assoc mundo/initial-world :players players)
        drawn (atom [])]
    (with-redefs [js/document doc
                  dibujo/draw-background (fn [& _])
                  dibujo/draw-platform (fn [& _])
                  dibujo/draw-player (fn [_ player] (swap! drawn conj player))]
      (draw-scene (label-canvas) snapshot)
      (render-panel snapshot)
      (is (= 2 (count @drawn)))
      (let [fields (mapv #(deref (.-children %)) @(.-children players-panel))]
        (is (= ["3 oportunidades" "2 oportunidades" "1 oportunidad" "0 oportunidades"]
               (mapv #(.-textContent (nth % 3)) fields)))
        (is (= ["Activo" "Activo" "Reapareciendo en 3 s" "Eliminado"]
               (mapv #(.-textContent (nth % 4)) fields)))
        (is (= ["140 %" "140 %" "140 %" "140 %"]
               (mapv #(.-textContent (nth % 2)) fields))))
      (render-panel (update snapshot :players dissoc :player-4))
      (is (= 3 (count @(.-children players-panel)))))
    (is (= players (:players snapshot)))))

(deftest respawn-panel-rounds-up-authoritative-time
  (doseq [[seconds expected] [[3 "Reapareciendo en 3 s"]
                              [2.01 "Reapareciendo en 3 s"]
                              [0.025 "Reapareciendo en 1 s"]
                              [0 "Reapareciendo en 0 s"]]]
    (is (= expected (panel/player-state-label {:lifecycle :respawning
                                               :respawn-seconds-left seconds})))))

(deftest protection-renders-a-neutral-ring-and-read-only-countdown-label
  (let [calls (atom [])
        context #js {:fillStyle "" :strokeStyle ""
                     :beginPath (fn []) :fill (fn [])
                     :arc (fn [& args] (swap! calls conj [:arc (vec args)]))}
        canvas #js {:getContext (fn [_] context)}
        player (assoc (mundo/grant-spawn-protection (mundo/make-player "#4ade80" 400 160))
                      :protection-seconds-left 0.025)]
    (set! (.-stroke context) (fn [] (swap! calls conj [:stroke (.-strokeStyle context)])))
    (dibujo/draw-player canvas player)
    (is (= [:stroke "#f2f2f2"] (last @calls)))
    (is (= 21 (nth (second (nth @calls 2)) 2)))
    (is (= "Activo · Protegido 1 s" (panel/player-state-label player)))
    (is (= 0.025 (:protection-seconds-left player)))
    (reset! calls [])
    (dibujo/draw-player canvas (assoc player :protection-seconds-left 0))
    (is (not-any? #(= :stroke (first %)) @calls))
    (is (= "Activo" (panel/player-state-label (assoc player :protection-seconds-left 0))))))

(defn- modified-key-event! [code modifier]
  (let [event (js/Event. "keydown" #js {:cancelable true})]
    (aset event "code" code)
    (aset event "repeat" false)
    (aset event modifier true)
    (.dispatchEvent @target event)
    event))

(deftest short-ability-taps-survive-until-a-tick-and-clear-after-consumption
  (cliente/init)
  (doseq [[code action] [["ShiftLeft" :dash?] ["KeyQ" :antiknockback?] ["KeyE" :recover?]
                         ["KeyR" :grenade?] ["KeyF" :nova?]]]
    (key-event! "keydown" code)
    (key-event! "keyup" code)
    (is (= (assoc mensajes/neutral-input action true) (controles/read-inputs))
        (str code " should stay requested after a short tap"))
    (is (= (assoc mensajes/neutral-input action true) (controles/consume-inputs!)))
    (is (= mensajes/neutral-input (controles/read-inputs)))))

(deftest ability-keys-ignore-autorepeat-and-held-keys
  (cliente/init)
  (key-event! "keydown" "KeyQ")
  (is (:antiknockback? (controles/consume-inputs!)))
  (key-event! "keydown" "KeyQ" true)
  (key-event! "keydown" "KeyQ")
  (is (false? (:antiknockback? (controles/consume-inputs!))))
  (key-event! "keyup" "KeyQ")
  (key-event! "keydown" "KeyQ")
  (is (:antiknockback? (controles/consume-inputs!))))

(deftest both-shift-keys-share-one-dash-lifetime
  (cliente/init)
  (key-event! "keydown" "ShiftLeft")
  (is (:dash? (controles/consume-inputs!)))
  (key-event! "keydown" "ShiftRight")
  (is (false? (:dash? (controles/consume-inputs!))) "a second Shift while one is held is not fresh")
  (key-event! "keyup" "ShiftLeft")
  (key-event! "keydown" "ShiftLeft")
  (is (false? (:dash? (controles/consume-inputs!))) "the other Shift stayed held")
  (key-event! "keyup" "ShiftLeft")
  (key-event! "keyup" "ShiftRight")
  (key-event! "keydown" "ShiftRight")
  (is (:dash? (controles/consume-inputs!)) "a press after releasing both Shift keys is fresh"))

(deftest browser-shortcuts-keep-their-default-and-request-nothing
  (cliente/init)
  (doseq [[code modifier] [["KeyR" "ctrlKey"] ["KeyF" "metaKey"] ["KeyQ" "metaKey"] ["KeyE" "altKey"]]]
    (let [event (modified-key-event! code modifier)]
      (is (false? (.-defaultPrevented event)) (str modifier "+" code " stays a browser shortcut"))
      (is (= mensajes/neutral-input (controles/read-inputs))))))

(deftest blur-and-restart-discard-pending-ability-requests
  (doseq [reset-input! [#(.dispatchEvent @target (js/Event. "blur"))
                       cliente/stop! cliente/init]]
    (cliente/init)
    (key-event! "keydown" "KeyR")
    (key-event! "keydown" "ShiftLeft")
    (reset-input!)
    (is (= mensajes/neutral-input (controles/read-inputs)))
    (cliente/init)
    (key-event! "keydown" "ShiftLeft")
    (is (:dash? (controles/read-inputs)) "a cleared held Shift accepts a fresh press after reset")))

(deftest local-sandbox-ticks-receive-ability-flags-once
  (let [seen (atom [])]
    (with-redefs [mundo/step (fn [world inputs _] (swap! seen conj inputs) world)]
      (cliente/init)
      (fire-frame! 0)
      (key-event! "keydown" "KeyF")
      (key-event! "keyup" "KeyF")
      (fire-frame! 100)
      (is (= [true false false false] (mapv #(get-in % [:player-1 :nova?]) @seen))))))

(deftest local-sandbox-shift-starts-a-dash
  (reset! cliente/world (assoc-in playable-world [:players :player-1 :y] 264))
  (cliente/init)
  (fire-frame! 0)
  (key-event! "keydown" "ShiftLeft")
  (fire-frame! 25)
  (let [player (get-in @cliente/world [:players :player-1])]
    (is (= mundo/dash-ticks (:dash-ticks-left player)))
    (is (= mundo/dash-cooldown (:dash-cooldown-left player)))))

(deftest dash-label-shows-active-cooldown-and-ready-states
  (let [player (mundo/make-player "#22d3ee" 0 0)]
    (is (= "Dash listo" (panel/dash-label player)))
    (is (= "Dash activo" (panel/dash-label (assoc player :dash-ticks-left 3))))
    (is (= "Dash en 3 s" (panel/dash-label (assoc player :dash-cooldown-left 2.4))))
    (is (= "Dash en 1 s" (panel/dash-label (assoc player :dash-cooldown-left 0.025))))))


(deftest antiknockback-label-shows-active-buffered-cooldown-and-ready-states
  (let [player (mundo/make-player "#22d3ee" 0 0)]
    (is (= "Q lista" (panel/antiknockback-label player)))
    (is (= "Q activa 5 s" (panel/antiknockback-label (assoc player :antiknockback-seconds-left 4.2))))
    (is (= "Q tras el Dash" (panel/antiknockback-label (assoc player :dash-ticks-left 3
                                                               :antiknockback-buffered? true))))
    (is (= "Q en 7 s" (panel/antiknockback-label (assoc player :antiknockback-cooldown-left 6.1))))))

(deftest antiknockback-ring-restores-the-canvas-line-style
  (let [dashes (atom [])
        arcs (atom 0)
        context #js {:strokeStyle "#000000" :lineWidth 1
                     :getLineDash (fn [] #js [])
                     :setLineDash (fn [pattern] (swap! dashes conj (vec pattern)))
                     :beginPath (fn []) :stroke (fn [])
                     :arc (fn [& _] (swap! arcs inc))}
        canvas #js {:getContext (fn [_] context)}
        player (assoc (mundo/make-player "#22d3ee" 100 100) :antiknockback-seconds-left 3)]
    (dibujo/draw-antiknockback-cue canvas (assoc player :antiknockback-seconds-left 0))
    (is (zero? @arcs) "no ring without an active Q")
    (dibujo/draw-antiknockback-cue canvas player)
    (is (= 1 @arcs))
    (is (= [[4 4] []] @dashes) "the dash pattern is restored after the ring")
    (is (= "#000000" (.-strokeStyle context)))
    (is (= 1 (.-lineWidth context)))))


(deftest recover-label-shows-buffered-cooldown-and-ready-states
  (let [player (mundo/make-player "#22d3ee" 0 0)]
    (is (= "E lista" (panel/recover-label player)))
    (is (= "E tras el Dash" (panel/recover-label (assoc player :dash-ticks-left 2
                                                         :recover-buffered? true))))
    (is (= "E en 12 s" (panel/recover-label (assoc player :recover-cooldown-left 11.3))))))

(deftest displayed-percentages-keep-at-most-one-decimal
  (is (= "56 %" (panel/format-percentage 56)))
  (is (= "56 %" (panel/format-percentage (* 80 0.7))))
  (is (= "7 %" (panel/format-percentage 7.000000000000001)))
  (is (= "17.5 %" (panel/format-percentage 17.5)))
  (is (= "9.8 %" (panel/format-percentage 9.8)))
  (is (= "0 %" (panel/format-percentage 0))))

(deftest grenade-label-shows-ready-and-cooldown-states
  (let [player (mundo/make-player "#22d3ee" 0 0)]
    (is (= "R lista" (panel/grenade-label player)))
    (is (= "R en 13 s" (panel/grenade-label (assoc player :grenade-cooldown-left 12.1))))
    (is (= "R en 1 s" (panel/grenade-label (assoc player :grenade-cooldown-left 0.025))))))

(deftest nova-charge-label-formats-one-decimal-without-trailing-zero
  (let [player (mundo/make-player "#22d3ee" 0 0)]
    (is (= "Nova 0/100" (panel/nova-charge-label player)))
    (is (= "Nova 5/100" (panel/nova-charge-label (assoc player :nova-charge 5.0))))
    (is (= "Nova 17.5/100" (panel/nova-charge-label (assoc player :nova-charge 17.5))))
    (is (= "Nova 100/100" (panel/nova-charge-label (assoc player :nova-charge 100))))))

(deftest draw-projectile-uses-neutral-tokens-and-restores-canvas-state
  (let [arcs (atom [])
        fills (atom [])
        strokes (atom [])
        context #js {:fillStyle "#123456" :strokeStyle "#654321" :lineWidth 4
                     :beginPath (fn [])
                     :arc (fn [x y radius _ _] (swap! arcs conj [x y radius]))}
        _ (aset context "fill" (fn [] (swap! fills conj (.-fillStyle context))))
        _ (aset context "stroke" (fn [] (swap! strokes conj [(.-strokeStyle context) (.-lineWidth context)])))
        canvas #js {:width 800 :height 480 :getContext (fn [_] context)}
        grenade {:id 1 :kind :grenade :owner-id :player-1
                 :x 422 :y 152 :vx 320 :vy -260 :radius 6 :lifetime-seconds-left 1.5}]
    (dibujo/draw-projectile canvas grenade)
    (is (= [[422 152 6]] @arcs))
    (is (= ["#f2f2f2"] @fills))
    (is (= [["#9c9c9c" 1.5]] @strokes))
    (is (= "#123456" (.-fillStyle context)))
    (is (= "#654321" (.-strokeStyle context)))
    (is (= 4 (.-lineWidth context)))
    (reset! arcs [])
    (with-redefs [dibujo/draw-background (fn [_] nil)
                  dibujo/draw-platform (fn [_ _] nil)
                  dibujo/draw-player (fn [_ _] nil)]
      (draw-scene canvas (assoc mundo/initial-world :players {} :projectiles [grenade])))
    (is (= [[422 152 6]] @arcs) "draw-world renders live projectiles")))

(deftest draw-nova-windup-cue-expands-monochrome-outline-and-restores-canvas
  (let [arcs (atom [])
        strokes (atom [])
        context #js {:strokeStyle "#123456" :lineWidth 4
                     :beginPath (fn [])
                     :arc (fn [x y radius _ _] (swap! arcs conj [x y radius]))}
        _ (aset context "stroke" (fn [] (swap! strokes conj [(.-strokeStyle context) (.-lineWidth context)])))
        canvas #js {:width 800 :height 480 :getContext (fn [_] context)}
        player (mundo/make-player "#22d3ee" 200 180)]
    (dibujo/draw-nova-windup-cue canvas player)
    (is (empty? @arcs) "idle players do not draw a windup outline")
    (dibujo/draw-nova-windup-cue canvas (assoc player :nova-windup-ticks-left 10))
    (dibujo/draw-nova-windup-cue canvas (assoc player :nova-windup-ticks-left 1))
    (let [[[x1 y1 r1] [x2 y2 r2]] @arcs]
      (is (= [200 180] [x1 y1]))
      (is (= [200 180] [x2 y2]))
      (is (< (:radius player) r1 r2))
      (is (= mundo/nova-blast-radius r2)))
    (is (= [["#f2f2f2" 2] ["#f2f2f2" 2]] @strokes))
    (is (= "#123456" (.-strokeStyle context)))
    (is (= 4 (.-lineWidth context)))
    (is (= "Activo · Cargando Nova"
           (panel/player-state-label (assoc player :nova-windup-ticks-left 5))))))

(deftest draw-ledge-cue-uses-neutral-tokens-and-restores-canvas
  (let [lines (atom [])
        strokes (atom [])
        context #js {:strokeStyle "#123456" :lineWidth 4
                     :beginPath (fn [])
                     :moveTo (fn [x y] (swap! lines conj [:move x y]))
                     :lineTo (fn [x y] (swap! lines conj [:line x y]))}
        _ (aset context "stroke" (fn [] (swap! strokes conj [(.-strokeStyle context) (.-lineWidth context)])))
        canvas #js {:width 800 :height 480 :getContext (fn [_] context)}
        platforms (:platforms mundo/initial-world)
        idle (mundo/make-player "#22d3ee" 154 296)
        hanging (assoc idle :ledge-side :left :ledge-hang-ticks-left 40 :ledge-grab-available? false)]
    (dibujo/draw-ledge-cue canvas platforms idle)
    (is (empty? @lines) "idle players do not draw a ledge cue")
    (dibujo/draw-ledge-cue canvas platforms hanging)
    (is (some #{[:line 170 280]} @lines) "cue connects to the :main left corner")
    (is (= [["#f2f2f2" 2]] @strokes))
    (is (= "#123456" (.-strokeStyle context)))
    (is (= 4 (.-lineWidth context)))
    (is (= "Colgado" (panel/player-state-label hanging)))
    (reset! lines [])
    (reset! strokes [])
    (let [climbing (assoc idle :ledge-side :left :ledge-hang-ticks-left 0
                          :ledge-climb-ticks-left 8 :ledge-grab-available? false)]
      (dibujo/draw-ledge-cue canvas platforms climbing)
      (is (some #{[:line 186 264]} @lines) "climbing cue points to the climb destination")
      (is (= [["#f2f2f2" 2]] @strokes))
      (is (= "#123456" (.-strokeStyle context)))
      (is (= 4 (.-lineWidth context)))
      (is (= "Escalando" (panel/player-state-label climbing))))))

(deftest combined-monochrome-cues-stay-neutral-restore-canvas-and-skip-inactive-players
  (let [events (atom [])
        dash-pattern (atom [])
        context #js {:fillStyle "#111111" :strokeStyle "#222222" :lineWidth 5
                     :font "italic 10px monospace" :textAlign "right" :textBaseline "top"
                     :getLineDash (fn [] (clj->js @dash-pattern))
                     :setLineDash (fn [p]
                                    (reset! dash-pattern (vec p))
                                    (swap! events conj [:dash (vec p)]))
                     :beginPath (fn [])
                     :moveTo (fn [& _])
                     :lineTo (fn [& _])
                     :arc (fn [& _])
                     :fillRect (fn [& _])
                     :strokeRect (fn [& _])}
        _ (aset context "fill" (fn [] (swap! events conj [:fill (.-fillStyle context)])))
        _ (aset context "stroke" (fn [] (swap! events conj [:stroke (.-strokeStyle context) (.-lineWidth context)])))
        _ (aset context "fillText" (fn [text & _] (swap! events conj [:text text (.-fillStyle context)])))
        canvas #js {:width 800 :height 480 :getContext (fn [_] context)}
        active-combined (assoc (mundo/make-player "#22d3ee" 154 296)
                               :dash-ticks-left 2
                               :nova-windup-ticks-left 5
                               :protection-seconds-left 1.5
                               :antiknockback-seconds-left 3
                               :ledge-side :left
                               :ledge-hang-ticks-left 20)
        inactive-combined (assoc active-combined
                                 :lifecycle :respawning
                                 :respawn-seconds-left 1.5)
        grenade {:id 1 :kind :grenade :owner-id :player-1
                 :x 154 :y 296 :vx 0 :vy 0 :radius 6 :lifetime-seconds-left 1.0}
        world (assoc mundo/initial-world
                     :platforms []
                     :players {:player-1 active-combined
                               :player-2 inactive-combined}
                     :projectiles [grenade])]
    (with-redefs [dibujo/draw-background (fn [_] nil)
                  dibujo/draw-platform (fn [_ _] nil)]
      (draw-scene canvas world))
    (is (= "#111111" (.-fillStyle context)))
    (is (= "#222222" (.-strokeStyle context)))
    (is (= 5 (.-lineWidth context)))
    (is (= "italic 10px monospace" (.-font context)))
    (is (= "right" (.-textAlign context)))
    (is (= "top" (.-textBaseline context)))
    (is (= [] @dash-pattern))
    (let [fills (filter #(= :fill (first %)) @events)
          strokes (filter #(= :stroke (first %)) @events)
          texts (filter #(= :text (first %)) @events)
          neutral? #{"#f2f2f2" "#b3b3b3" "#9c9c9c" "#484848"}]
      (is (= 1 (count (filter #(= "#22d3ee" (second %)) fills)))
          "only the single active player body uses hue")
      (is (every? #(neutral? (second %)) strokes)
          "all cue strokes use neutral monochrome tokens")
      (is (= ["Tú" "#f2f2f2"] (rest (first texts))))
      (is (= [:fill "#f2f2f2"] (last fills))
          "projectile renders after all players"))))
