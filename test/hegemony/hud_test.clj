(ns hegemony.hud-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.hud :as hud]))

(def ai-options {:mode :ai :human-color :red :ai-color :blue})

(deftest turn-banner
  (testing "human turn in AI mode"
    (let [b (hud/turn-banner {:turn {:player :red :round 3 :placements-remaining 2
                                     :structures-remaining 1}} ai-options)]
      (is (= :red (:color b)))
      (is (= "YOUR TURN" (:title b)))
      (is (= "Round 3   ·   2 units  +  build or expand" (:detail b))))
    (testing "slots used up drop out"
      (is (= "Round 3   ·   build or expand"
             (:detail (hud/turn-banner {:turn {:player :red :round 3 :placements-remaining 0
                                               :structures-remaining 1}} ai-options))))
      (is (= "Round 3   ·   1 unit"
             (:detail (hud/turn-banner {:turn {:player :red :round 3 :placements-remaining 1
                                               :structures-remaining 0}} ai-options))))))
  (testing "AI turn"
    (let [b (hud/turn-banner {:turn {:player :blue :round 3 :placements-remaining 1}} ai-options)]
      (is (= :blue (:color b)))
      (is (= "BLUE (AI) IS MOVING" (:title b)))
      (is (= "Round 3   ·   1 unit" (:detail b)))))
  (testing "hot-seat names the player"
    (is (= "BLUE'S TURN" (:title (hud/turn-banner {:turn {:player :blue :round 1 :placements-remaining 2}}
                                                  {:mode :hotseat}))))))

(deftest player-panel
  (testing "points, buffs and supplies are spelled out"
    (let [p (hud/player-panel :red {:armed? true :income 2 :tokens 4 :points 54
                                    :monopolies #{:farm} :farms 1 :mines 1 :mills 2}
                              (assoc ai-options :target 120))]
      (is (= "RED  (you)" (:title p)))
      (is (= ["54 / 120 points" "Armed: units count double" "Farm: +1 unit per turn"
              "Monopoly: farms" "Left: 4 buildings"]
             (:lines p)))))
  (testing "no buffs"
    (let [p (hud/player-panel :blue {:armed? false :income 1 :tokens 6 :points 0}
                              (assoc ai-options :target 120))]
      (is (= "BLUE  (AI)" (:title p)))
      (is (= ["0 / 120 points" "No buffs yet" "Left: 6 buildings"] (:lines p)))))
  (testing "progress towards armament for the viewer"
    (is (= ["0 / 120 points" "Mine 1/1  Mill 0/1 for armament" "Left: 6 buildings"]
           (:lines (hud/player-panel :red {:armed? false :income 1 :tokens 6 :points 0
                                           :farms 0 :mines 1 :mills 0}
                                     (assoc ai-options :target 120))))))
  (testing "a seat that is out"
    (is (= "GREEN  (AI)  -  out"
           (:title (hud/player-panel :green {:out? true :tokens 0 :points 3}
                                     {:mode :ai :human-color :red :ai-colors #{:green :blue}}))))))

(deftest several-ai-seats
  (let [opts {:mode :ai :human-color :red :ai-colors #{:green :blue :yellow}}]
    (is (= "YELLOW (AI) IS MOVING"
           (:title (hud/turn-banner {:turn {:player :yellow :round 1 :placements-remaining 2}} opts))))))

(deftest camera-clamp
  (let [bounds {:width 20 :height 20}]
    (is (= [5.0 5.0] (hud/clamp-target bounds [5.0 5.0])))
    (is (= [-1.0 20.0] (hud/clamp-target bounds [-9.0 30.0])))
    (testing "zoom steps through fixed levels"
      (is (= 22.0 (nth hud/zoom-levels hud/default-zoom)))
      (is (= 1 (hud/step-zoom 2 -1)))
      (is (= 0 (hud/step-zoom 0 -1)))
      (is (= (dec (count hud/zoom-levels)) (hud/step-zoom (dec (count hud/zoom-levels)) 1))))))

(deftest zoom-is-continuous
  (testing "pinching scales the view smoothly, spreading zooms in"
    (let [o hud/default-ortho
          in (hud/pinch-ortho o 1.0)
          out (hud/pinch-ortho o -1.0)]
      (is (< in o))
      (is (> out o))
      (is (< (- o in) 1.0) "one pinch event is a small step, not a jump")))
  (testing "a whole pinch gesture covers a good part of the range"
    (is (< (reduce hud/pinch-ortho hud/default-ortho (repeat 30 1.0)) 17.0)))
  (testing "the wheel steps by a quarter"
    (is (< (hud/wheel-ortho hud/default-ortho -1) hud/default-ortho))
    (is (> (hud/wheel-ortho hud/default-ortho 1) hud/default-ortho)))
  (testing "clamped to the zoom range"
    (let [[lo hi] hud/ortho-range]
      (is (= lo (reduce hud/pinch-ortho hud/default-ortho (repeat 500 1.0))))
      (is (= hi (reduce hud/pinch-ortho hud/default-ortho (repeat 500 -1.0))))
      (is (= lo (hud/wheel-ortho lo -1))))))
