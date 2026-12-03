(ns clojure-arena.colisiones)

(def gravity 980)
(def contact-epsilon 1e-9)
(def max-contacts-per-tick 4)

(defn move-player [player dt]
  (-> player
      (update :x + (* (:vx player) dt))
      (update :y + (* (:vy player) dt))))

(defn supported-travel-time [{:keys [x vx]} platform dt]
  (cond
    (pos? vx) (min dt (/ (- (+ (:x platform) (:width platform)) x) vx))
    (neg? vx) (min dt (/ (- (:x platform) x) vx))
    :else dt))

(defn drop-through-platform? [player platform]
  (and (= :semisolid (:type platform))
       (= (:drop-through-platform-id player) (:id platform))))

(defn clear-drop-through [player platforms]
  (if-let [id (:drop-through-platform-id player)]
    (let [platform (first (filter #(= id (:id %)) platforms))]
      (if (or (not= :semisolid (:type platform))
              (< (+ (:y player) (:radius player))
                 (- (:y platform) contact-epsilon))
              (>= (- (:y player) (:radius player))
                  (+ (:y platform) (:height platform))))
        (assoc player :drop-through-platform-id nil)
        player))
    player))

(defn grounded? [{:keys [x y radius vy]} platform]
  (and (zero? vy)
       (<= (:x platform) x (+ (:x platform) (:width platform)))
       (<= (abs (- (+ y radius) (:y platform))) contact-epsilon)))

(defn supporting-platform [player platforms]
  (first (sort-by (comp str :id)
                  (filter #(and (#{:solid :semisolid} (:type %))
                                (not (drop-through-platform? player %))
                                (grounded? player %))
                          platforms))))

(defn sqrt [value]
  #?(:clj (Math/sqrt value)
     :cljs (js/Math.sqrt value)))

(defn overlap-contact [{:keys [x y radius]} platform]
  (let [left (:x platform)
        right (+ left (:width platform))
        top (:y platform)
        bottom (+ top (:height platform))
        nearest-x (max left (min x right))
        nearest-y (max top (min y bottom))
        dx (- x nearest-x)
        dy (- y nearest-y)
        distance (sqrt (+ (* dx dx) (* dy dy)))]
    (when (< distance (- radius contact-epsilon))
      (if (pos? distance)
        (let [nx (/ dx distance)
              ny (/ dy distance)]
          {:time 0 :x (+ nearest-x (* nx radius))
           :y (+ nearest-y (* ny radius)) :nx nx :ny ny})
        (let [face (apply min-key :depth
                          [{:depth (- x left) :x (- left radius) :y y :nx -1 :ny 0}
                           {:depth (- right x) :x (+ right radius) :y y :nx 1 :ny 0}
                           {:depth (- y top) :x x :y (- top radius) :nx 0 :ny -1}
                           {:depth (- bottom y) :x x :y (+ bottom radius) :nx 0 :ny 1}])]
          (assoc face :time 0))))))

(defn face-contact [player dx dy nx ny surface minimum maximum]
  (let [horizontal-face? (zero? nx)
        origin (if horizontal-face? (:y player) (:x player))
        travel (if horizontal-face? dy dx)]
    (when (< (+ (* dx nx) (* dy ny)) (- contact-epsilon))
      (let [time (/ (- surface origin) travel)]
        (when (<= 0 time 1)
          (let [x (+ (:x player) (* dx time))
                y (+ (:y player) (* dy time))
                along-face (if horizontal-face? x y)]
            (when (<= minimum along-face maximum)
              {:time time :x x :y y :nx nx :ny ny})))))))

(defn corner-contact [player dx dy corner-x corner-y quadrant-x quadrant-y]
  (let [rx (- (:x player) corner-x)
        ry (- (:y player) corner-y)
        radius (:radius player)
        a (+ (* dx dx) (* dy dy))
        b (* 2 (+ (* rx dx) (* ry dy)))
        c (- (+ (* rx rx) (* ry ry)) (* radius radius))
        discriminant (- (* b b) (* 4 a c))]
    (when (and (pos? a) (>= discriminant 0))
      (let [time (/ (- (- b) (sqrt discriminant)) (* 2 a))]
        (when (<= (- contact-epsilon) time 1)
          ;; An existing corner contact may round to a tiny negative time.
          (let [time (max 0 time)
                x (+ (:x player) (* dx time))
                y (+ (:y player) (* dy time))
                nx (/ (- x corner-x) radius)
                ny (/ (- y corner-y) radius)]
            (when (and (>= (* nx quadrant-x) 0)
                       (>= (* ny quadrant-y) 0)
                       (< (+ (* dx nx) (* dy ny)) (- contact-epsilon)))
              {:time time :x x :y y :nx nx :ny ny})))))))

(defn semisolid-corner-overlap [player platform]
  (when (and (< (:y player) (:y platform))
             (or (< (:x player) (:x platform))
                 (> (:x player) (+ (:x platform) (:width platform)))))
    (overlap-contact player platform)))

(defn semisolid-contact [player proposed platform]
  (let [left (:x platform)
        right (+ left (:width platform))
        top (:y platform)
        dx (- (:x proposed) (:x player))
        dy (- (:y proposed) (:y player))]
    (when (> dy contact-epsilon)
      (or (semisolid-corner-overlap player platform)
          (first
            (sort-by :time
                     (keep identity
                           [(face-contact player dx dy 0 -1
                                          (- top (:radius player)) left right)
                            (corner-contact player dx dy left top -1 -1)
                            (corner-contact player dx dy right top 1 -1)])))))))

(defn platform-contact [player proposed platform]
  (or (overlap-contact player platform)
      (let [left (:x platform)
            right (+ left (:width platform))
            top (:y platform)
            bottom (+ top (:height platform))
            radius (:radius player)
            dx (- (:x proposed) (:x player))
            dy (- (:y proposed) (:y player))]
        (first
          (sort-by :time
                   (keep identity
                         [(face-contact player dx dy 0 -1 (- top radius) left right)
                          (face-contact player dx dy 0 1 (+ bottom radius) left right)
                          (face-contact player dx dy -1 0 (- left radius) top bottom)
                          (face-contact player dx dy 1 0 (+ right radius) top bottom)
                          (corner-contact player dx dy left top -1 -1)
                          (corner-contact player dx dy right top 1 -1)
                          (corner-contact player dx dy left bottom -1 1)
                          (corner-contact player dx dy right bottom 1 1)]))))))

(defn resolve-contact [player {:keys [x y nx ny]}]
  (let [inward-speed (min 0 (+ (* (:vx player) nx) (* (:vy player) ny)))
        knockback-vx (:knockback-vx player 0)
        knockback-vy (:knockback-vy player 0)
        ;; Project both shares with the same normal to preserve their sum.
        knockback-normal (if (neg? inward-speed)
                           (+ (* knockback-vx nx) (* knockback-vy ny))
                           0)]
    (assoc player
           :x x :y y
           :vx (- (:vx player) (* inward-speed nx))
           :vy (- (:vy player) (* inward-speed ny))
           :knockback-vx (- knockback-vx (* knockback-normal nx))
           :knockback-vy (- knockback-vy (* knockback-normal ny)))))

(defn earliest-contact [player proposed platforms departing-ids]
  (first
    (sort-by (juxt :time #(str (get-in % [:platform :id])))
             (keep (fn [platform]
                     (when-let [contact
                                (case (:type platform)
                                  :solid
                                  (if (contains? departing-ids (:id platform))
                                    ;; Preserve corner correction at the end of an edge departure.
                                    (when-let [overlap (overlap-contact proposed platform)]
                                      (assoc overlap :time 1))
                                    (platform-contact player proposed platform))
                                  :semisolid
                                  (when-not (drop-through-platform? player platform)
                                    (if (contains? departing-ids (:id platform))
                                      (when-let [overlap (semisolid-corner-overlap proposed platform)]
                                        (assoc overlap :time 1))
                                      (semisolid-contact player proposed platform)))
                                  nil)]
                       (assoc contact :platform platform)))
                   platforms))))

(defn- blocks-dash? [contact dash-direction]
  (and (some? dash-direction)
       (= :solid (get-in contact [:platform :type]))
       (< (* (:nx contact) dash-direction) (- contact-epsilon))))

(defn stationary-segment [u0 u1 {:keys [x y radius]}]
  {:t0 u0 :t1 u1 :x0 x :y0 y :x1 x :y1 y :radius radius})

(defn collide-platforms-with-segments
  "Sweeps one tick of motion and returns {:player ... :segments [...]} where
  `:segments` records the collision-resolved piecewise path over normalized
  [0, 1] tick time. With a dash direction, a solid contact opposing it stops
  dash travel and consumes the rest of this tick's movement."
  ([player platforms dt]
   (collide-platforms-with-segments player platforms dt nil))
  ([player platforms dt dash-direction]
   (if-not (pos? dt)
     {:player player :segments [(stationary-segment 0 1 player)]}
     (loop [player player
            elapsed 0
            remaining-dt dt
            contacts-left max-contacts-per-tick
            departing-ids #{}
            segments []]
       (if (or (zero? contacts-left) (not (pos? remaining-dt)))
         {:player player
          :segments (cond-> segments
                      (or (pos? remaining-dt) (empty? segments))
                      (conj (stationary-segment (/ elapsed dt) 1 player)))}
         (let [support (supporting-platform player platforms)
               travel-dt (if support
                           (supported-travel-time player support remaining-dt)
                           remaining-dt)
               proposed (move-player player travel-dt)]
           (if-let [contact (earliest-contact player proposed platforms departing-ids)]
             (let [used-dt (* travel-dt (:time contact))
                   u0 (/ elapsed dt)
                   u1 (min 1 (/ (+ elapsed used-dt) dt))
                   resolved (resolve-contact player contact)
                   landed (if (grounded? resolved (:platform contact))
                            (assoc resolved :air-jumps-left 1 :spawn-locked? false
                                   :ledge-grab-available? true)
                            resolved)
                   segments (cond-> segments
                              (pos? used-dt)
                              (conj {:t0 u0 :t1 u1
                                     :x0 (:x player) :y0 (:y player)
                                     :x1 (:x resolved) :y1 (:y resolved)
                                     :radius (:radius player)}))]
               (if (blocks-dash? contact dash-direction)
                 {:player (assoc landed :dash-stopped? true)
                  :segments (cond-> segments
                              (or (< u1 1) (empty? segments))
                              (conj (stationary-segment u1 1 landed)))}
                 (recur landed
                        (+ elapsed used-dt)
                        (- remaining-dt used-dt)
                        (dec contacts-left)
                        #{}
                        segments)))
             (let [u0 (/ elapsed dt)
                   u1 (min 1 (/ (+ elapsed travel-dt) dt))
                   segments (cond-> segments
                              (pos? travel-dt)
                              (conj {:t0 u0 :t1 u1
                                     :x0 (:x player) :y0 (:y player)
                                     :x1 (:x proposed) :y1 (:y proposed)
                                     :radius (:radius player)}))]
               (if (< travel-dt remaining-dt)
                 (let [fall-dt (- remaining-dt travel-dt)
                       departing-ids (set (map :id
                                              (filter #(and (grounded? proposed %)
                                                            (zero? (supported-travel-time
                                                                     proposed % fall-dt)))
                                                      platforms)))]
                   (recur (assoc proposed :vy (* gravity fall-dt))
                          (+ elapsed travel-dt)
                          fall-dt
                          contacts-left
                          departing-ids
                          segments))
                 {:player proposed
                  :segments (cond-> segments
                              (empty? segments)
                              (conj (stationary-segment 0 1 proposed)))})))))))))

(defn collide-platforms
  "Sweeps one tick of motion. With a dash direction, a solid contact opposing it
  stops dash travel and consumes the rest of this tick's movement."
  ([player platforms dt]
   (collide-platforms player platforms dt nil))
  ([player platforms dt dash-direction]
   (:player (collide-platforms-with-segments player platforms dt dash-direction))))
