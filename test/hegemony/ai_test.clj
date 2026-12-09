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
  ;; a time limit no test reaches, so the playout count alone decides and a
  ;; busy machine cannot change the answer
  (search/run state (merge {:seed 3 :max-iterations 60 :max-time-ms 600000} opts)))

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
    (is (contains? #{[3 4] [4 3] [4 5] [3 5] [5 3] [5 5]} (second top)) "takes the farm from the tie")))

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
    (is (= (+ 24 3) (get (shape/closers s :red) [6 3])) "24 farmland and the farm")
    (is (nil? (get (shape/closers s :blue) [6 3])))
    (testing "a one-tile gap counts as nearly closed"
      (is (contains? (shape/gaps s :red) [6 3]))
      (is (= 27.0 (shape/potential s :red))))))

(deftest closers-value-what-the-land-holds
  (let [walls (zipmap (disj (ring 3 9) [6 3]) (repeat :red))
        gain (fn [opts] (get (shape/closers (scenario (merge {:units (assoc walls [15 15] :blue)} opts)) :red) [6 3]))]
    (is (= 3 (gain {:buildings {[6 6] :mine}})) "a mine only gives itself")
    (is (= (+ 3 4) (gain {:buildings {[6 6] :lumber-mill} :woods #{[6 5] [6 7]}})) "two woods of lumber")
    (is (nil? (gain {})) "bare land is worth nothing")))

(deftest search-seals-a-domain
  (let [s (scenario {:units (merge (zipmap (disj (ring 3 9) [6 3]) (repeat :red))
                                   {[15 15] :blue [15 16] :blue})
                     :buildings {[6 6] :farm}})
        result (think s :red)
        after (:state (game/apply-action s (:action result)))]
    ;; sealing from one step outside also closes it, one tile larger
    (is (contains? #{[:place [6 2]] [:place [6 3]]} (:action result)))
    (is (<= 27 (game/score after :red)))))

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

;; --- enclosure: groups die when one rival cuts them off from their castle ---

(def ^:private pocket-castles {[17 17] :red [12 17] :blue})

(def ^:private pocket-wall
  "Blue walls off the 5x5 corner, leaving one gap at [5 2]."
  (merge (zipmap (concat (for [y (range 0 6) :when (not= y 2)] [5 y])
                         (for [x (range 0 5)] [x 5]))
                 (repeat :blue))
         {[2 2] :red [2 3] :red [15 15] :red [12 18] :blue}))

(deftest shape-finds-the-killing-tile
  (let [s (scenario {:castles pocket-castles :units pocket-wall :player :blue})]
    (is (contains? (shape/kill-tiles s :blue) [5 2]) "blue seals the pocket")
    (is (= 2 (get (shape/kill-tiles s :blue) [5 2])) "worth the two units inside")
    (is (empty? (shape/kill-tiles s :red)) "red has nothing to kill")))

(deftest policy-seals-a-pocket
  (let [s (scenario {:castles pocket-castles :units pocket-wall :player :blue})]
    (is (= [:place [5 2]] (:action (first (policy/candidate-actions s)))))
    (is (= [:place [5 2]] (:action (think s :blue))))))

(deftest value-fears-weak-groups
  (let [free (scenario {:castles pocket-castles :units {[2 2] :red [2 3] :red [12 18] :blue [13 18] :blue}})
        pocketed (scenario {:castles pocket-castles :units pocket-wall})]
    (is (> (:score-mean (policy/evaluate free :red))
           (:score-mean (policy/evaluate (assoc-in pocketed [:units] (:units pocketed)) :red))))
    (is (< (:score-mean (policy/evaluate pocketed :red))
           (:score-mean (policy/evaluate (update pocketed :units dissoc [3 5] [4 5]) :red)))
        "a looser wall is less bad")))

;; --- cut-offs and castles ---------------------------------------------------

(def ^:private split-board
  "A red wall down column 10 with a gap at [10 0]; blue's castle is east,
  two blue units west."
  {:units (merge (zipmap (for [y (range 1 20)] [10 y]) (repeat :red))
                 {[3 3] :blue [4 3] :blue [15 15] :blue})
   :castles {[15 10] :blue [2 17] :red}})

(deftest shape-finds-a-cut-of-any-size
  (let [s (scenario split-board)]
    (is (= 2 (get (shape/kill-tiles s :red) [10 0])) "closing the wall cuts off both")
    (is (#{[:place [10 0]] [:place [11 0]] [:place [9 0]]} (:action (first (policy/candidate-actions s))))
        "the gap, or a diagonal step that closes it the same")))

(deftest search-takes-a-castle
  (let [s (scenario {:units {[1 0] :red [8 8] :red [12 12] :blue [13 12] :blue}
                     :castles {[0 0] :blue [19 19] :red}})]
    (is (= [:place [0 1]] (:action (first (policy/candidate-actions s)))))
    (is (= [:place [0 1]] (:action (think s :red))))))

(deftest search-saves-its-castle
  (let [s (scenario {:units {[1 0] :red [8 8] :red [12 12] :blue [13 12] :blue}
                     :castles {[0 0] :blue [19 19] :red} :player :blue})]
    (is (#{[:place [0 1]]} (:action (think s :blue))) "extend from the castle's last side")))

(deftest shape-measures-territory
  (let [s (scenario (update split-board :units dissoc [3 3] [4 3]))]
    (is (= 199 (get (shape/severed-at s :red) [10 0])) "the west half, less red's castle")
    (is (= 380 (shape/living-space s :blue)) "all but red's wall and castle")
    (let [closed (scenario (update split-board :units #(-> % (dissoc [3 3] [4 3]) (assoc [10 0] :red))))]
      (is (= 180 (shape/living-space closed :blue)) "only the east half"))
    (testing "influence splits a mirrored position evenly"
      (let [m (scenario {:units {[5 5] :red [14 14] :blue}})
            inf (shape/influence m)]
        (is (= (:red inf) (:blue inf)))
        (is (pos? (:red inf)))))))

(deftest policy-walls-off-land
  (let [s (scenario (update split-board :units dissoc [3 3] [4 3]))]
    (is (#{[:place [10 0]] [:place [11 0]] [:place [9 0]]} (:action (first (policy/candidate-actions s))))
        "closing the wall takes half the board from blue")))

(deftest mirrored-positions-score-the-same
  ;; red and blue facing the same position turned half round must see the
  ;; same scores; a castle joining a group once dropped that group for one
  ;; colour only, depending on set order
  (let [rot (fn [[x y]] [(- 19 x) (- 19 y)])
        castles {[10 2] :red [9 17] :blue}
        units {[10 3] :red [8 4] :red [9 16] :blue [11 15] :blue [12 16] :blue}
        flip (fn [m f] (into {} (map (fn [[c o]] [(rot c) (f o)])) m))
        swap {:red :blue :blue :red}
        a (scenario {:units units :castles castles :buildings {[11 16] :mine [8 3] :mine}
                     :player :blue})
        b (scenario {:units (flip units swap) :castles (flip castles swap)
                     :buildings {[8 3] :mine [11 16] :mine} :player :red})
        scores (fn [s] (into {} (map (juxt (comp second :action) :score)) (policy/candidate-actions s)))
        sa (scores a)
        sb (scores b)]
    (is (= (count sa) (count sb)))
    (doseq [[c v] sa :when c]
      (is (= v (get sb (rot c))) (pr-str c)))))

(defn- half-wall
  "A red wall across row 10 with gaps at the given columns; red's castle
  and a farm on its side, blue's castle and a unit on the other."
  [gaps]
  {:units (merge (zipmap (for [x (range 20) :when (not (contains? (set gaps) x))] [x 10]) (repeat :red))
                 {[9 16] :blue [10 16] :blue})
   :castles {[10 2] :red [9 17] :blue}
   :buildings {[5 5] :farm [14 14] :farm}
   :player :blue})

(deftest wall-plan-counts-what-is-left
  (let [s (scenario (half-wall [4]))]
    (is (= 1 (:cost (shape/wall-plan s :red :blue))) "one unit closes red's wall")
    (is (= #{[4 9] [4 10] [4 11]} (set (:path (shape/wall-plan s :red :blue))))
        "in the gap or a diagonal step beside it")
    (is (= 20 (:cost (shape/wall-plan s :blue :red))) "blue has a whole row to build")))

;; --- pockets ---------------------------------------------------------------

(defn- diamond
  "Tiles at Manhattan distance r + 1 from `c`, on the board: the ring
  that walls in everything within r, corners joined."
  [[cx cy] r]
  (for [dx (range -9 10) dy (range -9 10)
        :when (= (inc r) (+ (Math/abs dx) (Math/abs dy)))
        :let [x (+ cx dx) y (+ cy dy)]
        :when (and (< -1 x 20) (< -1 y 20))]
    [x y]))

(defn- ring-scenario [mine r missing & [kind]]
  (scenario {:units (merge (zipmap (remove (set missing) (diamond mine r)) (repeat :red))
                           {[10 14] :blue [11 14] :blue [9 14] :blue})
             :castles {[10 1] :red [10 18] :blue}
             :buildings {mine (or kind :mine)}
             :player :blue}))

(deftest pockets-count-the-units-a-wall-still-needs
  (let [pk (fn [s] (first (filter #(= [10 9] (:target %)) (shape/pockets s :red))))]
    (is (= 1 (:cost (pk (ring-scenario [10 9] 2 [[10 12]])))))
    (is (= #{[10 12]} (:cut (pk (ring-scenario [10 9] 2 [[10 12]])))))
    (is (= 2 (:cost (pk (ring-scenario [10 9] 2 [[10 12] [7 9]])))))
    (is (= 3 (:value (pk (ring-scenario [10 9] 2 [[10 12]])))) "a mine only scores itself")))

(deftest a-one-tile-gap-in-a-corner-wall-cannot-be-plugged
  ;; red closes one tile further in, diagonally, around any unit in the gap
  (let [s (ring-scenario [10 9] 2 [[10 12]])
        pk (first (filter #(= [10 9] (:target %)) (shape/pockets s :red)))]
    (is (every? #(= 1 %) (vals (shape/block-costs s :red pk [[10 12] [10 13] [9 12] [11 12]] 4))))))

(deftest blue-delays-a-domain-while-it-can
  ;; red's ring round a farm has a wide mouth: a blue unit in it makes
  ;; red build further round (a lone mine's 3 points aren't worth it)
  (let [s (ring-scenario [10 9] 2 [[9 11] [10 12] [11 11]] :farm)
        pk (first (filter #(= [10 9] (:target %)) (shape/pockets s :red)))
        top (second (:action (first (policy/candidate-actions s))))]
    (is (<= 2 (:cost pk) 3))
    (is (> (get (shape/block-costs s :red pk [top] 4) top) (:cost pk)) (pr-str top (:cost pk)))))

;; --- buildings: hold what you have ---------------------------------------

(deftest policy-defends-a-narrow-lead
  ;; red holds the farm 1-0; blue sits one step from tying it
  (let [s (scenario {:castles pocket-castles :units {[4 5] :red [7 6] :blue [15 15] :red [16 2] :blue}
                     :buildings {[5 5] :farm}})
        top3 (set (map :action (take 3 (policy/candidate-actions s))))]
    (is (= :red (get-in s [:analysis :buildings [5 5] :owner])))
    (is (some #{[:place [6 5]] [:place [5 6]] [:place [5 4]] [:place [6 6]] [:place [6 4]] [:place [4 6]] [:place [4 4]]} top3)
        (pr-str top3))))

(deftest policy-stays-out-of-a-trap
  ;; a farm inside blue's nearly closed pocket: grabbing it from inside dies
  ;; to [5 2]; taking it from the gap itself is safe
  (let [s (scenario {:castles pocket-castles :units (merge (dissoc pocket-wall [2 2] [2 3]) {[9 9] :red [9 10] :red})
                     :buildings {[4 2] :farm}})
        inside #{[4 1] [4 3] [3 2]}
        top (:action (first (policy/candidate-actions s)))]
    (is (not (inside (second top))) (pr-str top))
    (is (not (inside (second (:action (think s :red))))))))

(deftest value-sees-a-group-one-move-from-death
  (let [base (scenario {:castles pocket-castles :units pocket-wall :player :blue})
        ;; plugging the gap would not do: blue answers at [6 2]
        safe (scenario {:castles pocket-castles :units (merge (dissoc pocket-wall [2 2] [2 3]) {[12 8] :red [12 9] :red})
                        :player :blue})]
    (is (contains? (shape/kill-tiles (scenario {:castles pocket-castles :units (assoc pocket-wall [5 2] :red) :player :blue}) :blue)
                   [6 2]))
    (is (< (:score-mean (policy/evaluate base :red))
           (- (:score-mean (policy/evaluate safe :red)) 0.05))
        "blue to move can kill: that is a big minus for red")))

(deftest search-skips-refused-moves
  ;; [0 0] is suicide for red; even ranked first it must not be chosen
  (let [s (scenario {:units {[1 0] :blue [0 1] :blue [1 1] :blue [10 10] :red}})
        stub (fn [_ & _] [{:action [:place [0 0]] :prior 0.9 :score 50.0}
                          {:action [:place [10 11]] :prior 0.1 :score 1.0}
                          {:action [:end-turn] :prior 0.0 :score -100.0}])]
    (is (= :suicide (:reason (game/place s [0 0]))))
    (with-redefs [policy/candidate-actions stub]
      (let [r (search/run s {:seed 3 :max-iterations 40})]
        (is (= [:place [10 11]] (:action r)))
        (is (< 1 (:visits r)))))))

(deftest policy-denies-a-rival-building
  ;; blue holds the farm 1-0; one red unit beside it ties it: blue loses the farm
  (let [s (scenario {:units {[5 4] :blue [9 9] :red [9 10] :red [16 16] :blue}
                     :buildings {[5 5] :farm}})
        scores (into {} (map (juxt :action :score)) (policy/candidate-actions s))
        deny (apply max (keep #(scores [:place %]) [[4 5] [6 5] [5 6]]))
        idle (scores [:place [9 11]])]
    (is (= :blue (get-in s [:analysis :buildings [5 5] :owner])))
    (is (some? deny) "denying moves are candidates")
    (is (or (nil? idle) (> deny idle)) "denying the farm beats an idle extension")))

(deftest ties-break-the-same-way-for-both-sides
  ;; a position symmetric under a half turn with colours swapped: blue's
  ;; choices must mirror red's
  (let [units {[5 5] :red [5 6] :red [14 14] :blue [14 13] :blue}
        buildings {[8 8] :farm [11 11] :farm [3 10] :mine [16 9] :mine}
        rot (fn [[x y]] [(- 19 x) (- 19 y)])
        red (scenario {:units units :buildings buildings})
        blue (scenario {:units units :buildings buildings :player :blue})
        moves (fn [s] (map (comp second :action) (butlast (policy/candidate-actions s))))]
    (is (= (map rot (moves red)) (moves blue)))
    (is (= (rot (second (:action (think red :red)))) (second (:action (think blue :blue)))))))

;; --- winter supply ----------------------------------------------------------

(defn- wintry [opts]
  (let [s (scenario opts)]
    (game/settle (update-in s [:config :seasons] merge {:rules :both :length 2
                                                        :winter-supply true}))))

(deftest cold-units-are-the-ones-winter-would-take
  (let [s (wintry {:units {[5 5] :red [10 9] :red [12 12] :blue} :buildings {[5 6] :farm [10 10] :lumber-mill}
                   :castles {[15 15] :red [3 3] :blue} :round 7})]
    (is (= #{[5 5] [10 9] [12 12]} (game/cold-units s)) "a held mill is no shelter")
    (is (empty? (game/cold-units (assoc-in s [:config :seasons :winter-supply] nil))))))

(deftest ai-brings-a-cold-group-in-before-the-thaw
  ;; red's pair at [10 7]-[11 7] is one step from the castle's group at [10 9]
  (let [s (wintry {:units {[10 9] :red [10 7] :red [11 7] :red [16 16] :blue [16 15] :blue}
                   :castles {[10 10] :red [17 17] :blue}
                   :round 8})
        top (:action (first (policy/candidate-actions s)))]
    (is (= [:place [10 8]] top))
    (is (> (:score-mean (policy/evaluate (:state (game/place s [10 8])) :red))
           (:score-mean (policy/evaluate (:state (game/place s [5 5])) :red))))))

(deftest ai-shelters-a-cold-group-in-the-woods
  ;; red's pair at [10 7]-[11 7] is cut off; woods lie beside it at [12 7]
  (let [s (-> (wintry {:units {[10 7] :red [11 7] :red [16 16] :blue [16 15] :blue}
                       :castles {[2 2] :red [17 17] :blue} :round 8})
              (assoc-in [:config :seasons :woods-shelter] :group)
              (assoc-in [:board :woods] #{[12 7]})
              game/settle)]
    (is (= [:place [12 7]] (:action (first (policy/candidate-actions s)))))))

(deftest ties-in-one-rotation-orbit-break-the-same-way
  ;; [17 19] and [19 2] share a rotation orbit: the tie key must still tell
  ;; them apart, and in each seat's own frame
  (let [units {[5 5] :red [14 14] :blue}
        castles {[10 2] :red [9 17] :blue}
        rot (fn [[x y]] [(- 19 x) (- 19 y)])
        red (#'policy/tie-key-fn (scenario {:units units :castles castles}))
        blue (#'policy/tie-key-fn (scenario {:units units :castles castles :player :blue}))
        orbit [[17 19] [0 17] [2 0] [19 2]]]
    (is (= 4 (count (set (map red orbit)))) "no two orbit tiles tie")
    (is (every? #(= (red %) (blue (rot %))) orbit))))

(deftest ai-joins-a-group-to-take-a-building
  ;; blue holds the farm 2-1; red's pair at [2 5]-[2 6] sits one tile from
  ;; red's unit beside the farm: [3 5] joins them, 3 against 2
  (let [s (scenario {:units {[4 5] :red [2 5] :red [2 6] :red [5 4] :blue [6 5] :blue
                             [15 15] :blue [16 16] :red}
                     :buildings {[5 5] :farm}})
        top3 (set (map :action (take 3 (policy/candidate-actions s))))]
    (is (= :blue (get-in s [:analysis :buildings [5 5] :owner])))
    (is (:ok? (game/place s [3 5])))
    (is (= :red (get-in (:state (game/place s [3 5])) [:analysis :buildings [5 5] :owner])))
    (is (contains? top3 [:place [3 5]]) (pr-str top3))))
