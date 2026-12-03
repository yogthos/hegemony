(ns hegemony.scenery-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.scenery :as scenery]
            [hegemony.upbge.models :as models]))

(def ^:private view
  {:terrain (merge (into {} (for [x (range 20) y (range 20)] [[x y] :plain]))
                   {[5 5] :forest})
   :woods #{[2 2] [2 3] [3 2]}})

(deftest plain-land-varies
  (let [looks (for [x (range 20) y (range 20) :when (not= [x y] [5 5])
                    :when (not (contains? (:woods view) [x y]))]
                (scenery/tile-look view [x y]))]
    (is (< 1 (count (distinct (map :tile looks)))) "several ground shades")
    (is (< 2 (count (distinct (map :deco looks)))) "several kinds of scatter")
    (is (every? #(re-find #"^P-tile-plain-\d$" (:tile %)) looks))
    (is (= (scenery/tile-look view [7 9]) (scenery/tile-look view [7 9])) "stable per tile")))

(deftest woods-look-like-woods
  (let [looks (map #(scenery/tile-look view %) (:woods view))]
    (is (every? #(re-find #"^P-tile-woods-\d$" (:tile %)) looks))
    (is (every? #(re-find #"^P-deco-woods-\d$" (:deco %)) looks))))

(deftest sites-keep-their-tile
  (is (= {:tile "P-tile-forest" :deco nil} (scenery/tile-look view [5 5]))))

(deftest every-look-has-a-prefab
  (testing "names line up with what the models define"
    (is (every? (set (scenery/prefab-names))
                (remove nil? (mapcat (juxt :tile :deco)
                                     (for [x (range 20) y (range 20)]
                                       (scenery/tile-look view [x y]))))))))

(deftest models-cover-every-look
  (let [defined (set (keys (models/prefabs)))
        palette (set (keys models/palette))]
    (is (every? defined (scenery/prefab-names)))
    (is (every? palette (mapcat (comp :mats (models/prefabs)) (scenery/prefab-names)))
        "every material has a colour")))
