(ns hegemony.ai-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.ai.policy :as policy]
            [hegemony.rules.board :as board]
            [hegemony.ai.search :as search]
            [hegemony.ai.shape :as shape]
            [hegemony.rules.game :as game]
            [hegemony.rules-test :refer [scenario]]))

(defn- ring [lo hi]
  (set (for [x (range lo (inc hi)) y (range lo (inc hi))
             :when (or (#{lo hi} x) (#{lo hi} y))]
         [x y])))

(defn- think [state _player & [opts]]
  (search/run state (merge {:seed 3 :max-iterations 60} opts)))

(deftest search-takes-a-capture
  (let [s (scenario {:units {[5 5] :blue [4 5] :red [6 5] :red [5 4] :red
                             [10 10] :blue [10 11] :blue}})
        result (think s :red)]
    (is (= [:place [5 6]] (:action result)))))

(deftest search-saves-a-group-in-atari
  (let [s (scenario {:units {[5 5] :red [4 5] :blue [6 5] :blue [5 4] :blue
                             [0 12] :red}})
        result (think s :red)]
    (is (= [:place [5 6]] (:action result)))))

(deftest policy-contests-a-building
  (let [s (scenario {:units {[3 3] :red [5 4] :blue [15 15] :blue}
                     :buildings {[4 4] :farm}})
        top (:action (first (policy/candidate-actions s)))]
    (is (= :place (first top)))
    (is (contains? #{[3 4] [4 3] [4 5]} (second top)) "takes the farm from the tie")))

(deftest search-is-bounded-and-legal
  (let [s (game/new-game board/default-config 42)
        started (System/nanoTime)
        result (search/run s {:seed 5 :max-time-ms 400})
        ms (/ (- (System/nanoTime) started) 1e6)]
    (is (< ms 1500))
    (is (pos? (:visits result)))
    (is (:ok? (game/apply-action s (:action result))))))

(deftest closers-find-the-sealing-tile
  (let [s (scenario {:units (merge (zipmap (disj (ring 3 9) [6 3]) (repeat :red)) {[15 15] :blue})
                     :buildings {[6 6] :farm}})]
    (is (= 25 (get (shape/closers s :red) [6 3])))
    (is (nil? (get (shape/closers s :blue) [6 3])))
    (testing "a one-tile gap counts as nearly closed"
      (is (contains? (shape/gaps s :red) [6 3]))
      (is (= 25.0 (shape/potential s :red))))))

(deftest search-seals-a-domain
  (let [s (scenario {:units (merge (zipmap (disj (ring 3 9) [6 3]) (repeat :red))
                                   {[15 15] :blue [15 16] :blue})
                     :buildings {[6 6] :farm}})
        result (think s :red)
        after (:state (game/apply-action s (:action result)))]
    ;; sealing from one step outside also closes it, one tile larger
    (is (contains? #{[:place [6 2]] [:place [6 3]]} (:action result)))
    (is (<= 52 (game/score after :red)))))

(deftest four-player-search-is-legal
  (let [s (game/new-game (assoc board/default-config :players 4) 9)
        result (search/run s {:seed 5 :max-time-ms 400})]
    (is (pos? (:visits result)))
    (is (:ok? (game/apply-action s (:action result))))))

(deftest policy-offers-domaine-actions
  (testing "a unit that seals our domain"
    (let [s (scenario {:units (merge (zipmap (disj (ring 3 9) [6 3]) (repeat :red)) {[15 15] :blue})
                       :buildings {[6 6] :farm}})]
      (is (some #{[:place [6 3]]} (map :action (policy/candidate-actions s))))
      (is (every? #{:place :end-turn} (map (comp first :action) (policy/candidate-actions s))))))
  (testing "garrisoning a domain under siege"
    (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[8 15] :blue [9 15] :blue})
                       :buildings {[8 8] :farm}})
          top (:action (first (policy/candidate-actions s)))
          d (first (get-in s [:analysis :domains]))]
      (is (= :place (first top)))
      (is (contains? (:tiles d) (second top)) "the best move reinforces the domain"))))
