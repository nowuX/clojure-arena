(ns clojure-arena.music-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure-arena.music :as music]))

(defn- world-with
  [{:keys [phase time-left players]
    :or {phase :running time-left 120 players {}}}]
  {:match {:phase phase :time-seconds-left time-left}
   :players players})

(deftest desired-track-follows-match-phases-and-climax-cues
  (testing "auto mode selects tracks from phase, nova charge, and final 30 s"
    (is (= :menu (music/desired-track (world-with {:phase :waiting}) :auto)))
    (is (= :menu (music/desired-track (world-with {:phase :countdown}) :auto)))
    (is (= :battle (music/desired-track (world-with {:phase :running :time-left 90}) :auto)))
    (is (= :nova (music/desired-track (world-with {:phase :running :time-left 25}) :auto)))
    (is (= :nova (music/desired-track (world-with {:phase :running
                                                   :players {:p1 {:nova-charge 100}}})
                                      :auto)))
    (is (= :nova (music/desired-track (world-with {:phase :running
                                                   :players {:p1 {:nova-windup-ticks-left 5}}})
                                      :auto)))
    (is (= :victory (music/desired-track (world-with {:phase :finished :time-left 0}) :auto))))
  (testing "explicit track selection overrides phase routing safely"
    (is (= :battle (music/desired-track (world-with {:phase :waiting}) :battle)))
    (is (= :menu (music/desired-track (world-with {:phase :running}) :unknown)))))

(deftest clamp-volume-bounds-range-and-status-text-formats
  (is (= 0.0 (music/clamp-volume -0.4)))
  (is (= 0.55 (music/clamp-volume nil)))
  (is (= 1.0 (music/clamp-volume 1.8)))
  (is (= "Orquesta lista (Auto según fase)"
         (music/status-text {:enabled? false :track-mode :auto})))
  (is (= "Sonando: Arena Battlefield (Sinfónico)"
         (music/status-text {:enabled? true :active-track :battle :track-mode :auto}))))
