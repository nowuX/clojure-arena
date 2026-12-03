(ns clojure-arena.assets-test
  (:require [cljs.test :refer [deftest is testing]]
            [clojure-arena.assets :as assets]))

(deftest choose-fighter-frame-maps-kinematics-and-state-priority
  (testing "ledge, dash, attack, vertical velocity, running cycle, and idle frames"
    (is (= 9 (assets/choose-fighter-frame {:ledge-side :left :ledge-hang-ticks-left 10} 0)))
    (is (= 8 (assets/choose-fighter-frame {:dash-ticks-left 2 :vx 150} 0)))
    (is (= 7 (assets/choose-fighter-frame {:melee-cooldown-left 0.22 :vx 0 :vy 0} 0)))
    (is (= 5 (assets/choose-fighter-frame {:vx 0 :vy -80} 0)))
    (is (= 6 (assets/choose-fighter-frame {:vx 0 :vy 80} 0)))
    (is (contains? #{2 3 4} (assets/choose-fighter-frame {:vx 120 :vy 0} 190)))
    (is (contains? #{0 1} (assets/choose-fighter-frame {:vx 0 :vy 0} 360)))))

(deftest asset-predicates-guard-node-doubles-safely
  (is (false? (assets/canvas-2d-full? #js {:fillRect (fn [& _])})))
  (is (true? (assets/canvas-2d-full? #js {:drawImage (fn [& _])
                                          :save (fn [])
                                          :restore (fn [])})))
  (is (false? (assets/image-ready? nil)))
  (is (false? (assets/image-ready? #js {:complete false :naturalWidth 0})))
  (is (true? (assets/image-ready? #js {:complete true :naturalWidth 64})))
  (is (= #{:cyan :crimson :amber :green}
         (set (vals assets/color->fighter-key))
         (set (keys assets/fighter-sprite-paths)))))
