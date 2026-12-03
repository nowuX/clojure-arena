(ns clojure-arena.cliente
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.panel :as panel]
            [clojure-arena.controles :as controles]
            [clojure-arena.musica :as musica]
            [clojure-arena.dibujo :as dibujo]
            [clojure-arena.conexion :as conexion]))

(def tick-ms 25)
(def max-frame-ms 100)
(defonce world (atom mundo/initial-world))
(defonce ^:private offline-world (atom mundo/initial-world))
(defonce frame-id (atom nil))
(defonce input-canvas (atom nil))
(defonce ^:private reset-frame-time? (atom false))

(add-watch conexion/connection-state ::clear-local-actions-on-admission
           (fn [_ _ old-state new-state]
             (when (and (not= (:admission old-state) (:admission new-state))
                        (or (= :accepted (:admission old-state))
                            (= :accepted (:admission new-state))))
               (reset! reset-frame-time? true))
             (when (conexion/connected?)
               (controles/clear-pending-actions!))
             (when (and (conexion/connected?)
                        (not= (:snapshot old-state) (:snapshot new-state))
                        (get-in new-state [:snapshot :world]))
               (reset! world (get-in new-state [:snapshot :world])))
             (when (and (= :accepted (:admission old-state))
                        (not= :accepted (:admission new-state)))
               (reset! world @offline-world))))

(defn advance-world! [elapsed-ms]
  (if (conexion/connected?)
    (do (controles/clear-pending-actions!) 0)
    (do
      (when (= :accepted (:admission @conexion/connection-state))
        (reset! world @offline-world))
      (loop [remaining-ms elapsed-ms]
        (if (>= remaining-ms tick-ms)
          (do
            (swap! offline-world mundo/step
                   {conexion/local-player-id (controles/consume-inputs!)} (/ tick-ms 1000))
            (reset! world @offline-world)
            (recur (- remaining-ms tick-ms)))
          remaining-ms)))))

(defn frame [canvas previous-time accumulated-ms timestamp]
  (let [reset-time? (compare-and-set! reset-frame-time? true false)
        elapsed-ms (if (and (not reset-time?) (some? previous-time))
                     (min max-frame-ms (max 0 (- timestamp previous-time)))
                     0)
        remainder (advance-world! (if reset-time? 0 (+ accumulated-ms elapsed-ms)))
        world-snapshot @world]
    (dibujo/draw-world canvas world-snapshot)
    (panel/render-match! world-snapshot)
    (musica/sync-track! world-snapshot)
    (reset! frame-id
            (js/requestAnimationFrame (partial frame canvas timestamp remainder)))))

(defn stop! []
  (conexion/stop!)
  (musica/stop!)
  (panel/clear-caches!)
  (reset! reset-frame-time? false)
  (when-let [canvas @input-canvas]
    (.removeEventListener canvas "pointerdown" controles/handle-pointer-down!))
  (reset! input-canvas nil)
  (.removeEventListener js/window "keydown" controles/handle-key-down!)
  (.removeEventListener js/window "keyup" controles/handle-key-up!)
  (.removeEventListener js/window "blur" controles/handle-blur!)
  (controles/handle-blur! nil)
  (when-some [id @frame-id]
    (js/cancelAnimationFrame id))
  (reset! frame-id nil))

(defn init []
  (stop!)
  (reset! offline-world @world)
  (.addEventListener js/window "keydown" controles/handle-key-down!)
  (.addEventListener js/window "keyup" controles/handle-key-up!)
  (.addEventListener js/window "blur" controles/handle-blur!)
  (set! (.-textContent (.getElementById js/document "status")) "Arena lista.")
  (let [canvas (.getElementById js/document "arena")
        world-snapshot @world]
    (.addEventListener canvas "pointerdown" controles/handle-pointer-down!)
    (reset! input-canvas canvas)
    (dibujo/draw-world canvas world-snapshot)
    (panel/render-match! world-snapshot)
    (musica/bind-controls! world)
    (reset! frame-id (js/requestAnimationFrame (partial frame canvas nil 0))))
  (when-let [location (.-location js/window)]
    (conexion/start! (.-href location))))
