(ns hegemony.scenery-test
  (:require [clojure.set]
            [clojure.test :refer [deftest is testing]]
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
    (is (every? #(re-find #"^P-tile-plain-\d-spring$" (:tile %)) looks) "spring by default")
    (is (= (scenery/tile-look view [7 9]) (scenery/tile-look view [7 9])) "stable per tile")))

(deftest woods-look-like-woods
  (let [looks (map #(scenery/tile-look view %) (:woods view))]
    (is (every? #(re-find #"^P-tile-woods-\d-spring$" (:tile %)) looks))
    (is (every? #(re-find #"^P-deco-woods-\d-spring$" (:deco %)) looks))))

(deftest sites-keep-their-tile
  (is (= {:tile "P-tile-forest-spring" :deco nil} (scenery/tile-look view [5 5]))))

(deftest every-look-has-a-prefab
  (testing "names line up with what the models define"
    (is (every? (set (scenery/prefab-names))
                (remove nil? (mapcat (juxt :tile :deco)
                                     (for [season [:spring :summer :autumn :winter]
                                           x (range 20) y (range 20)]
                                       (scenery/tile-look (assoc view :season season) [x y]))))))))

(deftest each-season-has-its-own-tiles
  (let [names (fn [season] (set (for [x (range 20) y (range 20)]
                                  (:tile (scenery/tile-look (assoc view :season season) [x y])))))]
    (is (every? #(re-find #"-winter$" %) (names :winter)))
    (is (empty? (clojure.set/intersection (names :autumn) (names :winter))))))

(deftest models-cover-every-look
  (let [defined (set (keys (models/prefabs)))
        palette (set (keys models/palette))]
    (is (every? defined (scenery/prefab-names)))
    (is (every? palette (mapcat (comp :mats (models/prefabs)) (scenery/prefab-names)))
        "every material has a colour")))

(deftest seasons-recolour-the-scenery
  (let [p (models/prefabs)]
    (is (not= (:mats (p "P-tile-plain-0-spring")) (:mats (p "P-tile-plain-0-winter"))))
    (is (= (:verts (p "P-deco-woods-0-spring")) (:verts (p "P-deco-woods-0-autumn"))) "same shapes")
    (is (some #{:snow} (:mats (p "P-deco-woods-0-winter"))) "snow on the pines")))

(deftest every-woods-clump-has-green-canopy
  (let [p (models/prefabs)
        green #{:leaf :leaf-light :leaf-dark}
        clumps (fn [season] (for [i (range 4)] (set (:mats (p (str "P-deco-woods-" i "-" (name season)))))))]
    (is (every? #(some green %) (clumps :spring)) "blossom is an accent, not the whole clump")
    (is (some #(contains? % :blossom) (clumps :spring)))
    (is (not-any? #(contains? % :blossom) (mapcat clumps [:summer :autumn :winter])))))
