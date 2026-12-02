(ns hegemony.ai.policy
  "Hand-written stand-in for KataGo's policy and value networks.

  The policy scores candidate actions from local shape: captures, saving
  groups in atari, sealing domains (shape/closers), closing gaps in wall
  lines, garrisoning threatened domains, invading weak ones, placing
  structures in pockets, neutral walls and expansions. The value head
  scores a position from points, nearly enclosed land (shape/potential),
  income, armament, units and liberties, against the strongest rival."
  (:require [hegemony.ai.shape :as shape]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.random :as random]
            [hegemony.rules.regions :as regions]))

(def ^:private kind-weight {:farm 9.0 :mine 6.0 :lumber-mill 6.0})

(defn- group-info
  "[{:owner :group :liberties}] for every group on the board."
  [state]
  (let [supply? (game/supply-fn state)
        units (:units state)]
    (mapv (fn [g] {:owner (get-in units [(first g) :owner])
                   :group g
                   :liberties (placement/liberties (:board state) units supply? g)})
          (placement/all-groups units))))

(defn- free? [state c]
  (not (or (contains? (:units state) c) (contains? (:buildings state) c)
           (contains? (:castles state) c) (contains? (or (:walls state) #{}) c))))

(defn- building-need
  "Value of adding `player` force next to the building at `coord`."
  [state player coord]
  (let [{:keys [forces owner domain?]} (get-in state [:analysis :buildings coord])
        kind (get-in state [:buildings coord :kind])
        mine (get forces player 0)
        theirs (reduce max 0 (vals (dissoc forces player)))
        s (game/strength state player)
        weight (kind-weight kind)
        pairs? (and (#{:mine :lumber-mill} kind)
                    (not (get-in state [:armed player])))]
    (cond
      domain? 0.0
      (= owner player) (if (= mine theirs) 0.0 (* 0.15 weight))
      (> (+ mine s) theirs) (* (if pairs? 1.6 1.2) weight)
      :else (* 0.3 weight))))

(defn- shape-of
  "Per-player geometry used by several candidate kinds."
  [state player]
  (let [enemies (game/opponents state player)]
    {:closers (shape/closers state player)
     :gaps (shape/gaps state player)
     :rival-closers (apply merge-with max {} (map #(shape/closers state %) enemies))
     :rival-gaps (into #{} (mapcat #(shape/gaps state %)) enemies)}))

(defn- threatened-domains
  "Own domains whose strongest siege is at least their garrison: they need
  more units inside."
  [state player]
  (let [b (:board state)
        strength #(game/strength state %)]
    (filter (fn [d]
              (and (= player (:owner d))
                   (some #(>= (regions/siege-strength b (:units state) d % strength)
                              (max 1 (regions/garrison-strength d strength)))
                         (game/opponents state player))))
            (get-in state [:analysis :domains]))))

(defn- placement-scores [state player revealed {:keys [closers gaps rival-gaps]}]
  (let [b (:board state)
        units (:units state)
        analysis (:analysis state)
        limit (get-in state [:config :open-region-limit])
        strength #(game/strength state %)
        groups (group-info state)
        capture-at (reduce (fn [m {:keys [owner group liberties]}]
                             (if (and (not= owner player) (= 1 (count liberties)))
                               (update m (first liberties) (fnil + 0) (count group))
                               m))
                           {} groups)
        save-at (reduce (fn [m {:keys [owner group liberties]}]
                          (if (and (= owner player) (= 1 (count liberties)))
                            (update m (first liberties) (fnil + 0) (count group))
                            m))
                        {} groups)
        friendly (keep (fn [[c u]] (when (= player (:owner u)) c)) units)
        threatened (set (threatened-domains state player))
        own-castle (some (fn [[c p]] (when (= p player) c)) (:castles state))
        ;; only consider the neighbourhood of existing units and castles:
        ;; distant placements on a 20x20 board are almost never the best move
        ;; grow from our own units and castle; meet rivals only at contact
        own-sites (concat friendly (keep (fn [[c p]] (when (= p player) c)) (:castles state)))
        rival-sites (keep (fn [[c u]] (when (not= player (:owner u)) c)) units)
        nearby (into #{}
                     (concat
                       (for [[ux uy] own-sites dx (range -2 3) dy (range -2 3)
                             :let [c [(+ ux dx) (+ uy dy)]]
                             :when (board/in-bounds? b c)]
                         c)
                       (mapcat #(board/neighbors b %) rival-sites)))]
    (for [coord nearby
          :when (free? state coord)
          :let [d (regions/domain-at analysis coord)]
          ;; skip enemy domains we may not enter
          :when (or (nil? d) (= player (:owner d))
                    (regions/breach? b units analysis strength player coord))]
      (let [nbrs (board/neighbors b coord)
            own-adj (count (filter #(= player (get-in units [% :owner])) nbrs))
            enemy-adj (count (filter #(let [o (get-in units [% :owner])] (and o (not= o player))) nbrs))
            [x y] coord
            diag (count (filter #(= player (get-in units [% :owner]))
                                [[(dec x) (dec y)] [(inc x) (dec y)] [(dec x) (inc y)] [(inc x) (inc y)]]))
            bld (reduce + 0.0 (map #(building-need state player %)
                                   (filter #(contains? (:buildings state) %) nbrs)))
            nearest (if (seq friendly) (apply min (map #(board/manhattan coord %) friendly)) 9)
            unseen (count (for [dx [-1 0 1] dy [-1 0 1]
                                :let [c [(+ x dx) (+ y dy)]]
                                :when (and (board/in-bounds? b c) (not (contains? revealed c)))]
                            c))
            home (if own-castle (board/manhattan coord own-castle) 99)
            inside (cond
                     (nil? d) 0.0
                     (= player (:owner d))
                     ;; a unit inside our own domain only pays as garrison
                     (if (contains? threatened d) 9.0 -6.0)
                     ;; invading a big enemy domain spoils it
                     (> (count (:tiles d)) limit) (* 0.25 (count (:tiles d)))
                     :else -20.0)]
        [coord (+ (* 30.0 (get capture-at coord 0))
                  (* 12.0 (get save-at coord 0))
                  (* 1.2 (get closers coord 0))
                  (if (contains? gaps coord) 3.0 0.0)
                  (if (contains? rival-gaps coord) 1.0 0.0)
                  inside
                  bld
                  (* 1.5 (min own-adj 2))
                  (* 0.5 (min diag 1))
                  (* 1.5 enemy-adj)
                  (case nearest 1 1.0 2 3.0 3 2.0 0.0)
                  (* 0.4 unseen)
                  ;; early on, frame the land around the castle
                  (if (<= 2 home 5) 1.5 0.0))]))))

(defn- pockets
  "Own enclosed areas that only lack a structure: {tile area-size}."
  [state player]
  (into {}
        (for [r (get-in state [:analysis :regions])
              :when (and (= player (:player r)) (= :no-structure (:reason r))
                         (seq (:members r)))
              c (:tiles r)]
          [c (+ (count (:tiles r)) (count (:members r)))])))

(defn- build-scores [state player revealed]
  (when (pos? (get-in state [:tokens player] 0))
    (let [b (:board state)
          units (:units state)
          analysis (:analysis state)
          strength #(game/strength state %)
          pocket (pockets state player)
          kinds-held (frequencies (keep #(get-in state [:buildings % :kind])
                                        (mapcat :structures
                                                (filter #(= player (:owner %)) (:domains analysis)))))
          need-farm? (zero? (game/controlled-buildings state player :farm))
          need-mine? (zero? (game/controlled-buildings state player :mine))
          need-mill? (zero? (game/controlled-buildings state player :lumber-mill))]
      (for [coord revealed
            :when (free? state coord)
            :let [d (regions/domain-at analysis coord)
                  kind (board/building-for (get-in b [:terrain coord]))
                  want (case kind
                         :farm (if need-farm? 10.0 3.0)
                         :mine (if need-mine? 9.0 3.0)
                         :lumber-mill (if need-mill? 9.0 3.0))
                  nbrs (board/neighbors b coord)
                  mine (* (strength player) (count (filter #(= player (get-in units [% :owner])) nbrs)))
                  theirs (reduce + 0 (map (fn [c] (if-let [o (get-in units [c :owner])]
                                                    (if (= o player) 0 (strength o)) 0))
                                          nbrs))]
            :when (cond
                    (and d (= player (:owner d))) true
                    d false
                    (contains? pocket coord) true
                    :else (> mine theirs))]
        [coord (cond
                 (and d (= player (:owner d)))
                 (+ want 3.0 (if (= 1 (get kinds-held kind 0)) 5.0 0.0))
                 (contains? pocket coord) (+ want (pocket coord))
                 :else (+ want (* 1.5 (- mine theirs))))]))))

(defn- wall-scores
  "Walls that seal a domain for us more than for any rival, or take a
  group's last liberty."
  [state player revealed {:keys [closers rival-closers]}]
  (when (pos? (get-in state [:wall-tokens player] 0))
    (let [analysis (:analysis state)
          groups (group-info state)
          capture-at (reduce (fn [m {:keys [owner group liberties]}]
                               (if (and (not= owner player) (= 1 (count liberties)))
                                 (update m (first liberties) (fnil + 0) (count group))
                                 m))
                             {} groups)]
      (for [coord (distinct (concat (keys closers) (keys capture-at)))
            :when (and (contains? revealed coord) (free? state coord)
                       (nil? (regions/domain-at analysis coord)))
            :let [s (+ (* 1.1 (get closers coord 0))
                       (* -1.0 (get rival-closers coord 0))
                       (* 25.0 (get capture-at coord 0))
                       -3.0)]
            :when (pos? s)]
        [coord s]))))

(defn- expand-scores
  "Tiles just outside a straight stretch of one of our domains' walls,
  where stepping the wall out should keep the domain closed."
  [state player revealed]
  (let [b (:board state)
        units (:units state)
        walls (or (:walls state) #{})
        solid? (fn [c] (or (not (board/in-bounds? b c)) (contains? walls c)
                           (= player (get-in units [c :owner]))))]
    (distinct
      (for [d (get-in state [:analysis :domains])
            :when (= player (:owner d))
            [mx my :as m] (:members d)
            :when (not (contains? (:garrison d) m))
            [dx dy] [[1 0] [-1 0] [0 1] [0 -1]]
            :let [t [(+ mx dx) (+ my dy)]
                  behind [(- mx dx) (- my dy)]]
            :when (and (board/in-bounds? b t) (contains? revealed t) (free? state t)
                       (contains? (:tiles d) behind)
                       ;; both sides of the moving unit stay closed
                       (solid? [(+ mx dy) (+ my dx)]) (solid? [(- mx dy) (- my dx)]))]
        [t 4.0]))))

(defn- framework-delta
  "How much a blocking piece at `coord` grows `player`'s nearly enclosed
  land against the best rival's (shape/potential before and after)."
  [state player rivals coord kind]
  (let [after (if (= :wall kind)
                (update state :walls (fnil conj #{}) coord)
                (assoc-in state [:units coord] {:owner player}))
        diff (fn [s] (- (shape/potential s player)
                        (if (seq rivals) (reduce max (map #(shape/potential s %) rivals)) 0.0)))]
    (- (diff after) (diff state))))

(defn- with-framework
  "Re-rank the best `n` scored placements by their framework gain."
  [state player scored n]
  (let [rivals (game/opponents state player)
        best (take n (sort-by (fn [[c s]] [(- s) c]) scored))]
    (map (fn [[c s]] [c (+ s (* 0.8 (framework-delta state player rivals c :place)))]) best)))

(defn candidate-actions
  "Top candidate actions for the player to move with normalized priors.
  With `deep?` (the search root) placements are also re-ranked by how much
  land they frame (`framework-delta`)."
  ([state] (candidate-actions state (get-in state [:revealed (get-in state [:turn :player])]) #{} false))
  ([state revealed rejected] (candidate-actions state revealed rejected true))
  ([state revealed rejected deep?]
   (let [player (get-in state [:turn :player])]
     (if (:winner state)
       []
       ;; a turn is one unit and one structure action: offer only what is left
       (let [unit? (pos? (get-in state [:turn :placements-remaining] 0))
             structure? (pos? (get-in state [:turn :structures-remaining] 0))
             geometry (shape-of state player)
             top (fn [kind n scored]
                   (->> scored
                        (remove (fn [[c _]] (contains? rejected c)))
                        (sort-by (fn [[c s]] [(- s) c]))
                        (take n)
                        (map (fn [[c s]] {:action [kind c] :score s}))))
             places (when unit?
                      (cond->> (remove (fn [[c _]] (contains? rejected c))
                                       (placement-scores state player revealed geometry))
                        deep? (#(with-framework state player % 24))))
             all (sort-by (fn [c] [(- (:score c)) (:action c)])
                          (concat (top :place 12 places)
                                  (when structure?
                                    (concat (top :build 4 (build-scores state player revealed))
                                            (top :wall 3 (wall-scores state player revealed geometry))
                                            (top :expand 3 (expand-scores state player revealed))))))
             weights (map #(Math/exp (/ (:score %) 6.0)) all)
             total (+ 0.01 (reduce + weights))]
         (conj (mapv (fn [c w] (assoc c :prior (/ w total))) all weights)
               {:action [:end-turn] :prior (/ 0.01 total) :score -100.0}))))))

(defn- liberty-total [groups player]
  (reduce + 0 (map #(count (:liberties %)) (filter #(= player (:owner %)) groups))))

(defn evaluate
  "Value of `state` for `ai-color`: each term is the AI's figure minus the
  strongest rival's."
  [state ai-color]
  (let [rivals (game/opponents state ai-color)
        winner (:winner state)
        win-loss (cond (= ai-color winner) 1.0
                       (or (nil? winner) (= :draw winner)) 0.0
                       :else -1.0)
        target (double (game/victory-points state))
        groups (group-info state)
        diff (fn [f] (let [mine (f ai-color)]
                       (- mine (if (seq rivals) (reduce max (map f rivals)) 0))))
        points (diff #(game/score state %))
        potential (diff #(shape/potential state %))
        income (diff #(game/income state %))
        armed (diff #(if (get-in state [:armed %]) 1.0 0.0))
        units (/ (diff #(game/unit-count state %)) 20.0)
        liberties (/ (diff #(liberty-total groups %)) 40.0)
        score (max -1.0 (min 1.0 (+ (* 0.9 (/ points target))
                                    (* 0.35 (/ potential target))
                                    (* 0.10 income) (* 0.08 armed)
                                    (* 0.06 units) (* 0.05 liberties))))]
    {:win-loss win-loss
     :score-mean score
     :score-mean-sq (* score score)
     :lead points
     :utility (+ win-loss (* 0.4 score))}))

(defn rollout
  "Short epsilon-greedy playout from `state` (KataGo uses none; with no
  value network we lean on a few cheap greedy moves)."
  [state ai-color options rng-state]
  (let [depth (get options :rollout-depth 4)
        epsilon (get options :rollout-epsilon 0.15)]
    (loop [state state rng rng-state step 0]
      (if (or (:winner state) (>= step depth))
        {:evaluation (evaluate state ai-color) :rng-state rng}
        (let [candidates (candidate-actions state)]
          (if (empty? candidates)
            {:evaluation (evaluate state ai-color) :rng-state rng}
            (let [rng' (random/next-random rng)
                  pick (if (< (mod rng' 1000) (* epsilon 1000))
                         (nth candidates (mod (quot rng' 1000) (count candidates)))
                         (first candidates))
                  result (game/apply-action state (:action pick))]
              (recur (:state result) rng' (inc step)))))))))
