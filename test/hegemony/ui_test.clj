(ns hegemony.ui-test
  (:require [clojure.test :refer [deftest is]]
            [hegemony.ui :as ui]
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
