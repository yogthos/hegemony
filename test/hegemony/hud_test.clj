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
      (is (= "Round 3   ·   2 units  +  build or wall" (:detail b))))
    (testing "slots used up drop out"
      (is (= "Round 3   ·   build or wall"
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
    (let [p (hud/player-panel :red {:armed? true :income 2 :tokens 4 :walls 5 :points 54
                                    :monopolies #{:farm} :farms 1 :mines 1 :mills 2}
                              (assoc ai-options :target 120))]
      (is (= "RED  (you)" (:title p)))
      (is (= ["54 / 120 points" "Armed: units count double" "Farm: +1 unit per turn"
              "Monopoly: farms" "Left: 4 buildings  ·  5 walls"]
             (:lines p)))))
  (testing "no buffs"
    (let [p (hud/player-panel :blue {:armed? false :income 1 :tokens 6 :walls 6 :points 0}
                              (assoc ai-options :target 120))]
      (is (= "BLUE  (AI)" (:title p)))
      (is (= ["0 / 120 points" "No buffs yet" "Left: 6 buildings  ·  6 walls"] (:lines p)))))
  (testing "progress towards armament for the viewer"
    (is (= ["0 / 120 points" "Mine 1/1  Mill 0/1 for armament" "Left: 6 buildings  ·  6 walls"]
           (:lines (hud/player-panel :red {:armed? false :income 1 :tokens 6 :walls 6 :points 0
                                           :farms 0 :mines 1 :mills 0}
                                     (assoc ai-options :target 120))))))
  (testing "a seat that is out"
    (is (= "GREEN  (AI)  -  out"
           (:title (hud/player-panel :green {:out? true :tokens 0 :walls 0 :points 3}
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

(deftest pinch-zooms-in-steps
  (let [run (fn [events] (reduce (fn [[total steps] m]
                                   (let [[t d] (hud/pinch-step total m)]
                                     [t (+ steps d)]))
                                 [0.0 0] events))]
    (testing "a moderate pinch out (magnification ~0.01 per event) zooms in"
      (is (neg? (second (run (repeat 30 1))))))
    (testing "pinching in zooms out"
      (is (pos? (second (run (repeat 30 -1))))))
    (testing "a reversed pinch starts over instead of cancelling the old sum"
      (is (neg? (second (run (concat (repeat 8 1) (repeat 3 -1) (repeat 12 1)))))))
    (is (= [0.0 0] (hud/pinch-step 0.0 0)))))

(deftest edge-scroll
  (is (= [0 0] (hud/edge-direction [0.5 0.5])))
  (is (= [-1 0] (hud/edge-direction [0.005 0.5])))
  (is (= [1 1] (hud/edge-direction [0.995 0.002])))
  (testing "a pointer outside the window does not scroll"
    (is (= [0 0] (hud/edge-direction [1.47 0.36])))
    (is (= [0 0] (hud/edge-direction [0.5 -0.2])))))
