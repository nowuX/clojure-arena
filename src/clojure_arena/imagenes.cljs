(ns clojure-arena.imagenes
  "Loads and draws optional pixel-art spritesheets, stage textures, and projectile artwork."
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.bordes :as bordes]))

(def color->fighter-key
  {"#22d3ee" :cyan
   "#e11d48" :crimson
   "#f59e0b" :amber
   "#4ade80" :green})

(def fighter-sprite-paths
  {:cyan    "/assets/sprites/fighter_cyan.png"
   :crimson "/assets/sprites/fighter_crimson.png"
   :amber   "/assets/sprites/fighter_amber.png"
   :green   "/assets/sprites/fighter_green.png"})

(def frame-width 64)
(def frame-height 64)

(defonce ^:private asset-cache (atom nil))

(defn- browser-images-supported? []
  (and (exists? js/window) (exists? js/Image)))

(defn- current-clock-ms []
  (if (and (exists? js/performance) (fn? (.-now js/performance)))
    (.now js/performance)
    (.now js/Date)))

(defn- load-image [src]
  (when (browser-images-supported?)
    (let [img (js/Image.)]
      (set! (.-src img) src)
      img)))

(defn ensure-assets!
  "Lazily starts loading stage, platform, grenade, and fighter sprite images in a browser."
  []
  (when (and (browser-images-supported?) (nil? @asset-cache))
    (reset! asset-cache
            {:stage-bg (load-image "/assets/stage-bg.png")
             :platform-main (load-image "/assets/platform-main.png")
             :platform-semi (load-image "/assets/platform-semi.png")
             :grenade (load-image "/assets/grenade.png")
             :fighters (into {}
                             (map (fn [[k path]] [k (load-image path)]))
                             fighter-sprite-paths)}))
  @asset-cache)

(defn image-ready?
  "Returns true when a browser Image element finished decoding non-empty pixels."
  [img]
  (boolean (and img
                (.-complete img)
                (pos? (or (.-naturalWidth img) 0)))))

(defn canvas-2d-full?
  "True only for full browser CanvasRenderingContext2D (false for minimal Node test doubles)."
  [ctx]
  (boolean (and ctx
                (fn? (.-drawImage ctx))
                (fn? (.-save ctx))
                (fn? (.-restore ctx)))))

(defn choose-fighter-frame
  "Selects the 0..9 spritesheet frame index matching current fighter kinematics."
  [{:keys [vx vy dash-ticks-left melee-cooldown-left] :as player} clock-ms]
  (cond
    (bordes/on-ledge? player) 9
    (pos? (or dash-ticks-left 0)) 8
    (> (or melee-cooldown-left 0) 0.08) 7
    (< (or vy 0) -25) 5
    (> (or vy 0) 25) 6
    (> (js/Math.abs (or vx 0)) 25) (+ 2 (mod (js/Math.floor (/ clock-ms 95)) 3))
    :else (mod (js/Math.floor (/ clock-ms 360)) 2)))

(defn draw-stage-background!
  "Draws the stage backdrop when loaded on a browser 2D canvas; returns true if drawn."
  [canvas]
  (when-let [loaded (ensure-assets!)]
    (let [bg (:stage-bg loaded)
          ctx (.getContext canvas "2d")]
      (when (and (image-ready? bg) (canvas-2d-full? ctx))
        (.save ctx)
        (.drawImage ctx bg 0 0 (.-width canvas) (.-height canvas))
        (.restore ctx)
        true))))

(defn draw-platform-sprite!
  "Draws textured stage/semisolid platform artwork when loaded; returns true if drawn."
  [canvas {:keys [x y width height type]}]
  (when-let [loaded (ensure-assets!)]
    (let [img (if (= :semisolid type) (:platform-semi loaded) (:platform-main loaded))
          ctx (.getContext canvas "2d")]
      (when (and (image-ready? img) (canvas-2d-full? ctx))
        (.save ctx)
        (set! (.-imageSmoothingEnabled ctx) false)
        (.drawImage ctx img x y width (+ height (if (= :semisolid type) 4 6)))
        (.restore ctx)
        true))))

(defn draw-fighter-sprite!
  "Draws an animated 64x64 fighter frame and protection cue when ready; returns true if drawn."
  [canvas {:keys [x y radius color facing] :as player}]
  (when-let [loaded (ensure-assets!)]
    (let [sheet (get-in loaded [:fighters (get color->fighter-key color)])
          ctx (.getContext canvas "2d")]
      (when (and (image-ready? sheet) (canvas-2d-full? ctx))
        (let [frame-idx (choose-fighter-frame player (current-clock-ms))
              sx (* frame-idx frame-width)]
          (.save ctx)
          (.translate ctx x (- y 10))
          (when (= :left facing)
            (.scale ctx -1 1))
          (set! (.-imageSmoothingEnabled ctx) false)
          (.drawImage ctx sheet sx 0 frame-width frame-height
                      (- (/ frame-width 2)) (- (/ frame-height 2))
                      frame-width frame-height)
          (.restore ctx)
          (when (mundo/protected-player? player)
            (.save ctx)
            (set! (.-strokeStyle ctx) "#f2f2f2")
            (set! (.-lineWidth ctx) 2)
            (.beginPath ctx)
            (.arc ctx x y (+ (or radius 16) 5) 0 (* 2 js/Math.PI))
            (.stroke ctx)
            (.restore ctx))
          true)))))

(defn draw-grenade-sprite!
  "Draws spinning grenade orb artwork when loaded; returns true if drawn."
  [canvas {:keys [x y]}]
  (when-let [loaded (ensure-assets!)]
    (let [img (:grenade loaded)
          ctx (.getContext canvas "2d")]
      (when (and (image-ready? img) (canvas-2d-full? ctx))
        (let [angle (* (current-clock-ms) 0.012)]
          (.save ctx)
          (.translate ctx x y)
          (.rotate ctx angle)
          (set! (.-imageSmoothingEnabled ctx) false)
          (.drawImage ctx img -12 -12 24 24)
          (.restore ctx)
          true)))))
