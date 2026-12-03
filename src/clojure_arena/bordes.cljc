(ns clojure-arena.bordes)

(def hang-ticks 40)
(def climb-stage-ticks 4)
(def climb-total-ticks 8)
(def capture-reach 32)
(def main-platform-id :main)
(def ^:private time-epsilon 1e-12)

(defn hanging? [player]
  (and (map? player)
       (= :active (:lifecycle player :active))
       (some? (:ledge-side player))
       (pos? (:ledge-hang-ticks-left player 0))))

(defn climbing? [player]
  (and (map? player)
       (= :active (:lifecycle player :active))
       (some? (:ledge-side player))
       (pos? (:ledge-climb-ticks-left player 0))))

(defn on-ledge? [player]
  (or (hanging? player) (climbing? player)))

(defn clear-ledge-state [player]
  (assoc player :ledge-side nil :ledge-hang-ticks-left 0 :ledge-climb-ticks-left 0))

(defn reset-ledge-state [player]
  (assoc player :ledge-side nil :ledge-hang-ticks-left 0 :ledge-climb-ticks-left 0
         :ledge-grab-available? true))

(defn main-platform [platforms]
  (first (filter #(= main-platform-id (:id %)) platforms)))

(defn corner-position [platform side]
  (when platform
    (case side
      :left {:x (:x platform) :y (:y platform)}
      :right {:x (+ (:x platform) (:width platform)) :y (:y platform)}
      nil)))

(defn anchor-position [platform side radius]
  (when-let [{:keys [x y]} (corner-position platform side)]
    (case side
      :left {:x (- x radius) :y (+ y radius)}
      :right {:x (+ x radius) :y (+ y radius)}
      nil)))

(defn climb-destination [platform side radius]
  (when-let [{:keys [x y]} (corner-position platform side)]
    (case side
      :left {:x (+ x radius) :y (- y radius)}
      :right {:x (- x radius) :y (- y radius)}
      nil)))

(defn- segment-solid-overlap?
  [x-lo x-hi y-lo y-hi radius platform]
  (let [px0 (:x platform)
        px1 (+ px0 (:width platform))
        py0 (:y platform)
        py1 (+ py0 (:height platform))
        dx (cond (< x-hi px0) (- px0 x-hi)
                 (> x-lo px1) (- x-lo px1)
                 :else 0)
        dy (cond (< y-hi py0) (- py0 y-hi)
                 (> y-lo py1) (- y-lo py1)
                 :else 0)
        clearance (- radius 1e-6)]
    (< (+ (* dx dx) (* dy dy)) (* clearance clearance))))

(defn climb-path-clear?
  "True when both the vertical rise outside the side and the horizontal finish
  at supported-top height are free of :solid obstacles."
  [player platforms]
  (let [side (:ledge-side player)
        radius (:radius player 16)
        main (main-platform platforms)
        anchor (anchor-position main side radius)
        dest (climb-destination main side radius)]
    (boolean
      (and main anchor dest
           (let [solids (filter #(= :solid (:type %)) platforms)
                 ax (:x anchor)
                 ay (:y anchor)
                 dx (:x dest)
                 dy (:y dest)
                 x-lo (min ax dx)
                 x-hi (max ax dx)]
             (not-any? (fn [solid]
                         (or (segment-solid-overlap? ax ax dy ay radius solid)
                             (segment-solid-overlap? x-lo x-hi dy dy radius solid)))
                       solids))))))

(defn step-climb
  "Advances one tick of a two-stage ledge climb. Returns {:player :segment}."
  [player platforms]
  (let [side (:ledge-side player)
        radius (:radius player 16)
        main (main-platform platforms)
        anchor (anchor-position main side radius)
        dest (climb-destination main side radius)
        ticks-left (:ledge-climb-ticks-left player 0)
        next-ticks (max 0 (dec ticks-left))
        step-x (/ (- (:x dest) (:x anchor)) climb-stage-ticks)
        step-y (/ (- (:y dest) (:y anchor)) climb-stage-ticks)
        [next-x next-y] (if (>= next-ticks climb-stage-ticks)
                          [(:x player) (+ (:y player) step-y)]
                          [(+ (:x player) step-x) (:y dest)])
        updated (if (zero? next-ticks)
                  (assoc player
                         :x (:x dest) :y (:y dest)
                         :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0
                         :ledge-side nil :ledge-hang-ticks-left 0 :ledge-climb-ticks-left 0
                         :air-jumps-left 1 :ledge-grab-available? true :spawn-locked? false)
                  (assoc player
                         :x next-x :y next-y
                         :vx 0 :vy 0 :knockback-vx 0 :knockback-vy 0
                         :ledge-climb-ticks-left next-ticks))]
    {:player updated
     :segment {:t0 0 :t1 1 :x0 (:x player) :y0 (:y player)
               :x1 (:x updated) :y1 (:y updated) :radius radius}}))

(defn held-away? [side horizontal]
  (case side
    :left (neg? horizontal)
    :right (pos? horizontal)
    false))

(defn can-grab? [player]
  (and (map? player)
       (= :active (:lifecycle player :active))
       (not (:spawn-locked? player))
       (true? (:ledge-grab-available? player))
       (not (on-ledge? player))
       (not (neg? (:vy player 0)))
       (zero? (:dash-ticks-left player 0))
       (zero? (:nova-windup-ticks-left player 0))
       (nil? (:drop-through-platform-id player))))

(defn- intersect-intervals [intervals]
  (reduce (fn [[lo hi] [a b]]
            (let [next-lo (max lo a)
                  next-hi (min hi b)]
              (if (<= next-lo (+ next-hi time-epsilon))
                [next-lo next-hi]
                (reduced nil))))
          [0.0 1.0]
          intervals))

(defn- linear-leq-interval
  "Returns [u0 u1] on [0, 1] where a + b*u <= 0, or nil when empty."
  [a b]
  (cond
    (zero? b) (when (<= a time-epsilon) [0.0 1.0])
    (pos? b) [0.0 (/ (- a) b)]
    :else [(/ (- a) b) 1.0]))

(defn- linear-range-interval
  "Returns [u0 u1] on [0, 1] where lo <= v0 + dv*u <= hi, or nil when empty."
  [v0 dv lo hi]
  (when-let [i1 (linear-leq-interval (- lo v0) (- dv))]
    (when-let [i2 (linear-leq-interval (- v0 hi) dv)]
      (intersect-intervals [i1 i2]))))

(defn- circle-interval
  "Returns [u0 u1] on [0, 1] where (rx + dx*u)^2 + (ry + dy*u)^2 <= R^2."
  [rx ry dx dy radius]
  (let [a (+ (* dx dx) (* dy dy))
        b (* 2 (+ (* rx dx) (* ry dy)))
        c (- (+ (* rx rx) (* ry ry)) (* radius radius))]
    (if (<= a time-epsilon)
      (when (<= c time-epsilon) [0.0 1.0])
      (let [disc (- (* b b) (* 4 a c))]
        (when (>= disc (- time-epsilon))
          (let [root (#?(:clj Math/sqrt :cljs js/Math.sqrt) (max 0.0 disc))]
            [(/ (- (- b) root) (* 2 a))
             (/ (+ (- b) root) (* 2 a))]))))))

(defn- segment-corner-capture-u
  "Returns the earliest capture fraction of a nonascending segment, or nil."
  [{:keys [x0 y0 x1 y1 radius]} {:keys [x y]} side]
  (let [dx (- x1 x0)
        dy (- y1 y0)
        rx (- x0 x)
        ry (- y0 y)
        x-interval (case side
                     :left (linear-leq-interval (- x0 (- x radius)) dx)
                     :right (linear-leq-interval (- (+ x radius) x0) (- dx))
                     nil)
        y-interval (linear-range-interval y0 dy y (+ y capture-reach))
        c-interval (circle-interval rx ry dx dy capture-reach)]
    (when (and (>= y1 y0) x-interval y-interval c-interval)
      (when-let [[u0 _] (intersect-intervals [x-interval y-interval c-interval])]
        (max 0.0 (min 1.0 u0))))))

(defn- truncate-segments [segments seg-idx u anchor]
  (let [seg (nth segments seg-idx)
        {:keys [t0 t1 x0 y0 x1 y1 radius]} seg
        t (min 1.0 (max 0.0 (+ t0 (* (- t1 t0) u))))
        cx (+ x0 (* (- x1 x0) u))
        cy (+ y0 (* (- y1 y0) u))
        prefix (subvec segments 0 seg-idx)
        cut-seg (when (pos? (- t t0))
                  [{:t0 t0 :t1 t :x0 x0 :y0 y0 :x1 cx :y1 cy :radius radius}])
        tail-seg (when (< t 1.0)
                   [{:t0 t :t1 1.0 :x0 (:x anchor) :y0 (:y anchor)
                     :x1 (:x anchor) :y1 (:y anchor) :radius radius}])]
    (-> prefix
        (into cut-seg)
        (into tail-seg))))

(defn sweep-capture
  "Evaluates swept ledge capture along collision-resolved segments against
  :main's upper corners. Returns {:player ... :segments ... :captured? bool}."
  [player segments platforms horizontal]
  (let [main (main-platform platforms)
        segments (vec segments)]
    (if-not (and main (can-grab? player) (seq segments))
      {:player player :segments segments :captured? false}
      (let [candidates
            (for [[seg-idx seg] (map-indexed vector segments)
                  side [:left :right]
                  :when (not (held-away? side horizontal))
                  :let [corner (corner-position main side)
                        u (segment-corner-capture-u seg corner side)]
                  :when (some? u)
                  :let [t (+ (:t0 seg) (* (- (:t1 seg) (:t0 seg)) u))]]
              {:side side :seg-idx seg-idx :u u :t t})]
        (if-let [{:keys [side seg-idx u]} (first (sort-by (juxt :t #(if (= :left (:side %)) 0 1))
                                                          candidates))]
          (let [anchor (anchor-position main side (:radius player 16))
                captured (-> player
                             (assoc :x (:x anchor)
                                    :y (:y anchor)
                                    :vx 0
                                    :vy 0
                                    :knockback-vx 0
                                    :knockback-vy 0
                                    :ledge-side side
                                    :ledge-hang-ticks-left hang-ticks
                                    :ledge-grab-available? false))]
            {:player captured
             :segments (truncate-segments segments seg-idx u anchor)
             :captured? true})
          {:player player :segments segments :captured? false})))))
