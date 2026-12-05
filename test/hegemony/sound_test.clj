(ns hegemony.sound-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.rules-test :refer [scenario]]
            [hegemony.rules.game :as game]
            [hegemony.sound :as sound]))

(defn- run
  "Cues for `command` applied to `before`, heard by `viewer`."
  [before command viewer]
  (let [[kind arg] command
        result (case kind
                 :place (game/place before arg)
                 :end-turn {:ok? true :state (game/end-turn before)})]
    (sound/cues before (:state result) command (dissoc result :state) viewer)))

(deftest placing-a-unit
  (let [s (scenario {:units {[19 0] :red [19 19] :blue} :placements 2})]
    (is (= [:place] (run s [:place [5 5]] :red)))
    (testing "another seat's placement sounds different"
      (is (= [:place-other] (run s [:place [5 5]] :blue))))))

(deftest refused-placement
  (let [s (scenario {:units {[4 5] :blue [6 5] :blue [5 4] :blue [5 6] :blue}})]
    (is (= [:refused] (run s [:place [5 5]] :red)))
    (testing "an AI's refusal is silent"
      (is (= [] (run s [:place [5 5]] :blue))))))

(deftest captures
  (let [s (scenario {:units {[5 5] :blue [4 5] :red [6 5] :red [5 4] :red [19 19] :blue}
                     :placements 2})]
    (testing "taking enemy units"
      (is (= [:place :capture] (run s [:place [5 6]] :red))))
    (testing "losing your own"
      (is (= [:place-other :lost] (run s [:place [5 6]] :blue))))))

;; seasons on, as in play
(defn- seasonal [s] (assoc-in s [:config :seasons :rules] :both))

(deftest buildings-changing-hands
  (let [s (scenario {:units {[19 0] :red [19 19] :blue} :buildings {[5 5] :farm}
                     :placements 2})]
    (is (= [:place :building-won] (run s [:place [4 5]] :red)))
    (is (= [:place-other] (run s [:place [4 5]] :blue))
        "a free farm taken by someone else costs blue nothing")
    (let [held (:state (game/place s [4 5]))
          blue (assoc held :turn {:player :blue :round 2 :placements-remaining 2})]
      (is (= [:place-other :building-lost] (run blue [:place [6 5]] :red))
          "a tie loses the farm"))))

(deftest ending-a-turn
  (let [s (scenario {:units {[19 0] :red [19 19] :blue}})]
    (is (= [:end-turn] (run s [:end-turn] :red)))
    (is (= [:your-turn] (run s [:end-turn] :blue)))
    (testing "the last placement ends the turn by itself"
      (is (= [:place-other :your-turn] (run s [:place [5 5]] :blue))))))

(deftest seasons-turning
  (let [s (seasonal (scenario {:units {[19 0] :red [19 19] :blue} :player :blue :round 3}))]
    (is (= [:summer] (run s [:end-turn] :red))
        "the season jingle stands in for the turn bell")
    (is (= [:end-turn :summer] (run s [:end-turn] :blue))))
  (testing "no season cues when seasons are off"
    (let [s (scenario {:units {[19 0] :red [19 19] :blue} :player :blue :round 3})]
      (is (= [:your-turn] (run s [:end-turn] :red))))))

(deftest winter-freeze
  (let [s (seasonal (scenario {:units {[1 0] :red [18 19] :blue [10 10] :red}
                               :castles {[0 0] :red [19 19] :blue}
                               :player :blue :round 12}))]
    (is (= [:freeze :spring] (run s [:end-turn] :red)))))

(deftest game-over
  (let [s (assoc-in (scenario {:units {[3 3] :red} :player :blue}) [:board :initial-player] :red)]
    (is (= [:victory] (run s [:end-turn] :red)))
    (is (= [:end-turn :defeat] (run s [:end-turn] :blue)))))

(deftest hot-seat
  (testing "every seat is local: the next player gets the bell, the winner the fanfare"
    (let [s (scenario {:units {[19 0] :red [19 19] :blue}})]
      (is (= [:end-turn :your-turn] (run s [:end-turn] :any))))
    (let [s (assoc-in (scenario {:units {[3 3] :red} :player :blue}) [:board :initial-player] :red)]
      (is (= [:end-turn :victory] (run s [:end-turn] :any))))
    (let [s (scenario {:units {[5 5] :blue [4 5] :red [6 5] :red [5 4] :red [19 19] :blue}
                       :placements 2})]
      (is (= [:place :capture] (run s [:place [5 6]] :any))))))
