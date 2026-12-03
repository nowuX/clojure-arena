(ns clojure-arena.musica
  "Phase-reactive orchestral soundtrack player for the browser client.")

(def track-urls
  {:menu    "/audio/01_clojure_arena_main_theme.mp3"
   :battle  "/audio/02_arena_battlefield_orchestra.mp3"
   :nova    "/audio/03_nova_final_destination.mp3"
   :victory "/audio/04_champion_victory_fanfare.mp3"})

(def track-labels
  {:menu    "Tema Principal (Orquesta)"
   :battle  "Arena Battlefield (Sinfónico)"
   :nova    "Nova Final Destination (Clímax)"
   :victory "Fanfarria de Victoria"})

(defonce ^:private state
  (atom {:enabled? false
         :track-mode :auto
         :active-track nil
         :volume 0.55
         :audio-el nil
         :bound-controls []}))

(defn clamp-volume
  "Clamps volume ratio into [0.0, 1.0]."
  [vol]
  (max 0.0 (min 1.0 (double (or vol 0.55)))))

(defn nova-climax?
  "Returns true when any contender can trigger Nova or the running match is in final 30 s."
  [world]
  (let [match (:match world)
        phase (:phase match)
        players (vals (:players world))]
    (boolean
      (or (some #(>= (:nova-charge % 0) 100) players)
          (some #(pos? (:nova-windup-ticks-left % 0)) players)
          (and (= :running phase)
               (<= (or (:time-seconds-left match) 999) 30))))))

(defn desired-track
  "Computes which soundtrack keyword corresponds to the current world state and mode."
  [world track-mode]
  (if (= track-mode :auto)
    (let [phase (get-in world [:match :phase])
          climax? (nova-climax? world)]
      (case phase
        (:waiting :countdown) :menu
        :finished :victory
        :running (if climax? :nova :battle)
        (if climax? :nova :battle)))
    (if (contains? track-urls track-mode)
      track-mode
      :menu)))

(defn status-text
  "Formats Spanish status text for the soundtrack HUD."
  [{:keys [enabled? active-track track-mode]}]
  (if enabled?
    (str "Sonando: " (get track-labels active-track "Orquesta lista"))
    (str "Orquesta lista ("
         (if (= track-mode :auto)
           "Auto según fase"
           (get track-labels track-mode "Tema Principal (Orquesta)"))
         ")")))

(defn- pause-audio! []
  (when-let [el (:audio-el @state)]
    (try
      (.pause el)
      (catch :default _ nil)))
  (swap! state assoc :active-track nil))

(defn sync-track!
  "Synchronizes HTML5 audio playback with the current world phase and climax cues."
  [world]
  (let [{:keys [enabled? track-mode active-track volume audio-el]} @state]
    (when (and enabled? (exists? js/Audio))
      (let [desired (desired-track world track-mode)]
        (when (not= desired active-track)
          (let [el (or audio-el
                       (let [audio (js/Audio.)]
                         (swap! state assoc :audio-el audio)
                         audio))]
            (try
              (set! (.-src el) (get track-urls desired))
              (set! (.-loop el) (not= desired :victory))
              (set! (.-volume el) volume)
              (when-let [promise (.play el)]
                (.catch promise (fn [_] nil)))
              (swap! state assoc :active-track desired)
              (catch :default _ nil))))))))

(defn update-ui!
  "Updates soundtrack button, status label, and selector when mounted in a browser DOM."
  []
  (when (exists? js/document)
    (let [{:keys [enabled?] :as current} @state]
      (when-let [btn (.getElementById js/document "music-toggle")]
        (set! (.-textContent btn) (if enabled? "Música: ON" "Música: OFF"))
        (.setAttribute btn "aria-pressed" (if enabled? "true" "false")))
      (when-let [lbl (.getElementById js/document "music-now-playing")]
        (set! (.-textContent lbl) (status-text current))))))

(defn toggle!
  "Toggles soundtrack playback on or off and syncs the selected track."
  [world]
  (let [next? (not (:enabled? @state))]
    (swap! state assoc :enabled? next?)
    (if next?
      (sync-track! world)
      (pause-audio!))
    (update-ui!)))

(defn set-track-mode!
  "Switches between :auto phase tracking and a manually selected track key."
  [mode-kw world]
  (swap! state assoc :track-mode mode-kw :active-track nil)
  (when (:enabled? @state)
    (sync-track! world))
  (update-ui!))

(defn set-volume!
  "Sets active and future playback volume in [0.0, 1.0]."
  [vol]
  (let [clamped (clamp-volume vol)]
    (swap! state assoc :volume clamped)
    (when-let [el (:audio-el @state)]
      (set! (.-volume el) clamped))))

(defn- unbind-controls! []
  (doseq [[el event-type listener] (:bound-controls @state)]
    (.removeEventListener el event-type listener))
  (swap! state assoc :bound-controls []))

(defn- bind-control! [id event-type handler]
  (when (exists? js/document)
    (when-let [el (.getElementById js/document id)]
      (.addEventListener el event-type handler)
      (swap! state update :bound-controls conj [el event-type handler]))))

(defn bind-controls!
  "Attaches browser UI handlers for toggle, track selection, and volume slider."
  [world-atom]
  (unbind-controls!)
  (bind-control! "music-toggle" "click" (fn [_] (toggle! @world-atom)))
  (bind-control! "music-select" "change"
                 (fn [e] (set-track-mode! (keyword (.-value (.-target e))) @world-atom)))
  (bind-control! "music-volume" "input"
                 (fn [e] (set-volume! (/ (js/Number (.-value (.-target e))) 100))))
  (update-ui!))

(defn stop!
  "Stops audio playback and detaches DOM control listeners on client teardown."
  []
  (unbind-controls!)
  (pause-audio!)
  (update-ui!))
