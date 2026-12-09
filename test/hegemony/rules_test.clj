(ns hegemony.rules-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.view :as view]))

;; the core rules are tested with all-year buffs; season tests opt in
(def config (assoc-in board/default-config [:seasons :rules] :off))

(defn- all-coords [b]
  (for [y (range (:height b)) x (range (:width b))] [x y]))

(defn scenario
  "A fresh game on an all-`terrain` board with exactly the given units and
  buildings, red to move."
  [{:keys [units buildings castles terrain overrides player placements round players woods]
    :or {terrain :plain player :red placements 1 round 2 players 2}}]
  (let [base (game/new-game (assoc config :players players) 7)
        b (:board base)
        coords (set (all-coords b))
        terrain-map (merge (zipmap coords (repeat terrain)) overrides)]
    (game/settle
      (assoc base
             :board (assoc b :terrain terrain-map :initial-player :red :woods (or woods #{}))
             :units (into {} (map (fn [[c o]] [c {:owner o}])) units)
             :buildings (into {} (map (fn [[c k]] [c {:kind k}])) buildings)
             :castles (or castles {})
             :turn {:player player :round round :placements-remaining placements}))))

(defn- ring
  "Coordinates on the border of the square [lo, hi]²."
  [lo hi]
  (set (for [x (range lo (inc hi)) y (range lo (inc hi))
             :when (or (#{lo hi} x) (#{lo hi} y))]
         [x y])))

;; --- board generation ------------------------------------------------------

(deftest generation-is-deterministic
  (is (= (board/generate-board config 42) (board/generate-board config 42)))
  (is (not= (:terrain (board/generate-board config 42))
            (:terrain (board/generate-board config 43)))))

(defn- building-for-site? [terrain c] (some? (board/building-for (terrain c))))

(deftest woods-are-scenery
  (doseq [seed (range 1 13)]
    (let [b (board/generate-board config seed)
          terrain (:terrain b)
          woods (:woods b)
          castles (set (vals (:starts b)))]
      (is (= woods (:woods (board/generate-board config seed))) "the same seed, the same woods")
      (is (<= 30 (count woods) 90) (str "a fair amount of woods: " (count woods)))
      (is (every? #(= :plain (terrain %)) woods) "only on plain land")
      (is (not-any? castles woods))
      (is (every? #(woods (board/rotate-quarter b %)) woods) "every seat sees the same woods")
      (is (every? (fn [m] (<= 2 (count (filter woods (board/neighbors b m)))))
                  (filter #(= :forest (terrain %)) (board/coords b)))
          "every lumber mill stands in a grove")
      (is (not-any? (fn [c] (some #(#{:field :mountain} (terrain %)) (board/neighbors b c))) woods)
          "farms and mines keep a clearing")
      (is (> (count woods) (count (filter #(= 1 (count (filter woods (board/neighbors b %)))) woods)))
          "woods grow in clumps")))
  (testing "woods score like any plain tile"
    (let [s (scenario {:units {[0 0] :red [19 19] :blue}})
          s' (assoc-in s [:board :woods] (set (board/coords (:board s))))]
      (is (= (game/score s :red) (game/score s' :red))))))

(deftest generation-is-fair
  (doseq [seed (range 1 25)]
    (let [b (board/generate-board config seed)
          terrain (:terrain b)
          sites (filter #(board/building-for (terrain %)) (all-coords b))]
      (testing (str "seed " seed)
        (is (board/valid-board? b config))
        (is (every? (fn [c] (= (terrain c) (terrain (board/rotate-quarter b c)))) (all-coords b))
            "every seat looks out on the same land")
        (is (= #{:plain :field :forest :mountain} (set (vals terrain))))
        (testing "resource sites are few and spread out"
          (is (= (* 4 (reduce + (vals (:sites config)))) (count sites)))
          (is (every? (fn [[a c]] (or (= a c) (> (board/chebyshev a c) 1)))
                      (for [a sites c sites] [a c]))
              "no two sites touch, so one unit cannot hold two"))
        (doseq [[_ start] (:starts b)]
          (is (= :plain (terrain start)))
          (doseq [kind [:field :forest :mountain]]
            (is (<= 1 (board/terrain-near b start kind (get-in config [:fairness :radius])))
                (str "a " (name kind) " near every castle"))))))))

(deftest buildings-come-with-the-map
  (let [s (game/new-game config 42)
        terrain (get-in s [:board :terrain])
        sites (set (filter #(board/building-for (terrain %)) (keys terrain)))]
    (is (= sites (set (keys (:buildings s)))) "a building on every site, none elsewhere")
    (is (every? (fn [[c b]] (= (board/building-for (terrain c)) (:kind b))) (:buildings s))
        "the site sets the kind")
    (is (every? #(nil? (:owner %)) (vals (get-in s [:analysis :buildings])))
        "nobody holds a building at the start")
    (is (= :unknown-action (:reason (game/apply-action s [:build (first sites)])))
        "there is no build action")))

(deftest board-is-20-by-20
  (let [b (board/generate-board config 42)]
    (is (= [20 20] [(:width b) (:height b)]))
    (is (= 400 (count (:terrain b))))
    (is (= (get-in b [:starts :blue]) (board/rotate b (get-in b [:starts :red]))))))

(deftest second-player-gets-a-first-turn-bonus
  (let [s (game/new-game config 42)
        first-player (get-in s [:turn :player])
        s' (game/end-turn s)]
    (is (= 1 (get-in s [:turn :placements-remaining])))
    (is (not= first-player (get-in s' [:turn :player])))
    (is (= (inc (:second-player-bonus config)) (get-in s' [:turn :placements-remaining])))
    (testing "only on the first turn"
      (let [s'' (game/end-turn (game/end-turn s'))]
        (is (= (:player (:turn s')) (get-in s'' [:turn :player])))
        (is (= 1 (get-in s'' [:turn :placements-remaining])))))))

(deftest view-shows-both-players-public-buffs
  (let [s (scenario {:units (merge (zipmap (ring 0 4) (repeat :red))
                                   (zipmap (ring 12 16) (repeat :blue)))
                     :buildings {[1 1] :mine [3 3] :lumber-mill [13 13] :farm}})
        v (view/project s :blue)]
    (is (= {:armed? true :income 1} (select-keys (get-in v [:players :red]) [:armed? :income])))
    (is (= {:armed? false :income 2} (select-keys (get-in v [:players :blue]) [:armed? :income])))
    (testing "own building details only for the viewer"
      (is (contains? (get-in v [:players :blue]) :mines))
      (is (not (contains? (get-in v [:players :red]) :mines))))
    (testing "armed enemy units are marked"
      (let [v (view/project s :red)]
        (is (true? (get-in v [:units [0 0] :armed?])))))))

(deftest new-game-setup
  (let [s (game/new-game config 42)
        b (:board s)
        starts (:starts b)]
    (is (= {(:red starts) :red (:blue starts) :blue} (:castles s)))
    (is (= {(board/unit-start b (:red starts)) {:owner :red}
            (board/unit-start b (:blue starts)) {:owner :blue}} (:units s)))
    (is (= [10 3] (board/unit-start b (:red starts))) "the first unit faces the centre")
    (is (nil? (:walls s)) "no walls")
    (is (= 1 (get-in s [:turn :placements-remaining])))
    (is (not (contains? s :tokens)) "no building tokens")
    (is (not (contains? (:turn s) :structures-remaining)))))

;; --- captures --------------------------------------------------------------

(deftest go-capture
  (let [s (scenario {:units {[5 5] :blue [4 5] :red [6 5] :red [5 4] :red}})
        r (game/place s [5 6])]
    (is (:ok? r))
    (is (= #{[5 5]} (:captured r)))
    (is (nil? (get-in r [:state :units [5 5]])))))

(deftest suicide-rejected
  (let [s (scenario {:units {[4 5] :blue [6 5] :blue [5 4] :blue [5 6] :blue}})
        r (game/place s [5 5])]
    (is (not (:ok? r)))
    (is (= :suicide (:reason r)))
    (is (= s (:state r)))))

(deftest capture-beats-suicide
  (let [s (scenario {:units {[0 0] :blue [1 0] :red [0 2] :red [1 1] :red}})
        r (game/place s [0 1])]
    (is (:ok? r))
    (is (= #{[0 0]} (:captured r)))))

(deftest mixed-colours-do-not-capture
  (testing "a group whose liberties two colours took between them lives"
    (let [s (scenario {:players 3 :units {[5 5] :blue [4 5] :red [6 5] :green [5 4] :red}})
          r (game/place s [5 6])]
      (is (:ok? r))
      (is (empty? (:captured r)))
      (is (= :blue (get-in r [:state :units [5 5] :owner])))))
  (testing "nor is placing into such a hole suicide"
    (let [s (scenario {:players 3 :player :blue
                       :units {[4 5] :red [6 5] :green [5 4] :red [5 6] :green}})
          r (game/place s [5 5])]
      (is (:ok? r))))
  (testing "a castle hemmed in by two colours stands"
    (let [s (scenario {:players 3 :units {[1 0] :green}
                       :castles {[0 0] :blue [19 19] :red [0 19] :green}})
          r (game/place s [0 1])]
      (is (:ok? r))
      (is (empty? (get-in r [:state :out]))))))

(deftest a-ruin-walls-for-nobody
  (let [s (-> (scenario {:players 3 :units {[0 1] :blue [1 1] :red}
                         :castles {[0 0] :green [19 19] :blue [10 19] :red}})
              (assoc :out #{:green})
              game/settle)
        r (game/place s [0 2])]
    (is (= #{[0 1]} (:captured r)))))

(deftest controlled-building-is-a-supply-liberty
  (testing "a unit beside its own controlled farm survives being surrounded"
    ;; red's three at [5 5]'s sides touch the farm at its corners: force 3,
    ;; against blue's 1 + 3
    (let [s (scenario {:units {[5 5] :blue [4 7] :blue [5 7] :blue [6 7] :blue
                               [4 5] :red [5 4] :red [6 5] :red}
                       :buildings {[5 6] :farm}})]
      (is (= :blue (get-in s [:analysis :buildings [5 6] :owner])))
      (is (= #{[5 6]} (placement/liberties (:board s) (:units s)
                                           (game/supply-fn s) #{[5 5]})))))
  (testing "an enemy building gives no liberty"
    (let [s (scenario {:units {[5 5] :blue [4 5] :red [5 4] :red [6 4] :red [4 6] :red [6 6] :red}
                       :buildings {[5 6] :farm}})
          r (game/place s [6 5])]
      (is (= :red (get-in s [:analysis :buildings [5 6] :owner])))
      (is (:ok? r))
      (is (= #{[5 5]} (:captured r))))))

;; --- enclosure ------------------------------------------------------------

(deftest enclosed-group-is-captured
  (testing "closing a ring kills the group inside even with empty tiles left"
    (let [walls (disj (ring 3 7) [5 3])
          s (scenario {:units (merge (zipmap walls (repeat :red)) {[5 5] :blue [4 4] :blue})
                       :castles {[15 15] :blue}})
          r (game/place s [5 3])]
      (is (:ok? r))
      (is (= #{[5 5] [4 4]} (:captured r)))
      (is (nil? (get-in r [:state :units [5 5]])))
      (is (nil? (get-in r [:state :analysis :control [5 5]]))
          "an empty pocket without a structure scores nothing")))
  (testing "the board edge closes a ring too"
    (let [s (scenario {:units {[0 0] :blue [2 0] :red [2 1] :red [1 2] :red}
                       :castles {[15 15] :blue}})
          r (game/place s [0 2])]
      (is (= #{[0 0]} (:captured r)))))
  (testing "a seat without a castle is only captured by losing its liberties"
    (let [walls (disj (ring 3 7) [5 3])
          s (scenario {:units (merge (zipmap walls (repeat :red)) {[5 5] :blue})})
          r (game/place s [5 3])]
      (is (empty? (:captured r))))))

(deftest cut-off-from-castle-is-captured
  (let [;; a red wall down column 10, missing [10 0]
        wall (for [y (range 1 20)] [10 y])
        units (merge (zipmap wall (repeat :red))
                     {[3 3] :blue [4 3] :blue [15 15] :blue})
        s (scenario {:units units :castles {[15 10] :blue}})]
    (testing "an open board kills nothing"
      (is (= :blue (get-in s [:units [3 3] :owner]))))
    (testing "closing the wall kills blue's units on the side without its castle,
              however large that side is"
      (let [r (game/place s [10 0])]
        (is (:ok? r))
        (is (= #{[3 3] [4 3]} (:captured r)))
        (is (= :blue (get-in r [:state :units [15 15] :owner])))))
    (testing "placing on the far side of a closed wall is suicide"
      (let [closed (scenario {:units (assoc (zipmap (conj wall [10 0]) (repeat :red))
                                            [15 15] :blue)
                              :castles {[15 10] :blue} :player :blue})
            r (game/place closed [3 3])]
        (is (not (:ok? r)))
        (is (= :suicide (:reason r)))))))

(deftest mixed-walls-do-not-enclose
  (let [;; column 10 walled by red above, green below
        wall (merge (zipmap (for [y (range 0 10)] [10 y]) (repeat :red))
                    (zipmap (for [y (range 11 20)] [10 y]) (repeat :green)))
        s (scenario {:players 3
                     :units (assoc wall [3 3] :blue [15 15] :blue)
                     :castles {[15 10] :blue}})
        r (game/place s [10 10])]
    (is (:ok? r))
    (is (empty? (:captured r)))
    (is (= :blue (get-in r [:state :units [3 3] :owner])))))

(deftest surrounded-castle-eliminates
  (testing "taking the castle's last free side puts its seat out"
    (let [s (scenario {:units {[1 0] :red [3 3] :red [12 12] :blue [13 12] :blue}
                       :castles {[0 0] :blue [19 19] :red}})
          r (game/place s [0 1])
          s' (:state r)]
      (is (:ok? r))
      (is (= #{[12 12] [13 12]} (:captured r)) "every unit of the seat goes")
      (is (contains? (:out s') :blue))
      (is (= :red (:winner s')))
      (is (= :elimination (:victory s')))))
  (testing "units beside the castle add their free tiles to its own"
    (let [s (scenario {:units {[1 0] :red [0 1] :blue}
                       :castles {[0 0] :blue [19 19] :red}})
          r (game/place s [1 1])]
      (is (:ok? r))
      (is (not (contains? (:out (:state r)) :blue)) "[0 2] is still open")
      (let [r2 (game/place (assoc-in (:state r) [:turn :player] :red) [0 2])]
        (is (contains? (:out (:state r2)) :blue)))))
  (testing "a seat may not fill its own castle's last free side"
    (let [s (scenario {:units {[1 0] :red [1 1] :red [0 2] :red}
                       :castles {[0 0] :blue [19 19] :red} :player :blue})
          r (game/place s [0 1])]
      (is (not (:ok? r)))
      (is (= :suicide (:reason r))))))

(deftest a-standing-castle-keeps-its-seat
  (let [s (scenario {:units {[3 3] :red} :castles {[0 0] :blue [19 19] :red} :player :blue})
        s' (game/end-turn (assoc-in s [:board :initial-player] :red))]
    (is (not (contains? (:out s') :blue)) "no units, but the castle stands")
    (is (nil? (:winner s')))))

(deftest placing-inside-an-enemy-enclosure-is-refused
  (let [s (scenario {:units (zipmap (ring 3 7) (repeat :red)) :player :blue
                     :castles {[15 15] :blue}})
        r (game/place s [5 5])]
    (is (not (:ok? r)))
    (is (= :suicide (:reason r)))))

(deftest losing-a-building-liberty-elsewhere-captures
  (testing "a group living only off its farm dies when the farm is contested
            by a unit that does not touch the group"
    ;; blue holds it 2-1 with a unit at its corner; red's second unit ties it
    (let [s (scenario {:units {[0 0] :blue [2 1] :blue [0 1] :red} :buildings {[1 0] :farm}})
          r (game/place s [2 0])]
      (is (= :blue (get-in s [:analysis :buildings [1 0] :owner])))
      (is (:ok? r))
      (is (= #{[0 0]} (:captured r)))
      (is (nil? (get-in r [:state :units [0 0]]))))))

;; --- buildings -------------------------------------------------------------

(deftest diagonal-units-form-one-group
  (testing "units touching at a corner are one group"
    (is (= #{[5 5] [6 6] [7 5]}
           (placement/unit-group {[5 5] {:owner :red} [6 6] {:owner :red} [7 5] {:owner :red}} [5 5]))))
  (testing "a diagonal pair lives while any member has a liberty"
    ;; blue fills every side tile of [5 5] but [6 6] still breathes
    (let [s (scenario {:units {[5 5] :red [6 6] :red [4 5] :blue [5 4] :blue [6 5] :blue
                               [19 19] :red [0 19] :blue}
                       :player :blue})
          r (game/apply-action s [:place [5 6]])]
      (is (:ok? r))
      (is (= :red (get-in r [:state :units [5 5] :owner])) "joined to [6 6] it survives")))
  (testing "a castle joins a unit at its corner"
    (let [s (scenario {:units {[6 6] :red [0 19] :blue} :castles {[5 5] :red [15 15] :blue}})]
      (is (not (contains? (game/cold-units (assoc-in s [:config :seasons :rules] :harvest)) [6 6]))
          "the corner unit counts as touching the castle"))))

(deftest building-control-by-correlation-of-forces
  ;; far-off units of both colours keep the open board contested
  (let [ctl (fn [units] (get-in (scenario {:units (merge {[19 0] :red [19 19] :blue} units)
                                           :buildings {[5 5] :farm}})
                                [:analysis :buildings [5 5] :owner]))]
    (is (nil? (ctl {})))
    (is (= :red (ctl {[4 5] :red})))
    (is (= :blue (ctl {[4 5] :red [6 5] :blue [5 4] :blue})))
    (is (nil? (ctl {[4 5] :red [6 5] :blue})) "equal force: nobody")
    (is (= :red (ctl {[4 4] :red})) "a unit at a corner touches it too")
    (testing "a group touching the building brings all its units"
      ;; red's chain of three touches the farm at [4 5]; blue's two units
      ;; touch it apart
      (is (= :red (ctl {[4 5] :red [4 4] :red [3 4] :red [5 4] :blue [6 5] :blue})))
      (is (nil? (ctl {[4 5] :red [3 5] :red [5 4] :blue [6 5] :blue})) "2 against 2")
      (is (= :blue (ctl {[4 5] :red [5 4] :blue [6 4] :blue})) "blue's pair counts 2")
      (is (= :red (ctl {[4 5] :red [4 6] :red [5 6] :red [6 5] :blue}))
          "a group touching on two sides counts each unit once: 3 against 1"))))

(deftest armed-units-count-double
  ;; red's mine and mill sit inside a domain in the corner
  (let [s (scenario {:units (merge (zipmap (ring 0 4) (repeat :red))
                                   {[8 7] :red [8 9] :blue [7 8] :blue})
                     :buildings {[1 1] :mine [3 3] :lumber-mill [8 8] :farm}})]
    (is (true? (get-in s [:armed :red])))
    (is (false? (get-in s [:armed :blue])))
    (is (= 2 (game/strength s :red)))
    ;; red has 1 adjacent unit at strength 2, blue has 2 at strength 1: tie.
    (is (nil? (get-in s [:analysis :buildings [8 8] :owner])))))

(deftest farm-income
  (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[15 15] :blue})
                     :buildings {[4 4] :farm} :player :blue})
        s' (:state (game/place s [15 14]))]
    (is (= :red (get-in s' [:turn :player])))
    (is (= 2 (get-in s' [:turn :placements-remaining])) "1 base + 1 for holding a farm"))
  (testing "farms do not stack"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[15 15] :blue})
                       :buildings {[6 6] :farm [4 4] :farm} :player :blue})]
      (is (= 2 (game/controlled-buildings s :red :farm)))
      (is (= 2 (game/income s :red))))))

;; --- territory -------------------------------------------------------------

(defn- controlled [s player]
  (set (keep (fn [[c o]] (when (= player o) c)) (get-in s [:analysis :control]))))

(deftest territory-comes-from-domains
  (testing "open land and units without a structure score nothing"
    (let [s (scenario {:units {[6 6] :red [6 7] :red [12 12] :blue}})]
      (is (empty? (controlled s :red)))
      (is (zero? (count (controlled s :red))))))
  (testing "an enclosed area without a structure scores nothing"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})})]
      (is (empty? (controlled s :red)))))
  (testing "an enclosed area holding a structure is a domain: interior and walls"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                       :buildings {[5 5] :farm}})
          interior (set (for [x (range 4 7) y (range 4 7)] [x y]))]
      (is (= (into interior (ring 3 7)) (controlled s :red)))
      (is (nil? (get-in s [:analysis :buildings [5 5] :owner]))
          "the structure scores, but works only with a unit beside it")
      (is (= 1 (game/income s :red)))))
  (testing "size does not matter"
    (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
                       :buildings {[8 8] :mine}})]
      (is (= (* 13 13) (count (controlled s :red))))))
  (testing "the board edge closes a domain"
    (let [wall (for [x (range 0 6)] [x 5])
          wall (concat wall (for [y (range 0 5)] [5 y]))
          s (scenario {:units (merge (zipmap wall (repeat :red)) {[19 19] :blue})
                       :buildings {[1 1] :farm}})]
      (is (= 36 (count (controlled s :red))))))
  (testing "an enemy unit inside spoils the domain"
    (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[8 9] :blue})
                       :buildings {[8 8] :mine}})]
      (is (not (contains? (controlled s :red) [5 5])))
      (is (nil? (get-in s [:analysis :control [5 5]])))))
  (testing "outside a domain a controlled structure scores only its own tile"
    (let [s (scenario {:units {[5 5] :red [19 19] :blue} :buildings {[5 6] :farm}})]
      (is (= #{[5 6]} (controlled s :red)))))
  (testing "a player alone on the board owns all of it"
    ;; only reachable by elimination, which ends the game anyway
    (let [s (scenario {:units {[5 5] :red} :buildings {[5 6] :farm}})]
      (is (= 400 (count (controlled s :red)))))))

(deftest board-has-quarter-turn-symmetry
  (doseq [seed [1 2 3]]
    (let [b (board/generate-board (assoc config :players 4) seed)]
      (is (every? (fn [c] (= (get-in b [:terrain c])
                             (get-in b [:terrain (board/rotate-quarter b c)])))
                  (all-coords b)))
      (is (= 4 (count (:starts b)))))))

(deftest four-player-turn-order
  (let [s (game/new-game (assoc config :players 4 :second-player-bonus 3) 4)
        seen (map #(get-in % [:turn]) (take 5 (iterate game/end-turn s)))]
    (is (= [:red :green :blue :yellow] (:players s)))
    (is (= 4 (count (:castles s))))
    (is (= [:red :green :blue :yellow :red] (map :player seen)))
    (is (= [1 4 4 4 1] (map :placements-remaining seen)) "a configured komi goes to every later seat")
    (is (= [1 1 1 1 2] (map :round seen)))))

(deftest seats-without-units-drop-out-at-round-end
  (testing "a seat with no castle and no units is out when the round ends"
    (let [s (scenario {:players 3 :units {[3 3] :red [9 9] :blue} :player :blue})
          s' (game/end-turn s)]
      (is (= #{:green} (:out s')))
      (is (nil? (:winner s')))
      (is (= :red (get-in s' [:turn :player])))))
  (testing "a fallen castle is a ruin that no longer blocks anyone's domain"
    (let [s (scenario {:players 3
                       :units (merge (zipmap (ring 2 14) (repeat :red))
                                     {[7 8] :red [9 8] :red [8 7] :red [19 19] :blue})
                       :castles {[8 8] :green [0 19] :blue}})
          r (game/place s [8 9])]
      (is (:ok? r))
      (is (= #{:green} (:fallen r)))
      (is (= #{:green} (get-in r [:state :out])))
      (is (nil? (get-in r [:state :winner])) "blue is still in")
      (is (contains? (controlled (:state r) :red) [8 8])))))

;; --- Domaine mechanics -------------------------------------------------------

(deftest castles-anchor-domains
  (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                     :castles {[5 5] :red}})]
    (is (contains? (controlled s :red) [4 4]))
    (is (= 5 (game/score s :red)) "the castle alone: bare land and walls score nothing"))
  (testing "a rival's castle inside keeps it from being a domain"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                       :castles {[5 5] :blue}})]
      (is (empty? (controlled s :red))))))

(deftest a-castle-is-part-of-its-owners-wall
  (let [walls (-> (zipmap (ring 3 7) (repeat :red)) (dissoc [5 3]) (assoc [19 19] :blue))
        s (scenario {:units walls :castles {[5 3] :red [15 15] :blue} :buildings {[5 5] :farm}})
        d (first (filter #(= :red (:owner %)) (get-in s [:analysis :domains])))]
    (is d "the ring closes through the castle")
    (is (= 9 (count (:tiles d))))
    (is (= {:land (+ 8 5) :buildings 3 :kills 0} (game/score-parts s :red))
        "8 farmland, the castle beside it, the farm")))

(deftest a-held-building-is-part-of-its-holders-wall
  ;; a red ring with a farm in its wall at [5 3]; red's units beside the
  ;; farm hold it
  (let [walls (-> (zipmap (ring 3 7) (repeat :red)) (dissoc [5 3]) (assoc [19 19] :blue))
        s (scenario {:units walls :castles {[15 15] :blue} :buildings {[5 3] :farm}})
        d (first (filter #(= :red (:owner %)) (get-in s [:analysis :domains])))]
    (is (= :red (get-in s [:analysis :buildings [5 3] :owner])))
    (is d "the ring closes through the held farm")
    (is (= 9 (count (:tiles d))))
    (is (= {:land 9 :buildings 3 :kills 0} (game/score-parts s :red))
        "the farm on the edge makes the 9 tiles farmland and scores itself")))

(deftest scoring-counts-content
  (let [ring-units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
        ;; 11 x 11 = 121 tiles inside the ring
        land (fn [opts] (:land (game/score-parts (scenario (assoc opts :units ring-units)) :red)))]
    (testing "enclosed land with nothing on it is worth nothing"
      (is (zero? (game/score (scenario {:units ring-units}) :red))))
    (testing "a farm makes the grass around it farmland, 1 a tile"
      (is (= 120 (land {:buildings {[5 5] :farm}})))
      (is (= (+ 120 3) (game/score (scenario {:units ring-units :buildings {[5 5] :farm}}) :red))
          "plus the farm itself"))
    (testing "woods are not grass"
      (is (= 118 (land {:buildings {[5 5] :farm} :woods #{[6 6] [7 7]}}))))
    (testing "a lumber mill makes the woods lumber, 2 a tile, and the grass nothing"
      (is (= 6 (land {:buildings {[5 5] :lumber-mill} :woods #{[5 6] [6 5] [9 9]}}))))
    (testing "a farm and a mill together: farmland and lumber"
      (is (= (+ 116 6) (land {:buildings {[5 5] :lumber-mill [9 9] :farm}
                              :woods #{[5 6] [6 5] [10 10]}}))))
    (testing "a mine gives only itself"
      (is (zero? (land {:buildings {[5 5] :mine}})))
      (is (= 3 (game/score (scenario {:units ring-units :buildings {[5 5] :mine}}) :red))))
    (testing "a second farm adds itself, not more farmland"
      (let [two (scenario {:units ring-units :buildings {[5 5] :farm [9 9] :farm}})]
        (is (= (+ 119 3 3) (game/score two :red)))))))

(deftest eliminated-units-score
  (testing "each enemy unit a player eliminates is worth a point"
    (let [s (scenario {:units {[5 5] :blue [4 5] :red [6 5] :red [5 4] :red [15 15] :blue}})
          s' (:state (game/place s [5 6]))]
      (is (= 1 (:kills (game/score-parts s' :red))))
      (is (zero? (:kills (game/score-parts s' :blue))))))
  (testing "a cut-off counts every unit it kills"
    (let [wall (for [y (range 1 20)] [10 y])
          s (scenario {:units (merge (zipmap wall (repeat :red)) {[3 3] :blue [4 3] :blue [15 15] :blue})
                       :castles {[15 10] :blue}})
          s' (:state (game/place s [10 0]))]
      (is (= 2 (:kills (game/score-parts s' :red))))))
  (testing "the winter freeze kills for nobody"
    (is (= {:land 0 :buildings 0 :kills 0}
           (game/score-parts (scenario {:units {[5 5] :red}}) :blue)))))

(deftest held-buildings-give-buffs-not-points
  (let [s (scenario {:units {[5 5] :red [19 19] :blue} :buildings {[5 6] :farm [12 12] :mine}})]
    (is (= :red (get-in s [:analysis :buildings [5 6] :owner])))
    (is (= {:land 0 :buildings 0 :kills 0} (game/score-parts s :red)) "held from outside: no points")
    (is (= 2 (game/income s :red)) "but its buff works")))

(deftest garrison-defends-a-domain
  (let [units (merge (zipmap (ring 2 14) (repeat :red)) {[8 9] :red [8 15] :blue})
        s (scenario {:units units :buildings {[8 8] :farm} :player :blue})
        d (first (get-in s [:analysis :domains]))]
    (is (= #{[8 9]} (:garrison d)))
    (is (= :garrisoned (:reason (game/place s [5 5]))) "siege 1 does not beat garrison 1")
    (let [s2 (scenario {:units (assoc units [9 15] :blue) :buildings {[8 8] :farm} :player :blue})
          r (game/place s2 [5 5])]
      (is (:ok? r) "siege 2 beats garrison 1")
      (is (not (contains? (controlled (:state r) :red) [6 6])) "the invader spoils the domain"))
    (testing "an unwatched domain still needs someone at its walls"
      (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
                         :buildings {[8 8] :farm} :player :blue})]
        (is (= :garrisoned (:reason (game/place s [5 5]))))))))

(deftest domination-victory-after-round
  (is (= (get-in config [:victory-points 2]) (game/victory-points (scenario {}))))
  (is (= (get-in config [:victory-points 4]) (game/victory-points (scenario {:players 4}))))
  (let [wall (for [x (range 20)] [x 1])
        s (scenario {:units (merge (zipmap wall (repeat :red)) {[0 0] :blue})
                     :buildings {[5 10] :farm}
                     :player :blue})
        s' (game/end-turn (assoc-in s [:board :initial-player] :red))]
    (is (= :red (:winner s')))
    (is (= :domination (:victory s')))))

(deftest elimination-victory
  (let [s (scenario {:units {[3 3] :red} :player :blue})
        s' (game/end-turn (assoc-in s [:board :initial-player] :red))]
    (is (= :red (:winner s')))
    (is (= :elimination (:victory s')))))

(deftest round-limit
  (let [s (-> (scenario {:units {[3 3] :red [3 4] :red [9 9] :blue} :buildings {[3 5] :farm}
                         :player :blue})
              (assoc-in [:board :initial-player] :red)
              (assoc-in [:turn :round] (:max-rounds config))
              (assoc :kills {:red 2}))
        s' (game/end-turn s)]
    (is (= :red (:winner s')))
    (is (= :round-limit (:victory s')))))

;; --- open board, two actions a turn, domain buffs ---------------------------

(deftest the-board-is-open
  (let [s (game/new-game config 42)
        v (view/project s :red)
        blue-start (get-in s [:board :starts :blue])
        blue-unit (board/unit-start (:board s) blue-start)]
    (is (not (contains? s :revealed)) "no fog of war")
    (is (= 400 (count (:terrain v))))
    (is (= :blue (get-in v [:units blue-unit :owner])) "every unit is in view")))

(deftest bad-coordinates-are-refused
  (let [s (scenario {:units {[4 4] :red [15 15] :blue}})]
    (is (= :out-of-bounds (:reason (game/place s nil))))
    (is (= :out-of-bounds (:reason (game/place s [20 3]))))
    (is (= :out-of-bounds (:reason (game/apply-action s [:place "x"]))))))

(deftest a-turn-is-units-only
  (let [s (scenario {:units {[4 4] :red [15 15] :blue}})
        r (game/place s [4 5])]
    (is (:ok? r))
    (is (:turn-ended? r) "the last unit ends the turn")
    (is (= :blue (get-in r [:state :turn :player]))))
  (testing "with two units the turn waits for the second"
    (let [r (game/place (scenario {:units {[4 4] :red [15 15] :blue} :placements 2}) [4 5])]
      (is (false? (:turn-ended? r)))
      (is (= 1 (get-in r [:state :turn :placements-remaining])))))
  (testing "units cannot go on buildings"
    (let [s (scenario {:units {[0 0] :red} :buildings {[3 3] :farm}})]
      (is (= :occupied (:reason (game/place s [3 3])))))))

(deftest there-are-no-walls-or-expansions
  (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                     :buildings {[5 5] :farm}})]
    (is (= :unknown-action (:reason (game/apply-action s [:wall [8 8]]))))
    (is (= :unknown-action (:reason (game/apply-action s [:expand [5 2]]))))))

(deftest buffs-go-to-the-adjacent-majority
  (testing "more units beside a farm than anyone else: it works, in a domain or not"
    (let [s (scenario {:units {[4 5] :red [5 4] :red [6 5] :blue [15 15] :blue}
                       :buildings {[5 5] :farm}})]
      (is (= :red (get-in s [:analysis :buildings [5 5] :owner])))
      (is (= 2 (game/income s :red)))
      (is (= 1 (game/income s :blue)))))
  (testing "a tie gives the buff to nobody"
    (let [s (scenario {:units {[4 5] :red [6 5] :blue [15 15] :blue}
                       :buildings {[5 5] :farm}})]
      (is (nil? (get-in s [:analysis :buildings [5 5] :owner])))
      (is (= 1 (game/income s :red)))
      (is (= 1 (game/income s :blue)))))
  (testing "a farm nobody stands beside gives nothing, even inside a domain"
    (let [s (scenario {:units (merge (zipmap (ring 2 8) (repeat :red)) {[15 15] :blue})
                       :buildings {[5 5] :farm}})]
      (is (= 1 (game/income s :red)))
      (is (contains? (controlled s :red) [5 5]) "it still scores in the domain")))
  (testing "mine and mill arm whoever holds both"
    (let [s (scenario {:units {[1 1] :red [8 1] :red [15 15] :blue}
                       :buildings {[0 1] :mine [9 1] :lumber-mill}})]
      (is (true? (get-in s [:armed :red]))))))

;; --- seasons -----------------------------------------------------------------

(defn- seasonal [rules opts]
  (let [s (scenario opts)]
    (game/settle (assoc-in s [:config :seasons] (merge (get-in s [:config :seasons]) {:rules rules :length 2})))))

(deftest seasons-turn-every-two-rounds
  (let [s (scenario {:units {[0 0] :red [19 19] :blue}})
        at #(game/season (assoc-in (assoc-in s [:config :seasons :length] 2) [:turn :round] %))]
    (is (= [:spring :spring :summer :summer :autumn :autumn :winter :winter :spring]
           (map at (range 1 10))))))

(deftest harvest-season-rules
  ;; red holds a farm, a mine and a mill outright
  (let [opts {:units {[4 5] :red [8 9] :red [12 13] :red [19 19] :blue}
              :buildings {[5 5] :farm [9 9] :mine [13 13] :lumber-mill}}
        at (fn [round] (seasonal :harvest (assoc opts :round round)))]
    (testing "farms feed only at the autumn harvest"
      (is (= 1 (game/income (at 1) :red)))
      (is (= 1 (game/income (at 3) :red)))
      (is (= 2 (game/income (at 5) :red))))
    (testing "two farms bring in two at harvest"
      (let [s (seasonal :harvest (-> opts (assoc :round 5)
                                     (update :units assoc [16 17] :red)
                                     (update :buildings assoc [16 16] :farm)))]
        (is (= 3 (game/income s :red)))))
    (testing "a mill gives firewood in winter"
      (is (= 2 (game/income (at 7) :red))))
    (testing "a mine arms its holder in spring and summer"
      (is (true? (get-in (at 1) [:armed :red])))
      (is (true? (get-in (at 3) [:armed :red])))
      (is (false? (get-in (at 5) [:armed :red])))
      (is (false? (get-in (at 7) [:armed :red]))))))

(deftest old-saves-lose-their-stores
  (is (= :harvest (game/season-rules (game/normalize (assoc-in (scenario {}) [:config :seasons :rules] :both)))))
  (is (= :off (game/season-rules (game/normalize (assoc-in (scenario {}) [:config :seasons :rules] :stores))))))

(deftest seasons-can-be-off
  (let [s (seasonal :off {:units {[4 5] :red [19 19] :blue} :buildings {[5 5] :farm} :round 1})]
    (is (= 2 (game/income s :red)) "a farm feeds all year")))

(deftest season-changes-rearm-at-the-turn
  (let [s (seasonal :harvest {:units {[8 9] :red [19 19] :blue} :buildings {[9 9] :mine}
                              :round 4 :player :blue})]
    (is (true? (get-in s [:armed :red])))
    (is (false? (get-in (game/end-turn s) [:armed :red])) "summer ends: the forge goes cold")))

;; --- winter supply: cut-off groups freeze when winter ends ------------------

(defn- wintry [opts]
  (let [s (seasonal :harvest opts)]
    (game/settle (assoc-in s [:config :seasons :winter-supply] true))))

(def ^:private winter-board
  {:units {[5 5] :red             ; holds a farm alone: no firewood
           [10 9] :red [10 8] :red ; holds the mill: no shelter either
           [15 14] :red            ; beside its castle
           [2 17] :blue}           ; out in the cold
   :buildings {[5 6] :farm [10 10] :lumber-mill}
   :castles {[15 15] :red [3 3] :blue}
   :player :blue})

(deftest winter-freezes-cut-off-groups
  (let [s (wintry (assoc winter-board :round 8))
        after (game/end-turn s)]
    (is (= :winter (game/season s)))
    (is (= :spring (game/season after)))
    (is (= #{[15 14]} (set (keys (:units after))))
        "only groups touching their castle get through; a held mill is no shelter")
    (is (nil? (get-in after [:analysis :buildings [5 6] :owner])) "the farm is free again")))

(deftest winter-freeze-waits-for-the-last-round
  (let [s (wintry (assoc winter-board :round 7))]
    (is (= 5 (count (:units (game/end-turn s)))))))

(deftest winter-supply-can-be-off
  (let [s (game/settle (assoc-in (seasonal :harvest (assoc winter-board :round 8))
                                 [:config :seasons :winter-supply] nil))]
    (is (= 5 (count (:units (game/end-turn s)))))))

(deftest the-trailing-player-opens-the-year
  ;; blue trails (no kills); after the thaw blue moves first
  (let [s (assoc (wintry (assoc winter-board :round 8)) :kills {:red 10})
        after (game/end-turn s)]
    (is (= :blue (get-in after [:turn :player])))
    (is (= :red (get-in (game/end-turn after) [:turn :player])) "then red, in the same round")
    (is (= 9 (get-in (game/end-turn after) [:turn :round])))))

(deftest view-shows-who-will-freeze
  (let [v (view/project (wintry (assoc winter-board :round 8)) :red)]
    (is (true? (:winter-supply? v)))
    (is (= 3 (get-in v [:players :red :cold])))
    (is (= 1 (get-in v [:players :blue :cold])))))

(deftest view-marks-units-in-danger
  (let [s (wintry (assoc winter-board :round 8))
        v (view/project s :red)]
    (is (true? (get-in v [:units [5 5] :cold?])) "the lone farm holder")
    (is (true? (get-in v [:units [2 17] :cold?])) "rival units too")
    (is (true? (get-in v [:units [10 9] :cold?])) "a held mill is no shelter")
    (is (not (get-in v [:units [15 14] :cold?])) "the castle keeps its group warm")
    (is (not-any? :cold? (vals (:units (view/project (assoc-in s [:turn :round] 6) :red))))
        "only in winter")))

(deftest view-shows-building-forces
  (let [s (scenario {:units {[4 5] :red [4 4] :red [6 5] :blue [15 15] :blue}
                     :buildings {[5 5] :farm}})]
    (is (= {:red 2 :blue 1} (get-in (view/project s :blue) [:buildings [5 5] :forces])))))

(deftest view-breaks-down-points
  (let [s (scenario {:units {[5 5] :red [19 19] :blue} :buildings {[5 6] :farm}})]
    (is (= {:land 0 :buildings 0 :kills 0} (get-in (view/project s :blue) [:players :red :parts])))))

(defn- sheltered [mode woods extra]
  (game/settle (-> (wintry (assoc winter-board :round 8))
                   (assoc-in [:config :seasons :woods-shelter] mode)
                   (assoc-in [:board :woods] woods)
                   (update :units merge (into {} (map (fn [[c o]] [c {:owner o}])) extra)))))

(deftest woods-shelter-units-from-the-freeze
  ;; blue [2 17] stands in woods, [2 16] beside it on open land
  (testing "a unit in woods gets through winter; its group outside does not"
    (let [s (sheltered :unit #{[2 17]} {[2 16] :blue})
          after (game/end-turn s)]
      (is (not (contains? (game/cold-units s) [2 17])))
      (is (contains? (:units after) [2 17]))
      (is (not (contains? (:units after) [2 16])))))
  (testing "or one unit in woods keeps its whole group warm"
    (let [after (game/end-turn (sheltered :group #{[2 17]} {[2 16] :blue}))]
      (is (contains? (:units after) [2 17]))
      (is (contains? (:units after) [2 16]))))
  (testing "woods can give no shelter"
    (is (not (contains? (:units (game/end-turn (sheltered :off #{[2 17]} {}))) [2 17])))))

(deftest woods-shelter-groups-by-default
  (is (= :group (game/woods-shelter (scenario {:units {[0 0] :red}}))))
  (is (= :group (:woods-shelter (view/project (scenario {:units {[0 0] :red}}) :red)))))
