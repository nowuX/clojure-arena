(ns clojure-arena.dibujo
  (:require [clojure-arena.imagenes :as imagenes]
            [clojure-arena.mundo :as mundo]
            [clojure-arena.bordes :as bordes]
            [clojure-arena.conexion :as conexion]))

(defn draw-background [canvas]
  (when-not (imagenes/draw-stage-background! canvas)
    (let [context (.getContext canvas "2d")]
      (set! (.-fillStyle context) "#101010")
      (.fillRect context 0 0 (.-width canvas) (.-height canvas)))))

(defn draw-platform [canvas {:keys [x y width height color type] :as platform}]
  (when-not (imagenes/draw-platform-sprite! canvas platform)
    (let [context (.getContext canvas "2d")]
      (if (= type :semisolid)
        (do
          (set! (.-strokeStyle context) color)
          (set! (.-lineWidth context) 2)
          (.strokeRect context x y width height))
        (do
          (set! (.-fillStyle context) color)
          (.fillRect context x y width height))))))

(defn draw-player [canvas {:keys [x y radius color facing] :as player}]
  (when-not (imagenes/draw-fighter-sprite! canvas player)
    (let [context (.getContext canvas "2d")
          previous-fill (.-fillStyle context)
          previous-stroke (.-strokeStyle context)
          previous-width (.-lineWidth context)]
      (try
        (set! (.-fillStyle context) color)
        (.beginPath context)
        (.arc context x y radius 0 (* 2 js/Math.PI))
        (.fill context)
        (set! (.-fillStyle context) "#f2f2f2")
        (.beginPath context)
        (.arc context (+ x (* radius (if (= facing :left) -0.5 0.5)))
              y 3 0 (* 2 js/Math.PI))
        (.fill context)
        (when (mundo/protected-player? player)
          (set! (.-strokeStyle context) "#f2f2f2")
          (set! (.-lineWidth context) 2)
          (.beginPath context)
          (.arc context x y (+ radius 5) 0 (* 2 js/Math.PI))
          (.stroke context))
        (finally
          (set! (.-fillStyle context) previous-fill)
          (set! (.-strokeStyle context) previous-stroke)
          (set! (.-lineWidth context) previous-width))))))

(defn draw-dash-cue
  "Draws neutral trailing streaks while dash immunity is active."
  [canvas {:keys [x y radius facing] :as player}]
  (when (mundo/dashing? player)
    (let [context (.getContext canvas "2d")
          previous-stroke (.-strokeStyle context)
          previous-width (.-lineWidth context)
          behind (if (= facing :left) 1 -1)
          start-x (+ x (* behind (+ radius 4)))
          end-x (+ x (* behind (+ radius 16)))]
      (try
        (set! (.-strokeStyle context) "#b3b3b3")
        (set! (.-lineWidth context) 2)
        (.beginPath context)
        (doseq [offset [-6 6]]
          (.moveTo context start-x (+ y offset))
          (.lineTo context end-x (+ y offset)))
        (.stroke context)
        (finally
          (set! (.-strokeStyle context) previous-stroke)
          (set! (.-lineWidth context) previous-width))))))

(defn draw-antiknockback-cue
  "Draws a neutral dashed ring while Q suppresses new impulses."
  [canvas {:keys [x y radius] :as player}]
  (when (mundo/antiknockback-active? player)
    (let [context (.getContext canvas "2d")
          previous-stroke (.-strokeStyle context)
          previous-width (.-lineWidth context)
          previous-dash (.getLineDash context)]
      (try
        (set! (.-strokeStyle context) "#f2f2f2")
        (set! (.-lineWidth context) 2)
        (.setLineDash context #js [4 4])
        (.beginPath context)
        (.arc context x y (+ radius 10) 0 (* 2 js/Math.PI))
        (.stroke context)
        (finally
          (set! (.-strokeStyle context) previous-stroke)
          (set! (.-lineWidth context) previous-width)
          (.setLineDash context previous-dash))))))

(defn- drawable-player? [match player-id player]
  (and (mundo/active-player? player)
       (or (nil? match)
           (and (contains? #{:running :finished} (:phase match))
                (contains? (:contenders match) player-id)
                (not (get-in match [:contenders player-id :forfeited?]))))))

(defn- draw-controlled-player-label [canvas {:keys [x y radius]}]
  (let [context (.getContext canvas "2d")
        previous-fill (.-fillStyle context)
        previous-font (.-font context)
        previous-align (.-textAlign context)
        previous-baseline (.-textBaseline context)]
    (try
      (set! (.-fillStyle context) "#f2f2f2")
      (set! (.-font context) "600 12px system-ui")
      (set! (.-textAlign context) "center")
      (set! (.-textBaseline context) "bottom")
      (.fillText context "Tú" x (- y radius 8))
      (finally
        (set! (.-fillStyle context) previous-fill)
        (set! (.-font context) previous-font)
        (set! (.-textAlign context) previous-align)
        (set! (.-textBaseline context) previous-baseline)))))

(defn draw-projectile
  "Draws grenade artwork when loaded or a neutral projectile circle without altering Canvas state."
  [canvas {:keys [x y radius] :as projectile}]
  (when-not (imagenes/draw-grenade-sprite! canvas projectile)
    (let [context (.getContext canvas "2d")
          previous-fill (.-fillStyle context)
          previous-stroke (.-strokeStyle context)
          previous-width (.-lineWidth context)]
      (try
        (set! (.-fillStyle context) "#f2f2f2")
        (set! (.-strokeStyle context) "#9c9c9c")
        (set! (.-lineWidth context) 1.5)
        (.beginPath context)
        (.arc context x y radius 0 (* 2 js/Math.PI))
        (.fill context)
        (.stroke context)
        (finally
          (set! (.-fillStyle context) previous-fill)
          (set! (.-strokeStyle context) previous-stroke)
          (set! (.-lineWidth context) previous-width))))))

(defn draw-nova-windup-cue
  "Draws an expanding neutral outline toward 125 px while Nova winds up."
  [canvas {:keys [x y radius nova-windup-ticks-left]}]
  (let [ticks-left (or nova-windup-ticks-left 0)]
    (when (pos? ticks-left)
      (let [context (.getContext canvas "2d")
            previous-stroke (.-strokeStyle context)
            previous-width (.-lineWidth context)
            progress (max 0 (min 1 (/ (- (inc mundo/nova-windup-ticks) ticks-left)
                                      mundo/nova-windup-ticks)))
            start-radius (or radius 16)
            outline-radius (+ start-radius (* (- mundo/nova-blast-radius start-radius) progress))]
        (try
          (set! (.-strokeStyle context) "#f2f2f2")
          (set! (.-lineWidth context) 2)
          (.beginPath context)
          (.arc context x y outline-radius 0 (* 2 js/Math.PI))
          (.stroke context)
          (finally
            (set! (.-strokeStyle context) previous-stroke)
            (set! (.-lineWidth context) previous-width)))))))

(defn draw-ledge-cue
  "Draws a neutral monochrome hang or climb indicator on the main-platform corner and body edge."
  [canvas platforms {:keys [x y radius ledge-side] :as player}]
  (when (bordes/on-ledge? player)
    (let [context (.getContext canvas "2d")
          previous-stroke (.-strokeStyle context)
          previous-width (.-lineWidth context)
          side-sign (if (= ledge-side :left) 1 -1)
          body-radius (or radius 16)
          edge-x (+ x (* side-sign body-radius))
          main (bordes/main-platform platforms)
          corner (bordes/corner-position main ledge-side)
          dest (when (bordes/climbing? player)
                 (bordes/climb-destination main ledge-side body-radius))]
      (try
        (set! (.-strokeStyle context) "#f2f2f2")
        (set! (.-lineWidth context) 2)
        (.beginPath context)
        (if corner
          (do
            (if dest
              (do
                (.moveTo context x y)
                (.lineTo context (:x dest) (:y dest)))
              (do
                (.moveTo context edge-x y)
                (.lineTo context (:x corner) (:y corner))))
            (.moveTo context (:x corner) (+ (:y corner) 8))
            (.lineTo context (:x corner) (:y corner))
            (.lineTo context (+ (:x corner) (* side-sign 8)) (:y corner)))
          (do
            (.moveTo context edge-x (- y 6))
            (.lineTo context edge-x (+ y 6))))
        (.stroke context)
        (finally
          (set! (.-strokeStyle context) previous-stroke)
          (set! (.-lineWidth context) previous-width))))))

(defn draw-world [canvas {:keys [platforms players projectiles match]}]
  (let [controlled-id (conexion/controlled-player-id)]
    (draw-background canvas)
    (doseq [platform platforms] (draw-platform canvas platform))
    (doseq [[player-id player] players
            :when (drawable-player? match player-id player)]
      (draw-dash-cue canvas player)
      (draw-nova-windup-cue canvas player)
      (draw-player canvas player)
      (draw-ledge-cue canvas platforms player)
      (draw-antiknockback-cue canvas player)
      (when (= player-id controlled-id)
        (draw-controlled-player-label canvas player)))
    (doseq [projectile projectiles]
      (draw-projectile canvas projectile))))
