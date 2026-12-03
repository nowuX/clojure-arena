(ns clojure-arena.protocol-test
  (:require [clojure-arena.mensajes :as mensajes]
            #?(:clj [clojure.test :refer [deftest is testing]]
               :cljs [cljs.test :refer-macros [deftest is testing]])))

(defn- throws? [f]
  (try
    (f)
    false
    (catch #?(:clj Exception :cljs :default) _
      true)))

(deftest connection-timeout-contract-test
  (let [message {:type :error :code :connection-timeout}]
    (is (mensajes/server-message? message))
    (is (= message (mensajes/decode (pr-str message))))
    (doseq [invalid [(assoc message :player-id :player-1)
                     (dissoc message :type) (dissoc message :code)]]
      (is (not (mensajes/server-message? invalid))))
    (is (= {:reply {:type :error :code :unsupported-type}}
           (mensajes/read-client-message (pr-str message))))))

(deftest player-input-validation-test
  (testing "neutral input has the exact documented shape"
    (is (= {:horizontal 0 :jump? false :drop? false :attack? false
            :dash? false :antiknockback? false :recover? false :grenade? false :nova? false}
           mensajes/neutral-input)))
  (testing "horizontal input accepts only the three discrete directions"
    (doseq [horizontal [-1 0 1]]
      (is (mensajes/player-input? (assoc mensajes/neutral-input :horizontal horizontal))
          (str "expected valid horizontal value " horizontal)))
    (doseq [horizontal [nil -2 2 0.5 "1" :left]]
      (is (not (mensajes/player-input? (assoc mensajes/neutral-input :horizontal horizontal)))
          (str "expected invalid horizontal value " (pr-str horizontal)))))
  (testing "all action fields must be booleans and the key set must be exact"
    (doseq [key mensajes/action-keys
            value [false true]]
      (is (mensajes/player-input? (assoc mensajes/neutral-input key value))))
    (doseq [key mensajes/action-keys
            value [nil 0 1 "true" :true]]
      (is (not (mensajes/player-input? (assoc mensajes/neutral-input key value)))
          (str "expected invalid " key " value " (pr-str value))))
    (doseq [input [(dissoc mensajes/neutral-input :attack?)
                   (dissoc mensajes/neutral-input :dash?)
                   (dissoc mensajes/neutral-input :nova?)
                   {:horizontal 0 :jump? false :drop? false :attack? false}
                   (assoc mensajes/neutral-input :extra true)
                   (assoc mensajes/neutral-input :player-id :player-1)
                   (assoc mensajes/neutral-input :connection-token :forged)
                   (assoc mensajes/neutral-input :position [1 2])
                   (assoc mensajes/neutral-input :velocity [3 4])
                   [] nil]]
      (is (not (mensajes/player-input? input))
          (str "expected invalid input payload " (pr-str input))))))

(deftest decode-exactly-one-edn-value-test
  (testing "decode reads one EDN value and allows trailing whitespace"
    (is (= {:type :ping} (mensajes/decode "{:type :ping}  \n\t")))
    (is (= [1 :two nil] (mensajes/decode "[1 :two nil]")))
    (is (nil? (mensajes/decode "nil"))))
  (testing "empty, malformed, or multiple values are rejected"
    (doseq [text ["" "  \n" "{:type" "{} {}" "1 trailing"]]
      (is (throws? #(mensajes/decode text))
          (str "expected exactly one EDN value for " (pr-str text))))))

(deftest reply-to-message-test
  (testing "an exact ping returns pong"
    (is (= {:type :pong}
           (mensajes/reply-to-message "{:type :ping}"))))
  (testing "invalid EDN and invalid message shapes have distinct errors"
    (doseq [text ["{" "{:type :ping} {:type :ping}"]]
      (is (= {:type :error :code :invalid-edn}
             (mensajes/reply-to-message text))))
    (doseq [text [nil 42 :ping "[]" "{}" "{:type \"ping\"}"
                  "{:type :ping :nonce 1}"]]
      (is (= {:type :error :code :invalid-message}
             (mensajes/reply-to-message text))
          (str "expected invalid-message for " (pr-str text)))))
  (testing "well-formed but unsupported keyword types remain unsupported"
    (doseq [message [:join :tick :leave :unknown]]
      (is (= {:type :error :code :unsupported-type}
             (mensajes/reply-to-message (pr-str {:type message})))
          (str "expected unsupported-type for " message)))))

(deftest read-client-message-input-and-error-shapes-test
  (testing "an exact flat input frame returns its payload without a reply"
    (doseq [horizontal [-1 0 1]
            jump? [false true]
            drop? [false true]
            attack? [false true]]
      (let [payload (assoc mensajes/neutral-input :horizontal horizontal :jump? jump? :drop? drop? :attack? attack?)
            frame (pr-str (assoc payload :type :input))]
        (is (= {:input payload}
               (mensajes/read-client-message frame))
            (str "unexpected decoded input for " frame))
        (is (nil? (mensajes/reply-to-message frame))
            "the compatibility wrapper should not reply to valid input")))
    (is (= {:reply {:type :pong}}
           (mensajes/read-client-message "{:type :ping}")))
    (is (= {:type :pong}
           (mensajes/reply-to-message "{:type :ping}"))))
  (testing "invalid EDN and invalid message shapes retain distinct errors"
    (doseq [text ["{" "{:type :input :horizontal 0" "{} {}"]]
      (is (= {:reply {:type :error :code :invalid-edn}}
             (mensajes/read-client-message text))))
    (doseq [text [nil 42 :input "[]" "{}" "{:type \"input\"}"
                  "{:type :ping :nonce 1}"]]
      (is (= {:reply {:type :error :code :invalid-message}}
             (mensajes/read-client-message text))
          (str "expected invalid-message for " (pr-str text)))
      (is (= {:type :error :code :invalid-message}
             (mensajes/reply-to-message text)))))
  (testing "malformed or forged input payloads are rejected"
    (let [valid (assoc mensajes/neutral-input :type :input :horizontal 1 :jump? true)
          forged [(assoc valid :player-id :player-99)
                  (assoc valid :connection-token :forged)
                  (assoc valid :position [999 999])
                  (assoc valid :velocity [50 50])
                  (assoc valid :extra true)
                  (assoc valid :horizontal 2)
                  (assoc valid :jump? 1)
                  (dissoc valid :attack?)]]
      (doseq [message forged]
        (let [frame (pr-str message)]
          (is (= {:reply {:type :error :code :invalid-message}}
                 (mensajes/read-client-message frame))
              (str "expected forged or malformed input to be rejected: " frame))
          (is (= {:type :error :code :invalid-message}
                 (mensajes/reply-to-message frame)))))))
  (testing "unsupported keyword message types preserve their error code"
    (doseq [message [:join :tick :leave :unknown]]
      (let [frame (pr-str {:type message})]
        (is (= {:reply {:type :error :code :unsupported-type}}
               (mensajes/read-client-message frame)))
        (is (= {:type :error :code :unsupported-type}
               (mensajes/reply-to-message frame)))))))

(deftest server-message-validation-and-roundtrip-test
  (testing "server messages accept only the documented exact maps"
    (is (= [:cyan :crimson :amber :green] mensajes/player-colors))
    (doseq [message [{:type :ready}
                     {:type :pong}
                     {:type :identity :player-id :player-1 :color :cyan}
                     {:type :identity :player-id :player-24 :color :green}
                     {:type :room-full}
                     {:type :error :code :invalid-edn}
                     {:type :error :code :invalid-message}
                     {:type :error :code :unsupported-type}]]
      (is (mensajes/server-message? message)
          (str "expected valid server message: " (pr-str message))))
    (doseq [message [{:type :ready :extra true}
                     {:type :pong :extra true}
                     {:type :identity :player-id :player-1 :color :cyan
                      :extra true}
                     {:type :identity :player-id "player-1" :color :cyan}
                     {:type :identity :player-id :other :color :cyan}
                     {:type :identity :player-id :player-0 :color :cyan}
                     {:type :identity :player-id :arena/player-1 :color :cyan}
                     {:type :identity :player-id :player-1 :color :unknown}
                     {:type :identity :player-id :player-1}
                     {:type :identity :player-id :player-1 :color :cyan
                      :code :invalid-message}
                     {:type :room-full :extra true}
                     {:type :room-full :player-id :player-5}
                     {:type :error :code :unknown}
                     {:type :error :code :invalid-edn :extra true}
                     {:type :error}
                     "{:type :pong}"]]
      (is (not (mensajes/server-message? message))
          (str "expected invalid server message: " (pr-str message)))))
  (testing "replies survive EDN wire encoding and decode as valid server messages"
    (doseq [[text expected] [["{:type :ping}" {:type :pong}]
                             ["{" {:type :error :code :invalid-edn}]
                             ["[]" {:type :error :code :invalid-message}]
                             ["{:type :join}" {:type :error
                                               :code :unsupported-type}]]]
      (let [reply (mensajes/reply-to-message text)
            decoded (mensajes/decode (pr-str reply))]
        (is (= expected reply))
        (is (= reply decoded))
        (is (mensajes/server-message? decoded)))))
  (testing "admission messages survive EDN wire encoding and decode exactly"
    (doseq [message [{:type :identity :player-id :player-1 :color :cyan}
                     {:type :identity :player-id :player-4 :color :green}
                     {:type :room-full}]]
      (let [decoded (mensajes/decode (pr-str message))]
        (is (= message decoded))
        (is (mensajes/server-message? decoded))))))

(deftest ability-intentions-coalesce-like-other-one-shot-actions-test
  (testing "pending ability flags survive later frames until a tick consumes them"
    (let [dash (assoc mensajes/neutral-input :horizontal 1 :dash? true)
          grenade (assoc mensajes/neutral-input :horizontal -1 :grenade? true)]
      (is (= (assoc mensajes/neutral-input :horizontal -1 :dash? true :grenade? true)
             (-> mensajes/neutral-input
                 (mensajes/merge-pending-input dash)
                 (mensajes/merge-pending-input grenade))))
      (is (= (assoc mensajes/neutral-input :dash? true :grenade? true)
             (-> mensajes/neutral-input
                 (mensajes/merge-pending-input dash)
                 (mensajes/merge-pending-input grenade)
                 (mensajes/merge-pending-input mensajes/neutral-input)))
          "a neutral release clears direction but keeps captured intentions")
      (is (mensajes/player-input?
           (mensajes/merge-pending-input mensajes/neutral-input dash))
          "merging preserves the exact input shape")))
  (testing "the wire contract requires every ability flag and nothing more"
    (doseq [action mensajes/ability-action-keys]
      (let [payload (assoc mensajes/neutral-input action true)]
        (is (= {:input payload}
               (mensajes/read-client-message (pr-str (assoc payload :type :input)))))))
    (doseq [frame ["{:type :input :horizontal 0 :jump? false :drop? false :attack? false}"
                   (pr-str (assoc (dissoc mensajes/neutral-input :recover?) :type :input))
                   (pr-str (assoc mensajes/neutral-input :type :input :dash? 1))
                   (pr-str (assoc mensajes/neutral-input :type :input :dash-speed 400))
                   (pr-str (assoc mensajes/neutral-input :type :input :nova-charge 100))]]
      (is (= {:reply {:type :error :code :invalid-message}}
             (mensajes/read-client-message frame))
          (str "expected invalid-message for " frame)))))
