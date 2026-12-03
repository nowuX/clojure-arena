(ns clojure-arena.music-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure-arena.musica :as musica]))

(defn- world-with
  [{:keys [phase time-left players]
    :or {phase :running time-left 120 players {}}}]
  {:match {:phase phase :time-seconds-left time-left}
   :players players})

(deftest desired-track-follows-match-phases-and-climax-cues
  (testing "auto mode selects tracks from phase, nova charge, and final 30 s"
    (is (= :menu (musica/desired-track (world-with {:phase :waiting}) :auto)))
    (is (= :menu (musica/desired-track (world-with {:phase :countdown}) :auto)))
    (is (= :battle (musica/desired-track (world-with {:phase :running :time-left 90}) :auto)))
    (is (= :nova (musica/desired-track (world-with {:phase :running :time-left 25}) :auto)))
    (is (= :nova (musica/desired-track (world-with {:phase :running
                                                   :players {:p1 {:nova-charge 100}}})
                                      :auto)))
    (is (= :nova (musica/desired-track (world-with {:phase :running
                                                   :players {:p1 {:nova-windup-ticks-left 5}}})
                                      :auto)))
    (is (= :victory (musica/desired-track (world-with {:phase :finished :time-left 0}) :auto))))
  (testing "explicit track selection overrides phase routing safely"
    (is (= :battle (musica/desired-track (world-with {:phase :waiting}) :battle)))
    (is (= :menu (musica/desired-track (world-with {:phase :running}) :unknown)))))

(deftest clamp-volume-bounds-range-and-status-text-formats
  (is (= 0.0 (musica/clamp-volume -0.4)))
  (is (= 0.55 (musica/clamp-volume nil)))
  (is (= 1.0 (musica/clamp-volume 1.8)))
  (is (= "Orquesta lista (Auto según fase)"
         (musica/status-text {:enabled? false :track-mode :auto})))
  (is (= "Sonando: Arena Battlefield (Sinfónico)"
         (musica/status-text {:enabled? true :active-track :battle :track-mode :auto}))))
