(ns hegemony.ui-test
  (:require [clojure.test :refer [deftest is]]
            [hegemony.ui :as ui]
            [hegemony.upbge.tooltip :as tooltip]
            [hegemony.upbge.models :as models]))

(def ^:private view
  {:terrain {[3 4] :plain [5 5] :plain}
   :woods #{}
   :season :winter
   :units {[3 4] {:owner :red :cold? true} [5 5] {:owner :blue}}})

(defn- prefabs-at [coord]
  (set (map (comp :prefab second) (#'ui/tile-pieces view coord))))

(deftest units-in-danger-wear-frost
  (is (contains? (prefabs-at [3 4]) "P-frost"))
  (is (not (contains? (prefabs-at [5 5]) "P-frost")))
  (is (contains? (models/prefabs) "P-frost")))

(deftest tooltip-sits-beside-the-tile-and-stays-on-screen
  ;; camera straight above the origin, default zoom, 16:9
  (let [at #(tooltip/placement [0 0 10] [1 0 0 0 1 0 0 0 1] 22.0 [1600 900] [4.0 1.0] %)]
    (is (= 4.55 (first (at [2 0]))) "to the right")
    (is (= 6.45 (first (at [9 0]))) "flipped left at the right edge")
    (is (> 6.2 (second (at [0 6]))) "kept inside the top")))

(defn- overlap? [[ax ay aw ah] [bx by bw bh]]
  (and (< (Math/abs (- ax bx)) (/ (+ aw bw) 2.0))
       (< (Math/abs (- ay by)) (/ (+ ah bh) 2.0))))

(deftest tooltip-keeps-clear-of-hud-panels
  (let [cam [0 0 10] r [1 0 0 0 1 0 0 0 1]
        size [4.0 1.0]]
    (doseq [[tile panel] [[[2 0] [4.5 0.2 6.0 2.0]]     ; a panel right where it would go
                          [[8 4.5] [8.2 4.6 5.0 3.0]]    ; seat rows at the top right
                          [[-8 -5] [-6.0 -5.5 9.6 0.9]]]] ; the bottom strip
      (let [[x y] (tooltip/placement cam r 22.0 [1600 900] size tile [panel])]
        (is (not (overlap? [x y 4.0 1.0] panel)) (str "clear of the panel for " tile))
        (is (< (Math/abs y) 6.2) "and still on screen")))))
