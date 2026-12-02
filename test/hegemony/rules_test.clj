(ns hegemony.rules-test
  (:require [clojure.test :refer [deftest is testing]]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.view :as view]))

(def config board/default-config)

(defn- all-coords [b]
  (for [y (range (:height b)) x (range (:width b))] [x y]))

(defn scenario
  "A fresh game on an all-`terrain` board with exactly the given units and
  buildings, everything revealed to both players, red to move."
  [{:keys [units buildings castles walls terrain overrides player placements structures
           tokens wall-tokens round players]
    :or {terrain :field player :red placements 1 structures 1 round 2 players 2}}]
  (let [base (game/new-game (assoc config :players players) 7)
        seats (board/seats-for players)
        b (:board base)
        coords (set (all-coords b))
        terrain-map (merge (zipmap coords (repeat terrain)) overrides)]
    (game/settle
      (assoc base
             :board (assoc b :terrain terrain-map :initial-player :red)
             :units (into {} (map (fn [[c o]] [c {:owner o}])) units)
             :buildings (into {} (map (fn [[c k]] [c {:kind k}])) buildings)
             :castles (or castles {})
             :walls (set walls)
             :revealed (zipmap seats (repeat coords))
             :tokens (or tokens (zipmap seats (repeat 6)))
             :wall-tokens (or wall-tokens (zipmap seats (repeat 6)))
             :turn {:player player :round round :placements-remaining placements
                    :structures-remaining structures}))))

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

(deftest generation-is-fair
  (doseq [seed (range 1 25)]
    (let [b (board/generate-board config seed)]
      (testing (str "seed " seed)
        (is (board/valid-board? b config))
        (is (every? (fn [c] (= (get-in b [:terrain c])
                               (get-in b [:terrain (board/rotate b c)])))
                    (all-coords b))
            "terrain is identical under 180 degree rotation")
        (is (= #{:field :forest :mountain} (set (vals (:terrain b)))))
        (doseq [[_ start] (:starts b)]
          (is (= :field (get-in b [:terrain start])))
          (doseq [kind [:field :forest :mountain]]
            (is (<= (get-in config [:fairness :min-each])
                    (board/terrain-near b start kind (get-in config [:fairness :radius]))))))))))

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
                     :buildings {[1 1] :mine [3 3] :lumber-mill [14 14] :farm}})
        v (view/project s :blue false)]
    (is (= {:armed? true :income 1 :tokens 6} (select-keys (get-in v [:players :red]) [:armed? :income :tokens])))
    (is (= {:armed? false :income 2 :tokens 6} (select-keys (get-in v [:players :blue]) [:armed? :income :tokens])))
    (testing "own building details only for the viewer"
      (is (contains? (get-in v [:players :blue]) :mines))
      (is (not (contains? (get-in v [:players :red]) :mines))))
    (testing "armed enemy units are marked"
      (let [v (view/project s :red false)]
        (is (true? (get-in v [:units [0 0] :armed?])))))))

(deftest new-game-setup
  (let [s (game/new-game config 42)
        b (:board s)
        starts (:starts b)]
    (is (= {(:red starts) :red (:blue starts) :blue} (:castles s)))
    (is (= {(board/unit-start b (:red starts)) {:owner :red}
            (board/unit-start b (:blue starts)) {:owner :blue}} (:units s)))
    (is (= [10 3] (board/unit-start b (:red starts))) "the first unit faces the centre")
    (is (= {:red 6 :blue 6} (:wall-tokens s)))
    (is (= {:red 6 :blue 6} (:tokens s)))
    (is (= 1 (get-in s [:turn :placements-remaining])))
    (is (= 1 (get-in s [:turn :structures-remaining])))
    (testing "with fog, a seat sees only around its own start"
      (let [s (game/new-game (assoc config :fog? true) 42)]
        (is (contains? (get-in s [:revealed :red]) (:red starts)))
        (is (not (contains? (get-in s [:revealed :red]) (:blue starts))))))))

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

(deftest controlled-building-is-a-supply-liberty
  (testing "a unit beside its own controlled farm survives being surrounded"
    (let [s (scenario {:units {[5 5] :blue [5 7] :blue [4 5] :red [5 4] :red [6 5] :red}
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
          s (scenario {:units (merge (zipmap walls (repeat :red)) {[5 5] :blue [4 4] :blue})})
          r (game/place s [5 3])]
      (is (:ok? r))
      (is (= #{[5 5] [4 4]} (:captured r)))
      (is (nil? (get-in r [:state :units [5 5]])))
      (is (nil? (get-in r [:state :analysis :control [5 5]]))
          "an empty pocket without a structure scores nothing")))
  (testing "the board edge closes a ring too"
    (let [s (scenario {:units {[0 0] :blue [2 0] :red [2 1] :red [1 2] :red}})
          r (game/place s [0 2])]
      (is (= #{[0 0]} (:captured r)))))
  (testing "a ring around more than the open-region limit does not capture"
    (let [walls (disj (ring 2 10) [6 2])
          s (scenario {:units (merge (zipmap walls (repeat :red)) {[6 6] :blue})})
          r (game/place s [6 2])]
      (is (:ok? r))
      (is (empty? (:captured r)))
      (is (= :blue (get-in r [:state :units [6 6] :owner]))))))

(deftest placing-inside-an-enemy-enclosure-is-refused
  (let [s (scenario {:units (zipmap (ring 3 7) (repeat :red)) :player :blue})
        r (game/place s [5 5])]
    (is (not (:ok? r)))
    (is (= :suicide (:reason r)))))

(deftest losing-a-building-liberty-elsewhere-captures
  (testing "a group living only off its farm dies when the farm is contested
            by a unit that does not touch the group"
    (let [s (scenario {:units {[0 0] :blue [0 1] :red} :buildings {[1 0] :farm}})
          r (game/place s [2 0])]
      (is (= :blue (get-in s [:analysis :buildings [1 0] :owner])))
      (is (:ok? r))
      (is (= #{[0 0]} (:captured r)))
      (is (nil? (get-in r [:state :units [0 0]]))))))

;; --- buildings -------------------------------------------------------------

(deftest build-requires-revealed-terrain-and-tokens
  (let [s (scenario {:units {[0 0] :red} :overrides {[3 3] :mountain [4 4] :forest} :placements 2})]
    (testing "kind follows terrain"
      (let [r (game/build s [3 3])]
        (is (:ok? r))
        (is (= :mine (get-in r [:state :buildings [3 3] :kind])))
        (is (= :red (get-in r [:state :buildings [3 3] :builder])))
        (is (= 5 (get-in r [:state :tokens :red])))))
    (is (= :lumber-mill (get-in (game/build s [4 4]) [:state :buildings [4 4] :kind])))
    (is (= :farm (get-in (game/build s [8 8]) [:state :buildings [8 8] :kind])))
    (testing "hidden tile refused"
      (let [s' (update-in s [:revealed :red] disj [3 3])]
        (is (= :hidden (:reason (game/build s' [3 3]))))))
    (testing "no tokens"
      (is (= :no-tokens (:reason (game/build (assoc-in s [:tokens :red] 0) [3 3])))))
    (testing "occupied"
      (is (= :occupied (:reason (game/build s [0 0]))))
      (is (= :occupied (:reason (game/build (:state (game/build (assoc-in s [:turn :structures-remaining] 2) [3 3])) [3 3])))))
    (testing "units cannot be placed on buildings"
      (let [s' (scenario {:units {[0 0] :red} :buildings {[3 3] :farm} :placements 2})]
        (is (= :occupied (:reason (game/place s' [3 3]))))))))

(deftest building-control-by-correlation-of-forces
  ;; far-off units of both colours keep the open board contested
  (let [ctl (fn [units] (get-in (scenario {:units (merge {[19 0] :red [19 19] :blue} units)
                                           :buildings {[5 5] :farm}})
                                [:analysis :buildings [5 5] :owner]))]
    (is (nil? (ctl {})))
    (is (= :red (ctl {[4 5] :red})))
    (is (= :blue (ctl {[4 5] :red [6 5] :blue [5 4] :blue})))
    (is (nil? (ctl {[4 5] :red [6 5] :blue})) "equal force: nobody")
    (is (nil? (ctl {[4 4] :red})) "diagonal does not count")))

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
                     :buildings {[5 5] :farm} :player :blue :structures 0})
        s' (:state (game/place s [15 14]))]
    (is (= :red (get-in s' [:turn :player])))
    (is (= 2 (get-in s' [:turn :placements-remaining])) "1 base + 1 for holding a farm"))
  (testing "farms do not stack"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[15 15] :blue})
                       :buildings {[5 5] :farm [4 4] :farm} :player :blue})]
      (is (= 2 (game/controlled-buildings s :red :farm)))
      (is (= 2 (game/income s :red))))))

(deftest placement-reveals-neighbourhood
  (let [s (game/new-game (assoc config :fog? true) 42)
        player (get-in s [:turn :player])
        target [0 6]
        r (game/place s target)]
    (is (:ok? r))
    (is (every? (get-in r [:state :revealed player]) [[0 5] [1 6] [1 7] [0 7]]))))

;; --- territory -------------------------------------------------------------

(defn- controlled [s player]
  (set (keep (fn [[c o]] (when (= player o) c)) (get-in s [:analysis :control]))))

(deftest territory-comes-from-domains
  (testing "open land and units without a structure score nothing"
    (let [s (scenario {:units {[6 6] :red [6 7] :red [12 12] :blue}})]
      (is (empty? (controlled s :red)))
      (is (zero? (game/controlled-count s :red)))))
  (testing "an enclosed area without a structure scores nothing"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})})]
      (is (empty? (controlled s :red)))))
  (testing "an enclosed area holding a structure is a domain: interior and walls"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                       :buildings {[5 5] :farm}})
          interior (set (for [x (range 4 7) y (range 4 7)] [x y]))]
      (is (= (into interior (ring 3 7)) (controlled s :red)))
      (is (= :red (get-in s [:analysis :buildings [5 5] :owner]))
          "the domain owner holds the structure even with no unit beside it")
      (is (= 2 (game/income s :red)))))
  (testing "size does not matter"
    (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
                       :buildings {[8 8] :mine}})]
      (is (= (* 13 13) (game/controlled-count s :red)))))
  (testing "the board edge closes a domain"
    (let [wall (for [x (range 0 6)] [x 5])
          wall (concat wall (for [y (range 0 5)] [5 y]))
          s (scenario {:units (merge (zipmap wall (repeat :red)) {[19 19] :blue})
                       :buildings {[1 1] :farm}})]
      (is (= 36 (game/controlled-count s :red)))))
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
      (is (= 400 (game/controlled-count s :red))))))

(deftest board-has-quarter-turn-symmetry
  (doseq [seed [1 2 3]]
    (let [b (board/generate-board (assoc config :players 4) seed)]
      (is (every? (fn [c] (= (get-in b [:terrain c])
                             (get-in b [:terrain (board/rotate-quarter b c)])))
                  (all-coords b)))
      (is (= 4 (count (:starts b)))))))

(deftest four-player-turn-order
  (let [s (game/new-game (assoc config :players 4) 4)
        seen (map #(get-in % [:turn]) (take 5 (iterate game/end-turn s)))]
    (is (= [:red :green :blue :yellow] (:players s)))
    (is (= 4 (count (:castles s))))
    (is (= [:red :green :blue :yellow :red] (map :player seen)))
    (is (= [1 2 2 2 1] (map :placements-remaining seen)) "komi for every later seat")
    (is (= [1 1 1 1 2] (map :round seen)))))

(deftest seats-without-units-drop-out-at-round-end
  (let [s (scenario {:players 3 :units {[3 3] :red [9 9] :blue}
                     :castles {[0 10] :green} :player :blue})
        s' (game/end-turn s)]
    (is (= #{:green} (:out s')))
    (is (nil? (:winner s')))
    (is (= :red (get-in s' [:turn :player])))
    (testing "the ruined castle no longer blocks anyone's domain"
      (let [s (scenario {:players 3 :units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
                         :castles {[8 8] :green} :player :blue})]
        (is (= :foreign-castle (:reason (first (filter #(and (= :red (:player %)) (contains? (:tiles %) [8 8]))
                                                        (get-in s [:analysis :regions]))))))
        (is (contains? (controlled (game/end-turn s) :red) [8 8]))))))

;; --- Domaine mechanics -------------------------------------------------------

(deftest castles-anchor-domains
  (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                     :castles {[5 5] :red}})]
    (is (contains? (controlled s :red) [4 4]))
    (is (= (+ 9 16 5) (game/score s :red)) "9 tiles, 16 walls, castle 5"))
  (testing "a rival's castle inside keeps it from being a domain"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                       :castles {[5 5] :blue}})]
      (is (empty? (controlled s :red))))))

(deftest scoring-counts-content
  (let [ring-units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
        one (scenario {:units ring-units :buildings {[5 5] :farm}})
        two (scenario {:units ring-units :buildings {[5 5] :farm [9 9] :farm}})
        forest (scenario {:units ring-units :buildings {[5 5] :farm} :overrides {[6 6] :forest}})]
    (is (= (+ 121 48 3) (game/score one :red)))
    (is (= (+ 121 48 3 3 5) (game/score two :red)) "a second farm is a monopoly")
    (is (= #{:farm} (game/monopolies two :red)))
    (is (= (inc (game/score one :red)) (game/score forest :red)) "forests are worth 2")))

(deftest walls-are-neutral
  (testing "a wall can complete someone else's domain"
    (let [s (scenario {:units (merge (zipmap (disj (ring 3 7) [5 3]) (repeat :red)) {[19 19] :blue})
                       :buildings {[5 5] :farm} :player :blue})
          r (game/wall s [5 3])]
      (is (:ok? r))
      (is (empty? (controlled s :red)))
      (is (contains? (controlled (:state r) :red) [5 5]))
      (is (= 5 (get-in r [:state :wall-tokens :blue])))))
  (testing "walls give no liberty"
    (let [s (scenario {:units {[0 0] :blue [1 0] :red [19 19] :blue}})
          r (game/wall s [0 1])]
      (is (= #{[0 0]} (:captured r)))))
  (testing "no walls inside a domain"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                       :buildings {[5 5] :farm}})]
      (is (= :in-domain (:reason (game/wall s [4 4]))))))
  (testing "walls run out"
    (let [s (assoc-in (scenario {:units {[0 0] :red [19 19] :blue}}) [:wall-tokens :red] 0)]
      (is (= :no-walls (:reason (game/wall s [5 5])))))))

(deftest garrison-defends-a-domain
  (let [units (merge (zipmap (ring 2 14) (repeat :red)) {[8 9] :red [8 15] :blue})
        s (scenario {:units units :buildings {[8 8] :farm} :player :blue})
        d (first (get-in s [:analysis :domains]))]
    (is (= #{[8 9]} (:garrison d)))
    (is (= :garrisoned (:reason (game/place s [5 5]))) "siege 1 does not beat garrison 1")
    (is (= :garrisoned (:reason (game/build s [5 5]))))
    (let [s2 (scenario {:units (assoc units [9 15] :blue) :buildings {[8 8] :farm} :player :blue})
          r (game/place s2 [5 5])]
      (is (:ok? r) "siege 2 beats garrison 1")
      (is (not (contains? (controlled (:state r) :red) [6 6])) "the invader spoils the domain"))
    (testing "an unwatched domain still needs someone at its walls"
      (let [s (scenario {:units (merge (zipmap (ring 2 14) (repeat :red)) {[19 19] :blue})
                         :buildings {[8 8] :farm} :player :blue})]
        (is (= :garrisoned (:reason (game/place s [5 5]))))))))

(deftest expand-moves-a-wall-outward
  (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[19 19] :blue})
                     :buildings {[5 5] :farm}})
        r (game/expand s [5 2])]
    (is (:ok? r))
    (is (= [5 3] (:from r)))
    (is (= :red (get-in r [:state :units [5 2] :owner])))
    (is (nil? (get-in r [:state :units [5 3]])))
    (is (= (inc (game/score s :red)) (game/score (:state r) :red)))
    (testing "a move that opens the domain is refused"
      (is (= :no-growth (:reason (game/expand s [2 3])))))
    (testing "only beside a domain"
      (is (= :no-growth (:reason (game/expand s [12 12])))))))

(deftest domination-victory-after-round
  (is (= 120 (game/victory-points (scenario {}))))
  (is (= 72 (game/victory-points (scenario {:players 4}))))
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
              (assoc-in [:turn :round] (:max-rounds config)))
        s' (game/end-turn s)]
    (is (= :red (:winner s')))
    (is (= :round-limit (:victory s')))))

;; --- fog -------------------------------------------------------------------

(deftest view-hides-unrevealed
  (let [s (game/new-game (assoc config :fog? true) 42)
        v (view/project s :red false)
        blue-start (get-in s [:board :starts :blue])]
    (is (nil? (get-in v [:units blue-start])))
    (is (nil? (get-in v [:terrain blue-start])))
    (is (= (get-in s [:board :terrain (get-in s [:board :starts :red])])
           (get-in v [:terrain (get-in s [:board :starts :red])])))))


;; --- open board, two actions a turn, domain buffs ---------------------------

(deftest the-board-is-open
  (let [s (game/new-game config 42)]
    (is (= 400 (count (get-in s [:revealed :red]))))
    (is (= 400 (count (get-in s [:revealed :blue])))))
  (testing "fog of war stays available as an option"
    (let [s (game/new-game (assoc config :fog? true) 42)]
      (is (< (count (get-in s [:revealed :red])) 40)))))

(deftest a-turn-is-one-unit-and-one-structure
  (let [s (scenario {:units {[4 4] :red [15 15] :blue}})
        r1 (game/place s [4 5])]
    (is (:ok? r1))
    (is (false? (:turn-ended? r1)) "the structure action is still open")
    (is (= :red (get-in r1 [:state :turn :player])))
    (testing "a second unit is refused"
      (is (= :no-placements (:reason (game/place (:state r1) [4 6])))))
    (let [r2 (game/build (:state r1) [3 3])]
      (is (:ok? r2))
      (is (:turn-ended? r2))
      (is (= :blue (get-in r2 [:state :turn :player])))))
  (testing "either order; one structure only"
    (let [r1 (game/wall (scenario {:units {[4 4] :red [15 15] :blue}}) [8 8])]
      (is (:ok? r1))
      (is (false? (:turn-ended? r1)))
      (is (= :no-structure-action (:reason (game/build (:state r1) [3 3]))))
      (is (:turn-ended? (game/place (:state r1) [4 5])))))
  (testing "with no buildings or walls left, the unit ends the turn"
    (let [s (scenario {:units {[4 4] :red [15 15] :blue}
                       :tokens {:red 0 :blue 6} :wall-tokens {:red 0 :blue 6}})]
      (is (:turn-ended? (game/place s [4 5])))))
  (testing "a new turn opens both slots"
    (let [s' (game/end-turn (scenario {:units {[4 4] :red [15 15] :blue}}))]
      (is (= 1 (get-in s' [:turn :structures-remaining]))))))

(deftest buffs-need-a-domain
  (testing "a farm outside any domain gives no extra unit"
    (let [s (scenario {:units {[4 5] :red [5 4] :red [15 15] :blue}
                       :buildings {[5 5] :farm}})]
      (is (= :red (get-in s [:analysis :buildings [5 5] :owner])) "held by force")
      (is (= 1 (game/income s :red)))))
  (testing "a farm inside the player's domain does"
    (let [s (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[15 15] :blue})
                       :buildings {[5 5] :farm}})]
      (is (= 2 (game/income s :red)))))
  (testing "mine and mill arm only from inside a domain"
    (let [outside (scenario {:units {[1 1] :red [8 1] :red [15 15] :blue}
                             :buildings {[0 1] :mine [9 1] :lumber-mill}})
          inside (scenario {:units (merge (zipmap (ring 3 7) (repeat :red)) {[15 15] :blue})
                            :buildings {[4 4] :mine [6 6] :lumber-mill}})]
      (is (false? (get-in outside [:armed :red])))
      (is (true? (get-in inside [:armed :red]))))))
