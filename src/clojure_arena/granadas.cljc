(ns clojure-arena.granadas)

(def grenade-cooldown 13)
(def grenade-radius 6)
(def grenade-spawn-offset-x 22)
(def grenade-spawn-offset-y -8)
(def grenade-speed-x 320)
(def grenade-speed-y -260)
(def grenade-gravity 600)
(def grenade-lifetime 1.5)
(def lifetime-epsilon 1e-9)

(def grenade-blast-radius 100)
(def grenade-hit-percentage 35)
(def grenade-base-impulse 300)
(def grenade-percentage-scale 4)
(def contact-epsilon 1e-9)

(defn- sqrt [value]
  #?(:clj (Math/sqrt value)
     :cljs (js/Math.sqrt value)))

(defn outside-bounds?
  "True only when the whole circle is strictly beyond a configured bound."
  [{:keys [x y radius]} bounds]
  (boolean
    (when-let [{:keys [left right top bottom]} bounds]
      (or (< (+ x radius) left)
          (> (- x radius) right)
          (< (+ y radius) top)
          (> (- y radius) bottom)))))

(defn owner-has-live-grenade? [projectiles owner-id]
  (boolean (some #(and (= :grenade (:kind %))
                       (= owner-id (:owner-id %)))
                 projectiles)))

(defn remove-for-owner [projectiles owner-id]
  (filterv #(not= owner-id (:owner-id %)) projectiles))

(defn make-grenade
  "Spawns a radius-6 grenade ahead of the caster without advancing it on its
  creation tick."
  [id owner-id {:keys [x y facing]}]
  (let [sign (if (= :left facing) -1 1)]
    {:id id
     :kind :grenade
     :owner-id owner-id
     :x (+ x (* sign grenade-spawn-offset-x))
     :y (+ y grenade-spawn-offset-y)
     :vx (* sign grenade-speed-x)
     :vy grenade-speed-y
     :radius grenade-radius
     :lifetime-seconds-left grenade-lifetime}))

(defn- remaining-lifetime [seconds dt]
  (let [remaining (- seconds dt)]
    (if (<= remaining lifetime-epsilon) 0 remaining)))

(defn advance-grenade
  "Applies projectile gravity and advances position and remaining lifetime."
  [grenade dt]
  (let [vy (+ (:vy grenade) (* grenade-gravity dt))
        x (+ (:x grenade) (* (:vx grenade) dt))
        y (+ (:y grenade) (* vy dt))
        lifetime (remaining-lifetime (:lifetime-seconds-left grenade) dt)]
    (assoc grenade :x x :y y :vy vy :lifetime-seconds-left lifetime)))

(defn- axis-exit-time [p0 dp min-pos max-pos]
  (let [low-t (cond
                (< p0 min-pos) 0
                (and (neg? dp) (< (+ p0 dp) min-pos)) (/ (- min-pos p0) dp)
                :else nil)
        high-t (cond
                 (> p0 max-pos) 0
                 (and (pos? dp) (> (+ p0 dp) max-pos)) (/ (- max-pos p0) dp)
                 :else nil)]
    (cond
      (and low-t high-t) (min low-t high-t)
      low-t low-t
      :else high-t)))

(defn bounds-exit-time
  "Earliest t in [0, 1] at which the whole circle exits `bounds`, or nil."
  [{:keys [x y radius]} dx dy bounds]
  (when-let [{:keys [left right top bottom]} bounds]
    (let [tx (axis-exit-time x dx (- left radius) (+ right radius))
          ty (axis-exit-time y dy (- top radius) (+ bottom radius))]
      (cond
        (and tx ty) (min tx ty)
        tx tx
        :else ty))))

(defn- overlap-rect? [{:keys [x y radius]} {:keys [width height] px :x py :y}]
  (let [nearest-x (max px (min x (+ px width)))
        nearest-y (max py (min y (+ py height)))
        dx (- x nearest-x)
        dy (- y nearest-y)]
    (< (sqrt (+ (* dx dx) (* dy dy))) (- radius contact-epsilon))))

(defn- face-contact-time [{:keys [x y]} dx dy nx ny surface minimum maximum]
  (let [horizontal-face? (zero? nx)
        origin (if horizontal-face? y x)
        travel (if horizontal-face? dy dx)]
    (when (< (+ (* dx nx) (* dy ny)) (- contact-epsilon))
      (let [time (/ (- surface origin) travel)]
        (when (<= 0 time 1)
          (let [along-face (if horizontal-face?
                             (+ x (* dx time))
                             (+ y (* dy time)))]
            (when (<= minimum along-face maximum)
              time)))))))

(defn- corner-contact-time [{:keys [x y radius]} dx dy corner-x corner-y quadrant-x quadrant-y]
  (let [rx (- x corner-x)
        ry (- y corner-y)
        a (+ (* dx dx) (* dy dy))
        b (* 2 (+ (* rx dx) (* ry dy)))
        c (- (+ (* rx rx) (* ry ry)) (* radius radius))
        discriminant (- (* b b) (* 4 a c))]
    (when (and (pos? a) (>= discriminant 0))
      (let [time (/ (- (- b) (sqrt discriminant)) (* 2 a))]
        (when (<= (- contact-epsilon) time 1)
          (let [time (max 0 time)
                cx (+ x (* dx time))
                cy (+ y (* dy time))
                nx (/ (- cx corner-x) radius)
                ny (/ (- cy corner-y) radius)]
            (when (and (>= (* nx quadrant-x) 0)
                       (>= (* ny quadrant-y) 0)
                       (< (+ (* dx nx) (* dy ny)) (- contact-epsilon)))
              time)))))))

(defn- solid-contact-time [grenade dx dy {:keys [width height] :as platform}]
  (if (overlap-rect? grenade platform)
    0
    (let [left (:x platform)
          right (+ left width)
          top (:y platform)
          bottom (+ top height)
          radius (:radius grenade)]
      (first
        (sort
          (keep identity
                [(face-contact-time grenade dx dy 0 -1 (- top radius) left right)
                 (face-contact-time grenade dx dy 0 1 (+ bottom radius) left right)
                 (face-contact-time grenade dx dy -1 0 (- left radius) top bottom)
                 (face-contact-time grenade dx dy 1 0 (+ right radius) top bottom)
                 (corner-contact-time grenade dx dy left top -1 -1)
                 (corner-contact-time grenade dx dy right top 1 -1)
                 (corner-contact-time grenade dx dy left bottom -1 1)
                 (corner-contact-time grenade dx dy right bottom 1 1)]))))))

(defn- semisolid-contact-time [grenade dx dy {:keys [width] :as platform}]
  (let [left (:x platform)
        right (+ left width)
        top (:y platform)]
    (when (> dy contact-epsilon)
      (if (and (< (:y grenade) top)
               (or (< (:x grenade) left) (> (:x grenade) right))
               (overlap-rect? grenade platform))
        0
        (first
          (sort
            (keep identity
                  [(face-contact-time grenade dx dy 0 -1 (- top (:radius grenade)) left right)
                   (corner-contact-time grenade dx dy left top -1 -1)
                   (corner-contact-time grenade dx dy right top 1 -1)])))))))

(defn- segment-contact-time
  [{:keys [x y radius]} dx dy {:keys [t0 t1 x0 y0 x1 y1] opp-r :radius}]
  (let [combined-r (+ radius opp-r)
        tol (* 2 combined-r contact-epsilon)
        du (- t1 t0)
        rx0 (- (+ x (* dx t0)) x0)
        ry0 (- (+ y (* dy t0)) y0)
        c (- (+ (* rx0 rx0) (* ry0 ry0)) (* combined-r combined-r))]
    (if (<= c tol)
      t0
      (when (pos? du)
        (let [vrx (- (* dx du) (- x1 x0))
              vry (- (* dy du) (- y1 y0))
              a (+ (* vrx vrx) (* vry vry))
              b (* 2 (+ (* rx0 vrx) (* ry0 vry)))
              disc (- (* b b) (* 4 a c))]
          (when (and (pos? a) (>= disc (* -4 a tol)))
            (let [s (/ (- (- b) (sqrt (max 0 disc))) (* 2 a))]
              (when (<= 0 s (+ 1 contact-epsilon))
                (+ t0 (* du (min 1 s)))))))))))

(defn opponent-contact-time
  "Earliest contact time t in [0, 1] between a grenade and a piecewise-moving
  opponent trajectory, or nil."
  [grenade dx dy segments]
  (first (sort (keep #(segment-contact-time grenade dx dy %) segments))))

(defn- earliest-detonation
  [grenade dx dy next-lifetime opponent-segments platforms dt]
  (let [platform-hits
        (keep (fn [platform]
                (when-let [t (case (:type platform)
                               :solid (solid-contact-time grenade dx dy platform)
                               :semisolid (semisolid-contact-time grenade dx dy platform)
                               nil)]
                  {:time t
                   :sort-key [0 (str (:id platform))]
                   :x (+ (:x grenade) (* dx t))
                   :y (+ (:y grenade) (* dy t))}))
              platforms)
        opponent-hits
        (keep (fn [[opponent-id segments]]
                (when (not= opponent-id (:owner-id grenade))
                  (when-let [t (opponent-contact-time grenade dx dy segments)]
                    {:time t
                     :sort-key [1 (str opponent-id)]
                     :x (+ (:x grenade) (* dx t))
                     :y (+ (:y grenade) (* dy t))})))
              opponent-segments)
        expiry-hit
        (when (and (pos? dt) (zero? next-lifetime))
          (let [t (min 1 (max 0 (/ (:lifetime-seconds-left grenade) dt)))]
            [{:time t
              :sort-key [2 ""]
              :x (+ (:x grenade) (* dx t))
              :y (+ (:y grenade) (* dy t))}]))]
    (first (sort-by (juxt :time :sort-key)
                    (concat platform-hits opponent-hits expiry-hit)))))

(defn sweep-projectiles
  "Sweeps pre-existing projectiles over [0, dt] against active owners,
  whole-circle blast-bounds exit, solid/descending-semisolid surfaces, active
  opponents' piecewise paths, and lifetime expiry."
  [projectiles active-owner-ids opponent-segments platforms bounds dt]
  (reduce
    (fn [{:keys [projectiles detonations] :as acc} projectile]
      (if-not (contains? active-owner-ids (:owner-id projectile))
        acc
        (let [vy' (+ (:vy projectile) (* grenade-gravity dt))
              dx (* (:vx projectile) dt)
              dy (* vy' dt)
              next-lifetime (remaining-lifetime (:lifetime-seconds-left projectile) dt)
              exit-t (bounds-exit-time projectile dx dy bounds)
              earliest (earliest-detonation projectile dx dy next-lifetime
                                            opponent-segments platforms dt)]
          (cond
            (and (some? exit-t)
                 (or (nil? earliest)
                     (<= exit-t (+ (:time earliest) contact-epsilon))))
            acc

            (some? earliest)
            {:projectiles projectiles
             :detonations (conj detonations
                                {:id (:id projectile)
                                 :owner-id (:owner-id projectile)
                                 :x (:x earliest)
                                 :y (:y earliest)})}

            :else
            {:projectiles (conj projectiles
                                (assoc projectile
                                       :x (+ (:x projectile) dx)
                                       :y (+ (:y projectile) dy)
                                       :vy vy'
                                       :lifetime-seconds-left next-lifetime))
             :detonations detonations}))))
    {:projectiles [] :detonations []}
    (sort-by :id projectiles)))

(defn step-projectiles
  "Advances pre-existing projectiles, removing any whose owner is no longer
  active, whose lifetime expired, or whose whole circle exited blast bounds."
  [projectiles active-owner-ids bounds dt]
  (:projectiles (sweep-projectiles projectiles active-owner-ids {} [] bounds dt)))
