(ns hegemony.hud-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.hud :as hud]))

(def ai-options {:mode :ai :human-color :red :ai-color :blue})

(deftest turn-banner
  (testing "human turn in AI mode"
    (let [b (hud/turn-banner {:turn {:player :red :round 3 :placements-remaining 2}} ai-options)]
      (is (= :red (:color b)))
      (is (= "YOUR TURN" (:title b)))
      (is (= "Round 3   ·   2 units" (:detail b))))
    (testing "one unit"
      (is (= "Round 3   ·   1 unit"
             (:detail (hud/turn-banner {:turn {:player :red :round 3 :placements-remaining 1}}
                                       ai-options))))))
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
    (let [p (hud/player-panel :red {:armed? true :income 2 :points 54
                                    :monopolies #{:farm} :farms 1 :mines 1 :mills 2}
                              (assoc ai-options :target 120))]
      (is (= "RED  (you)" (:title p)))
      (is (= ["54 / 120 points" "Armed: units count double" "Income: 2 units per turn"
              "Monopoly: farms"]
             (:lines p)))))
  (testing "no buffs"
    (let [p (hud/player-panel :blue {:armed? false :income 1 :points 0}
                              (assoc ai-options :target 120))]
      (is (= "BLUE  (AI)" (:title p)))
      (is (= ["0 / 120 points" "No buffs yet"] (:lines p)))))
  (testing "progress towards armament for the viewer"
    (is (= ["0 / 120 points" "Mine 1/1  Mill 0/1 for armament"]
           (:lines (hud/player-panel :red {:armed? false :income 1 :points 0
                                           :farms 0 :mines 1 :mills 0}
                                     (assoc ai-options :target 120))))))
  (testing "a seat that is out"
    (is (= "GREEN  (AI)  -  out"
           (:title (hud/player-panel :green {:out? true :points 3}
                                     {:mode :ai :human-color :red :ai-colors #{:green :blue}}))))))

(deftest several-ai-seats
  (let [opts {:mode :ai :human-color :red :ai-colors #{:green :blue :yellow}}]
    (is (= "YELLOW (AI) IS MOVING"
           (:title (hud/turn-banner {:turn {:player :yellow :round 1 :placements-remaining 2}} opts))))))

(deftest camera-clamp
  (let [bounds {:width 20 :height 20}]
    (is (= [5.0 5.0] (hud/clamp-target bounds [5.0 5.0])))
    (is (= [-1.0 20.0] (hud/clamp-target bounds [-9.0 30.0])))))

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

(deftest season-shows-in-the-banner
  (is (= "Round 3   ·   Summer   ·   2 units"
         (:detail (hud/turn-banner {:season :summer :turn {:player :red :round 3 :placements-remaining 2}}
                                   ai-options)))))

(deftest season-note-says-what-pays-now-and-next
  (is (= "Summer: mines arm their holders   ·   next: autumn"
         (hud/season-note {:season :summer :season-rules :harvest :season-left 1})))
  (is (= "Autumn: harvest, +1 unit per farm   ·   2 rounds left"
         (hud/season-note {:season :autumn :season-rules :harvest :season-left 2})))
  (is (= "Winter: lumber mills bank 2 a round   ·   next: spring"
         (hud/season-note {:season :winter :season-rules :stores :season-left 1
                           :yields {:farm {:autumn 3} :lumber-mill {:winter 2}}})))
  (is (= "Spring: nothing to bank   ·   3 rounds left"
         (hud/season-note {:season :spring :season-rules :stores :season-left 3 :yields {}})))
  (is (= "" (hud/season-note {:season :winter :season-rules :off}))))

(deftest panels-show-where-points-come-from
  (is (= ["49 / 120 points" "Land 30  ·  Buildings 13  ·  Stores 6" "Income: 3 units per turn"]
         (:lines (hud/player-panel :red {:income 3 :points 49 :parts {:land 30 :buildings 13 :stores 6}}
                                   {:mode :hotseat :target 120}))))
  (is (= ["0 / 120 points" "No buffs yet"]
         (:lines (hud/player-panel :red {:points 0 :parts {:land 0 :buildings 0 :stores 0}}
                                   {:mode :hotseat :target 120})))
      "nothing to break down yet"))

(deftest season-note-for-both
  (is (= "Autumn: harvest, +1 unit per farm, farms bank 2 a round   ·   3 rounds left"
         (hud/season-note {:season :autumn :season-rules :both :season-left 3
                           :yields {:farm {:autumn 2}}}))))

(deftest winter-note-warns-of-the-freeze
  (is (= "Winter: groups not beside your castle or a held mill freeze when it ends   ·   2 rounds left"
         (hud/season-note {:season :winter :season-rules :both :season-left 2 :winter-supply? true
                           :yields {:lumber-mill {:winter 1}}})))
  (is (= "Winter: lumber mills give +1 unit, lumber mills bank 1 a round   ·   2 rounds left"
         (hud/season-note {:season :winter :season-rules :both :season-left 2
                           :yields {:lumber-mill {:winter 1}}}))))

(deftest panels-count-units-that-will-freeze
  (is (= ["4 / 120 points" "Income: 2 units per turn" "Cold: 3 units will freeze"]
         (:lines (hud/player-panel :red {:income 2 :points 4 :cold 3}
                                   {:mode :hotseat :target 120})))))

;; --- hover tooltip ------------------------------------------------------------

(def ^:private tip-view
  {:terrain {[5 5] :field [6 6] :mountain [1 1] :plain [2 2] :plain [3 3] :plain}
   :woods #{}
   :buildings {[5 5] {:kind :farm :owner :red :forces {:red 3 :blue 2}}
               [6 6] {:kind :mine :owner nil :forces {}}}
   :units {[2 2] {:owner :blue :cold? true}}
   :castles {[3 3] {:owner :red :ruin? false}}})

(deftest tooltip-lines-for-what-is-under-the-pointer
  (is (= ["Farm held by red" "red 3  ·  blue 2"] (hud/tip-lines tip-view [5 5])))
  (is (= ["Mine (contested)"] (hud/tip-lines tip-view [6 6])))
  (is (= ["Blue unit" "will freeze when winter ends"] (hud/tip-lines tip-view [2 2])))
  (is (= ["Red castle"] (hud/tip-lines tip-view [3 3])))
  (is (nil? (hud/tip-lines tip-view [1 1])) "bare land: no tooltip")
  (is (nil? (hud/tip-lines tip-view nil))))

(deftest tooltip-panel-fits-its-text
  (let [[w1 h1] (hud/tip-size ["Mine (contested)"])
        [w2 h2] (hud/tip-size ["Farm held by red" "red 3  ·  blue 2"])]
    (is (< h1 h2))
    (is (< w1 (first (hud/tip-size ["Lumber mill held by yellow"]))))
    (is (pos? w2))))

(deftest tooltip-fades-in-and-out
  (is (< 0.0 (hud/fade 0.0 1.0 0.05) 1.0) "partway in after one frame")
  (is (= 1.0 (hud/fade 0.9 1.0 0.5)) "never overshoots")
  (is (= 0.0 (hud/fade 0.1 0.0 0.5)))
  (is (> 0.3 (hud/fade 0.0 1.0 0.016)) "takes a few frames, not one"))

(deftest points-map-into-camera-space
  ;; a camera at [0 0 10] looking straight down, unrotated
  (is (= [2.0 3.0 -10.0] (mapv double (hud/to-camera [0 0 10] [1 0 0 0 1 0 0 0 1] [2 3 0]))))
  ;; turned a quarter about z: world +x is camera -y
  (is (= [0.0 -1.0 -10.0] (mapv #(/ (Math/round (* 1e6 %)) 1e6)
                                (hud/to-camera [0 0 10] [0 -1 0 1 0 0 0 0 1] [1 0 0])))))
