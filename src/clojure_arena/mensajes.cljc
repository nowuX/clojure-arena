(ns clojure-arena.mensajes
  (:require [clojure-arena.esquema :as esquema]
            #?(:clj [clojure.edn :as edn]
               :cljs [cljs.tools.reader.edn :as edn])
            #?(:cljs [cljs.tools.reader.reader-types :as readers])))

(def error-codes #{:invalid-edn :invalid-message :unsupported-type :connection-timeout})
(def player-colors [:cyan :crimson :amber :green])
(def ability-action-keys [:dash? :antiknockback? :recover? :grenade? :nova?])
(def action-keys (into [:jump? :drop? :attack?] ability-action-keys))
(def input-keys (set (cons :horizontal action-keys)))
(def neutral-input (assoc (zipmap action-keys (repeat false)) :horizontal 0))

(defn player-input? [input]
  (and (map? input)
       (= input-keys (set (keys input)))
       (contains? #{-1 0 1} (:horizontal input))
       (every? boolean? (map input action-keys))))

(defn merge-pending-input
  "Keeps the latest direction and every one-shot action still waiting for a tick."
  [pending input]
  (into {:horizontal (:horizontal input)}
        (map (fn [action] [action (boolean (or (get pending action) (get input action)))]))
        action-keys))

(defn decode [text]
  (let [reader #?(:clj (java.io.PushbackReader. (java.io.StringReader. text))
                  :cljs (readers/string-push-back-reader text))
        eof #?(:clj (Object.) :cljs (js-obj))
        message (edn/read {:eof eof} reader)]
    (when (or (identical? eof message)
              (not (identical? eof (edn/read {:eof eof} reader))))
      (throw (ex-info "Expected one EDN value" {})))
    message))

(defn read-client-message [text]
  (if-not (string? text)
    {:reply {:type :error :code :invalid-message}}
    (try
      (let [message (decode text)]
        (cond
          (not (and (map? message) (keyword? (:type message))))
          {:reply {:type :error :code :invalid-message}}

          (= :input (:type message))
          (let [input (dissoc message :type)]
            (if (player-input? input)
              {:input input}
              {:reply {:type :error :code :invalid-message}}))

          (not= :ping (:type message))
          {:reply {:type :error :code :unsupported-type}}

          (not= {:type :ping} message)
          {:reply {:type :error :code :invalid-message}}

          :else {:reply {:type :pong}}))
      (catch #?(:clj Exception :cljs :default) _
        {:reply {:type :error :code :invalid-edn}}))))

(defn reply-to-message [text]
  (:reply (read-client-message text)))

(defn server-message? [message]
  (or (= {:type :ready} message)
      (= {:type :pong} message)
      (= {:type :room-full} message)
      (esquema/snapshot-message? message)
      (and (map? message)
           (= #{:type :player-id :color} (set (keys message)))
           (= :identity (:type message))
           (keyword? (:player-id message))
           (nil? (namespace (:player-id message)))
           (re-matches #"player-[1-9][0-9]*" (name (:player-id message)))
           (contains? (set player-colors) (:color message)))
      (and (map? message)
           (= #{:type :code} (set (keys message)))
           (= :error (:type message))
           (contains? error-codes (:code message)))))
