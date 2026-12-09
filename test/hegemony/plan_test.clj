(ns hegemony.plan-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.ai.plan :as plan]
            [hegemony.ai.policy :as policy]
            [hegemony.rules-test :refer [scenario]]))

(defn- diagonal
  "The line walling off the top right corner of a 20x20 board at distance
  `c` from it: n units, about n²/2 tiles."
  [c]
  (for [y (range (inc c))] [(+ (- 19 c) y) y]))

(def ^:private corner
  {:castles {[10 2] :red [9 17] :blue}
   :buildings {[15 4] :farm [18 1] :lumber-mill}})

(deftest a-plan-walls-off-the-corner
  (let [s (scenario corner)
        {:keys [claim value cost]} (plan/plan s :red)]
    (is (every? claim [[15 4] [18 1] [19 0]]) "the corner, with its farm and mill")
    (is (not (claim [9 17])))
    (is (> value (* 3 cost)) "worth several points a unit")))

(deftest a-plan-counts-the-wall-already-built
  (let [line (remove #{[17 9] [18 10] [19 11]} (diagonal 11))
        s (scenario (assoc corner :units (zipmap (remove #{[10 2]} line) (repeat :red))
                           :player :blue))
        {:keys [claim wall]} (plan/plan s :red)]
    (is (= #{[17 9] [18 10] [19 11]} (set wall)))
    (is (every? claim [[15 4] [18 1] [19 0]]))))

(deftest a-plan-walls-out-rival-units
  (let [s (scenario (assoc corner :units {[18 2] :blue}))
        {:keys [claim]} (plan/plan s :red)]
    (is (not (claim [18 2])))
    (is (not (claim [18 1])) "the mill beside the blue unit is lost")
    (is (claim [10 5]))))

(deftest blocking-a-wall-costs-its-owner
  (let [line (remove #{[17 9] [18 10] [19 11]} (diagonal 11))
        s (scenario (assoc corner :units (zipmap (remove #{[10 2]} line) (repeat :red))
                           :player :blue))
        gain (plan/block-gains s :red [[18 10] [5 15]])]
    (is (pos? (gain [18 10])) "a unit in the gap pushes the wall in")
    (is (zero? (gain [5 15] 0)) "a unit far away does nothing")))

(deftest blue-stays-out-of-a-corner-about-to-close
  (let [line (take 6 (drop 2 (diagonal 11)))
        s (scenario (assoc corner :units (zipmap (remove #{[10 2]} line) (repeat :red))
                           :player :blue))
        top (map (comp second :action) (take 3 (policy/candidate-actions s true)))
        {:keys [claim]} (plan/plan s :red)]
    (is (= 3 (count top)))
    (is (not-any? claim top) "the wall closing would kill it")))

(deftest blue-builds-its-own-corner
  (let [s (scenario {:castles {[10 2] :red [9 17] :blue}
                     :buildings {[15 4] :farm [18 1] :lumber-mill [4 15] :farm [1 18] :lumber-mill}
                     :units (zipmap (remove #{[10 2]} (take 6 (drop 2 (diagonal 11)))) (repeat :red))
                     :player :blue})
        {:keys [wall claim]} (plan/plan s :blue)
        top (second (:action (first (policy/candidate-actions s true))))]
    (is (claim [4 15]))
    (is (claim [1 18]))
    (is (contains? wall top))))
