(ns clojure-arena.panel
  (:require [clojure-arena.mundo :as mundo]
            [clojure-arena.bordes :as bordes]
            [clojure-arena.conexion :as conexion]))

(defonce ^:private player-panel-cache (atom nil))
(defonce ^:private result-panel-cache (atom nil))

(defn clear-caches! []
  (reset! player-panel-cache nil)
  (reset! result-panel-cache nil))

(defn player-state-label [player]
  (case (:lifecycle player :active)
    :active (str (cond
                   (bordes/climbing? player) "Escalando"
                   (bordes/hanging? player) "Colgado"
                   :else "Activo")
                 (when (pos? (:nova-windup-ticks-left player 0))
                   " · Cargando Nova")
                 (when (mundo/protected-player? player)
                   (str " · Protegido "
                        (js/Math.ceil (:protection-seconds-left player)) " s")))
    :respawning (str "Reapareciendo en " (js/Math.ceil (:respawn-seconds-left player 0)) " s")
    :eliminated "Eliminado"
    :waiting "Esperando próxima partida"
    "Sin estado"))

(defn dash-label [player]
  (cond
    (mundo/dashing? player) "Dash activo"
    (pos? (:dash-cooldown-left player 0))
    (str "Dash en " (js/Math.ceil (:dash-cooldown-left player)) " s")
    :else "Dash listo"))

(defn antiknockback-label [player]
  (cond
    (mundo/antiknockback-active? player)
    (str "Q activa " (js/Math.ceil (:antiknockback-seconds-left player)) " s")
    (:antiknockback-buffered? player) "Q tras el Dash"
    (pos? (:antiknockback-cooldown-left player 0))
    (str "Q en " (js/Math.ceil (:antiknockback-cooldown-left player)) " s")
    :else "Q lista"))

(defn recover-label [player]
  (cond
    (:recover-buffered? player) "E tras el Dash"
    (pos? (:recover-cooldown-left player 0))
    (str "E en " (js/Math.ceil (:recover-cooldown-left player)) " s")
    :else "E lista"))

(defn grenade-label [player]
  (if (pos? (:grenade-cooldown-left player 0))
    (str "R en " (js/Math.ceil (:grenade-cooldown-left player)) " s")
    "R lista"))

(defn attribution-label
  "Compact Spanish eliminations and self-falls label for a contender record."
  [{:keys [eliminations self-falls]}]
  (str "Eliminaciones: " (or eliminations 0)
       " · Autocaídas: " (or self-falls 0)))

(defn- row-attribution-label [player-id match]
  (if-let [contender (get-in match [:contenders player-id])]
    (attribution-label contender)
    ""))

(defn- format-number-1dp [value]
  (let [tenths (js/Math.round (* (or value 0) 10))]
    (if (zero? (mod tenths 10))
      (str (quot tenths 10))
      (.toFixed (/ tenths 10) 1))))

(defn nova-charge-label [player]
  (str "Nova " (format-number-1dp (max 0 (min 100 (or (:nova-charge player) 0)))) "/100"))

(defn format-percentage
  "Shows at most one decimal and drops a trailing .0; the stored value keeps full precision."
  [percentage]
  (str (format-number-1dp percentage) " %"))

(defn- panel-state-label [player-id player match]
  (case (:phase match)
    :waiting "Esperando jugadores"
    :countdown "Esperando inicio"
    (:running :finished) (if (contains? (:contenders match) player-id)
                           (player-state-label player)
                           "Observador · próxima partida")
    (player-state-label player)))

(defn- set-text! [element text]
  (when-not (= text (.-textContent element))
    (set! (.-textContent element) text)))

(defn- create-player-row! [player-id]
  (let [row (.createElement js/document "li")
        swatch (.createElement js/document "span")
        label (.createElement js/document "span")
        percentage (.createElement js/document "span")
        stocks (.createElement js/document "span")
        state (.createElement js/document "span")
        dash (.createElement js/document "span")
        antiknockback (.createElement js/document "span")
        recover (.createElement js/document "span")
        grenade (.createElement js/document "span")
        attribution (.createElement js/document "span")
        nova (.createElement js/document "span")
        nova-bar (.createElement js/document "span")
        nova-fill (.createElement js/document "span")]
    (set! (.-className row) "player-row")
    (set! (.-className swatch) "player-swatch")
    (.setAttribute swatch "aria-hidden" "true")
    (set! (.-className nova-bar) "nova-bar")
    (.setAttribute nova-bar "role" "progressbar")
    (.setAttribute nova-bar "aria-valuemin" "0")
    (.setAttribute nova-bar "aria-valuemax" "100")
    (.setAttribute nova-bar "aria-label" "Carga de Nova")
    (set! (.-className nova-fill) "nova-bar-fill")
    (.appendChild nova-bar nova-fill)
    (set-text! label (name player-id))
    (doseq [element [swatch label percentage stocks state dash antiknockback recover grenade attribution nova nova-bar]]
      (.appendChild row element))
    {:row row :swatch swatch :label label :percentage percentage
     :stocks stocks :state state :dash dash :antiknockback antiknockback :recover recover
     :grenade grenade :attribution attribution :nova nova :nova-bar nova-bar :nova-fill nova-fill}))

(defn- update-player-row! [entry player-id player match controlled-id]
  (let [{:keys [row swatch percentage stocks state dash antiknockback recover grenade
                attribution nova nova-bar nova-fill]} entry
        color (:color player)
        controlled? (= player-id controlled-id)
        row-class (str "player-row" (when controlled? " player-row-local"))
        current (if controlled? "true" "false")
        charge (max 0 (min 100 (or (:nova-charge player) 0)))
        charge-text (format-number-1dp charge)
        bar-width (str charge-text "%")]
    (when-not (= row-class (.-className row))
      (set! (.-className row) row-class))
    (when-not (= current (.getAttribute row "aria-current"))
      (.setAttribute row "aria-current" current))
    ;; Native CSS reads normalize colors; retain the original assigned value.
    (when-not (= color (:color entry))
      (set! (.-backgroundColor (.-style swatch)) color))
    (set-text! percentage (format-percentage (:accumulated-percentage player 0)))
    (set-text! stocks (str (:stocks player)
                          (if (= 1 (:stocks player)) " oportunidad" " oportunidades")))
    (set-text! state (panel-state-label player-id player match))
    (set-text! dash (dash-label player))
    (set-text! antiknockback (antiknockback-label player))
    (set-text! recover (recover-label player))
    (set-text! grenade (grenade-label player))
    (set-text! attribution (row-attribution-label player-id match))
    (set-text! nova (str "Nova " charge-text "/100"))
    (when-not (= charge-text (.getAttribute nova-bar "aria-valuenow"))
      (.setAttribute nova-bar "aria-valuenow" charge-text))
    (when-not (= bar-width (:nova-width entry))
      (set! (.-width (.-style nova-fill)) bar-width))
    (assoc entry :color color :nova-width bar-width)))

(defn render-players! [{:keys [players match]}]
  (when-let [panel (.getElementById js/document "players")]
    (let [cached @player-panel-cache
          previous (when (identical? panel (:container cached)) cached)
          controlled-id (conexion/controlled-player-id)
          ordered (sort-by (comp str key) players)
          order (mapv key ordered)
          rows (into {}
                     (map (fn [[player-id player]]
                            [player-id (update-player-row!
                                        (or (get-in previous [:rows player-id])
                                            (create-player-row! player-id))
                                        player-id player match controlled-id)]))
                     ordered)]
      (when-not (= order (:order previous))
        (.replaceChildren panel)
        (doseq [player-id order]
          (.appendChild panel (:row (get rows player-id)))))
      (reset! player-panel-cache {:container panel :order order :rows rows})))
  nil)

(defn format-clock [seconds]
  (let [seconds (max 0 (js/Math.ceil (or seconds 0)))
        minutes (js/Math.floor (/ seconds 60))
        remaining (mod seconds 60)]
    (str (.padStart (str minutes) 2 "0") ":" (.padStart (str remaining) 2 "0"))))

(defn match-status-text [match]
  (case (:phase match)
    :waiting "Esperando jugadores (mínimo 2)."
    :countdown (str "La partida comienza en " (js/Math.ceil (:countdown-seconds-left match)) " s")
    :running (str "Partida " (:id match) " en curso · " (format-clock (:time-seconds-left match)))
    :finished (str "Partida finalizada · " (format-clock (:time-seconds-left match))
                   " · Reinicio en " (js/Math.ceil (:intermission-seconds-left match)) " s")
    "Práctica local"))

(defn- result-reason-label [reason]
  (case reason
    :last-contender "Último contendiente"
    :no-contenders "Sin contendientes"
    :time-limit "Límite de tiempo"
    "Partida finalizada"))

(defn- render-match-result! [result]
  (let [summary (.getElementById js/document "match-result")
        container (.getElementById js/document "match-standings")
        cached @result-panel-cache]
    (when summary
      (set-text! summary
                 (if result
                   (str (if-let [winner-id (:winner-id result)]
                          (str "Ganador: " (name winner-id)) "Empate")
                        " · " (result-reason-label (:reason result))) "")))
    (when (and container
               (or (not (identical? container (:container cached)))
                   (not= result (:result cached))))
      (.replaceChildren container)
      (doseq [{:keys [player-id color stocks accumulated-percentage
                      eliminations self-falls forfeited?]} (:standings result)]
        (let [row (.createElement js/document "li")
              swatch (.createElement js/document "span")]
          (set! (.-className row) "player-row")
          (set! (.-className swatch) "player-swatch")
          (set! (.-backgroundColor (.-style swatch)) color)
          (.setAttribute swatch "aria-hidden" "true")
          (.appendChild row swatch)
          (doseq [text [(name player-id) (str stocks " oportunidades")
                       (format-percentage accumulated-percentage)
                       (attribution-label {:eliminations eliminations
                                           :self-falls self-falls})
                       (if forfeited? "Abandonó" "Contendiente")]]
            (let [label (.createElement js/document "span")]
              (set-text! label text)
              (.appendChild row label)))
          (.appendChild container row))))
    (reset! result-panel-cache {:container container :result result})))

(defn render-match! [world]
  (when-let [status (.getElementById js/document "match-status")]
    (set-text! status (match-status-text (:match world))))
  (render-match-result! (get-in world [:match :result]))
  (render-players! world))
