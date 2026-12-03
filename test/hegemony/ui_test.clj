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

(deftest building-hover-shows-the-tally
  (let [v {:terrain {[5 5] :field} :woods #{}
           :buildings {[5 5] {:kind :farm :owner :red :forces {:red 3 :blue 2}}
                       [6 6] {:kind :mine :owner nil :forces {:red 2 :blue 2}}
                       [7 7] {:kind :lumber-mill :owner nil :forces {}}}}
        info #(#'ui/tile-info (assoc-in v [:terrain %] :plain) %)]
    (is (= "Field  -  Farm held by red  ·  red 3, blue 2" (#'ui/tile-info v [5 5])))
    (is (= "Plain  -  Mine (contested)  ·  red 2, blue 2" (info [6 6])))
    (is (= "Plain  -  Lumber mill (contested)" (info [7 7])))))

(deftest hover-label-gets-a-panel-only-with-text
  (let [v {:terrain {[5 5] :field} :woods #{} :buildings {}}
        panel (fn [hover] (some (fn [[_ p]] (when (= "TilePanel" (:name p)) p))
                                (#'ui/tile-entries v {:hover hover})))]
    (is (true? (:visible? (panel [5 5]))))
    (is (false? (:visible? (panel nil))))))
