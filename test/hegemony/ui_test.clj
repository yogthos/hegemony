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
