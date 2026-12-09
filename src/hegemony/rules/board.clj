(ns hegemony.rules.board
  "Seeded, rotationally symmetric board generation.

  The board is plain land with a few resource sites: fields, forests and
  mountains, each holding a farm, lumber mill or mine from the start. Sites are placed in quarter-turn orbits, so each of the four
  seats (red, green, blue, yellow, one per side) looks out on an exact
  rotated copy of the same land. Every castle gets one site of each kind
  nearby; the rest lie away from all castles, for the seats to fight over.
  Sites never touch, so one unit cannot hold two."
  (:require [hegemony.rules.random :as random]))

(def terrains [:plain :field :forest :mountain])

(def building-for {:field :farm :forest :lumber-mill :mountain :mine})

(def seats
  "Seat order around the board; turns go round in this order."
  [:red :green :blue :yellow])

(defn seats-for
  "The seats used by a game of `n` players: opposite sides for two."
  [n]
  (case n
    2 [:red :blue]
    3 [:red :green :blue]
    4 seats))

(def default-config
  {:width 20
   :height 20
   :players 2
   ;; castles, one per side; each is a quarter turn from the previous seat
   :starts {:red [10 2] :green [17 10] :blue [9 17] :yellow [2 9]}
   ;; resource sites of each kind per seat: the first near its castle, the
   ;; rest out in contested land
   :sites {:field 2 :forest 2 :mountain 2}
   ;; woods: a grove around every lumber mill, plus `clumps` clumps of
   ;; `size` tiles, each repeated every quarter turn
   :woods {:clumps 2 :size [3 7]}
   ;; sites keep this many plain tiles between them (Chebyshev distance - 1)
   :site-gap 2
   ;; home sites lie within this many steps of the castle; contested ones
   ;; at least `contested` steps from every castle
   :fairness {:radius 5 :contested 5}
   ;; komi: extra placements on the first turn of every seat after the first.
   ;; None needed since castles close walls and the AI stops rival walls:
   ;; self-play without it, the first player won 12 of 32
   :second-player-bonus 0
   ;; points to dominate, by player count (self-play under domain-only
   ;; scoring: at 150 most games ran to the round limit, at 100 a fifth did)
   :victory-points {2 100 3 80 4 60}
   ;; scoring: a domain with a farm makes its grass farmland (`farmland` a
   ;; tile), one with a lumber mill its woods lumber (`lumber` a tile); bare
   ;; land scores nothing. Each building inside a domain is `building`
   ;; (holding one from outside only gives its buff), a castle inside its
   ;; domain `castle`, and each enemy unit eliminated `kill`
   :scoring {:farmland 1 :lumber 2 :building 3 :castle 5 :kill 1}
   ;; seasons: `length` rounds each from spring. :harvest ties each
   ;; building's buff to its season (farms feed at harvest, mills give a
   ;; unit in winter, mines arm in spring and summer); :off is all-year
   ;; buffs. With `winter-supply` on, groups not touching their castle
   ;; freeze when winter ends, and the player behind opens the new year
   :seasons {:rules :harvest :length 3
             :winter-supply true
             ;; a unit standing in woods keeps its group warm through the
             ;; freeze (:unit shelters only itself, :off not at all);
             ;; self-play: the group form saved most units at no cost to balance
             :woods-shelter :group}
   :max-rounds 100})

(defn victory-points [config n]
  (get-in config [:victory-points n] 150))

(defn in-bounds? [board c]
  (and (vector? c) (= 2 (count c))
       (let [[x y] c]
         (and (integer? x) (integer? y)
              (<= 0 x) (< x (:width board))
              (<= 0 y) (< y (:height board))))))

(defn adjacent [[x y]]
  [[(dec x) y] [(inc x) y] [x (dec y)] [x (inc y)]])

(defn neighbors [board coord]
  (filterv #(in-bounds? board %) (adjacent coord)))

(defn touching
  "The eight tiles around `coord`, corners included. Units join up, touch
  buildings and touch their castle through these; liberties and walls
  around a group use the four sides (`adjacent`)."
  [[x y]]
  [[(dec x) (dec y)] [x (dec y)] [(inc x) (dec y)]
   [(dec x) y] [(inc x) y]
   [(dec x) (inc y)] [x (inc y)] [(inc x) (inc y)]])

(defn around [board coord]
  (filterv #(in-bounds? board %) (touching coord)))

(defn coords [board]
  (for [y (range (:height board))
        x (range (:width board))]
    [x y]))

(defn rotate
  "The half-turn counterpart of a tile."
  [board [x y]]
  [(- (dec (:width board)) x)
   (- (dec (:height board)) y)])

(defn rotate-quarter
  "The quarter-turn counterpart of a tile (square boards)."
  [board [x y]]
  [(- (dec (:height board)) y) x])

(defn rotations
  "A tile and its three quarter-turn counterparts."
  [board c]
  (take 4 (iterate #(rotate-quarter board %) c)))

(defn unit-start
  "Where a seat's first unit stands: beside its castle, facing the centre."
  [board [x y]]
  (let [cx (/ (dec (:width board)) 2.0)
        cy (/ (dec (:height board)) 2.0)
        dx (- cx x)
        dy (- cy y)]
    (if (> (Math/abs dx) (Math/abs dy))
      [(+ x (if (pos? dx) 1 -1)) y]
      [x (+ y (if (pos? dy) 1 -1))])))

(defn manhattan [[x1 y1] [x2 y2]]
  (+ (Math/abs (long (- x1 x2))) (Math/abs (long (- y1 y2)))))

(defn chebyshev [[x1 y1] [x2 y2]]
  (max (Math/abs (long (- x1 x2))) (Math/abs (long (- y1 y2)))))

(defn terrain-near
  "How many tiles of `kind` lie within Manhattan `radius` of `coord`."
  [board coord kind radius]
  (count (filter #(and (= kind (get-in board [:terrain %]))
                       (<= (manhattan coord %) radius))
                 (coords board))))

(defn- start-area
  "Castles, the tiles around them and the first units: kept plain."
  [board starts]
  (into #{} (mapcat (fn [s] (conj (neighbors board s) s (unit-start board s))))
        (vals starts)))

(defn- place-sites
  "{coord kind} for the resource sites, or nil when the seed leaves no room.
  Each pick is a cell together with its three quarter-turn copies."
  [board config seed]
  (let [all-starts (:starts config)
        home (:red all-starts)
        reserved (start-area board all-starts)
        {:keys [radius contested]} (:fairness config)
        gap (inc (:site-gap config))
        cells (random/shuffled seed (coords board))
        fits? (fn [sites c]
                (let [orbit (rotations board c)]
                  (and (not-any? reserved orbit)
                       (every? (fn [o] (every? #(>= (chebyshev o %) gap) (keys sites))) orbit)
                       (every? (fn [[a b]] (or (= a b) (>= (chebyshev a b) gap)))
                               (for [a orbit b orbit] [a b])))))
        add (fn [sites kind where?]
              (when-let [c (first (filter #(and (where? %) (fits? sites %)) cells))]
                (into sites (map (fn [o] [o kind])) (rotations board c))))
        near-home? #(<= 2 (manhattan % home) radius)
        contested? (fn [c] (every? #(>= (manhattan c %) contested) (vals all-starts)))
        kinds (remove #{:plain} terrains)
        ;; one site of each kind by every castle, then the rest round-robin
        plan (concat (map (fn [k] [k near-home?]) kinds)
                     (for [round (range 1 (reduce max (vals (:sites config))))
                           k kinds
                           :when (< round (get-in config [:sites k]))]
                       [k contested?]))]
    (reduce (fn [sites [kind where?]] (or (add sites kind where?) (reduced nil)))
            {} plan)))

(defn- terrain-for [board config seed]
  (when-let [sites (place-sites board config seed)]
    (into {} (map (fn [c] [c (get sites c :plain)])) (coords board))))

(defn- woods-for
  "Woods on plain land: a grove on the open tiles beside every lumber mill,
  and clumps clear of castles and of the tiles around farms and mines.
  Each clump repeats every quarter turn, so every seat gets the same."
  [board config seed]
  (let [{:keys [clumps size]} (:woods config)
        [lo hi] size
        terrain (:terrain board)
        site? #(some? (building-for (terrain %)))
        clearing? #(#{:field :mountain} (terrain %))
        reserved (start-area board (:starts config))
        open? (fn [c] (and (not (reserved c)) (not (site? c))
                           (not-any? clearing? (neighbors board c))))
        groves (set (for [c (coords board)
                          :when (= :forest (terrain c))
                          n (neighbors board c)
                          :when (open? n)]
                      n))
        cells (filter #(and (open? %) (not (groves %))) (random/shuffled seed (coords board)))
        rolls (random/uniform-floats (+ 7 seed) (* clumps (inc hi)))
        orbit #(mapcat (fn [c] (rotations board c)) %)]
    (loop [woods groves seeds cells k 0]
      (if (or (>= k clumps) (empty? seeds))
        woods
        (let [target (+ lo (long (* (- (inc hi) lo) (nth rolls (* k (inc hi))))))
              ;; grow from the seed, always picking a frontier tile at random
              clump (loop [clump [(first seeds)] i 1]
                      (let [frontier (vec (distinct (for [c clump n (neighbors board c)
                                                          :when (and (open? n) (not (woods n))
                                                                     (not (some #{n} clump)))]
                                                      n)))]
                        (if (or (>= (count clump) target) (empty? frontier))
                          clump
                          (recur (conj clump (nth frontier (long (* (count frontier)
                                                                     (nth rolls (+ i (* k (inc hi))))))))
                                 (inc i)))))
              grown (into woods (orbit clump))]
          (recur grown (remove grown (rest seeds)) (inc k)))))))

(defn valid-board? [board config]
  (let [starts (:starts config)
        players (seats-for (:players config 2))
        radius (get-in config [:fairness :radius])
        terrain (:terrain board)
        sites (filter #(building-for (terrain %)) (coords board))
        gap (inc (:site-gap config))]
    (and (= (:width config) (:width board))
         (= (:height config) (:height board))
         (= (select-keys starts players) (:starts board))
         (every? (fn [[a b]] (= (rotate-quarter board (starts a)) (starts b)))
                 (partition 2 1 (conj seats (first seats))))
         (contains? (set players) (:initial-player board))
         (= (count terrain) (* (:width board) (:height board)))
         (every? (fn [c] (and (contains? (set terrains) (terrain c))
                              (= (terrain c) (terrain (rotate-quarter board c)))))
                 (coords board))
         (= (count sites) (* 4 (reduce + (vals (:sites config)))))
         (every? (fn [a] (every? #(or (= a %) (>= (chebyshev a %) gap)) sites)) sites)
         (every? (fn [start]
                   (every? #(pos? (terrain-near board start % radius))
                           (remove #{:plain} terrains)))
                 (vals starts)))))

(defn generate-board
  "A fair board for `seed`. Retries derived seeds until the fairness checks
  pass, so the same seed always yields the same board."
  [config seed]
  (let [players (seats-for (:players config 2))
        base {:width (:width config)
              :height (:height config)
              :starts (select-keys (:starts config) players)
              :initial-player (nth players (mod seed (count players)))}]
    (loop [attempt 0
           terrain-seed seed]
      (let [terrain (terrain-for base config terrain-seed)
            board (assoc base :terrain terrain)]
        (cond
          (and terrain (valid-board? board config))
          (assoc board :woods (woods-for board config terrain-seed))
          (>= attempt 200) (throw (ex-info "Could not generate a fair board"
                                           {:seed seed}))
          :else (recur (inc attempt)
                       (random/next-random (random/seed-state (+ terrain-seed attempt)))))))))
