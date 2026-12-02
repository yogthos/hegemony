(ns hegemony.rules.board
  "Seeded, rotationally symmetric terrain generation.

  Fairness comes from construction: every terrain value is the average of a
  cell and its three quarter-turn counterparts, so each of the four seats
  (red, green, blue, yellow, one per side) looks out on an exact rotated
  copy of the same land. `valid-board?` re-checks that and also rejects
  boards where a start lacks nearby fields, forests or mountains."
  (:require [hegemony.rules.random :as random]))

(def terrains [:field :forest :mountain])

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
   :building-tokens 6
   ;; neutral walls each player may place (Domaine's borders)
   :wall-tokens 6
   ;; target share of mountain and forest; the rest is field
   :terrain-share {:mountain 0.24 :forest 0.32}
   :fairness {:radius 5 :min-each 4}
   :reveal-radius 1
   :open-region-limit 30
   ;; komi: extra placements on the first turn of every seat after the first
   :second-player-bonus 1
   ;; points to dominate, by player count (Domaine uses 50/40/30)
   :fog? false
   :victory-points {2 120 3 96 4 72}
   ;; domain scoring: each tile is worth 1 (a forest 2); structures inside a
   ;; domain add to that, and a set of the same building kind is a monopoly
   :scoring {:forest 2 :building 3 :castle 5 :monopoly 5 :monopoly-size 2}
   :max-rounds 100})

(defn victory-points [config n]
  (get-in config [:victory-points n] 120))

(defn in-bounds? [board [x y]]
  (and (<= 0 x) (< x (:width board))
       (<= 0 y) (< y (:height board))))

(defn adjacent [[x y]]
  [[(dec x) y] [(inc x) y] [x (dec y)] [x (inc y)]])

(defn neighbors [board coord]
  (filterv #(in-bounds? board %) (adjacent coord)))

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

(defn terrain-near
  "How many tiles of `kind` lie within Manhattan `radius` of `coord`."
  [board coord kind radius]
  (count (filter #(and (= kind (get-in board [:terrain %]))
                       (<= (manhattan coord %) radius))
                 (coords board))))

(defn- smooth [board values passes]
  (let [w (:width board)
        at (fn [v [x y]] (nth v (+ x (* y w))))]
    (loop [v values n passes]
      (if (zero? n)
        v
        (recur (mapv (fn [[x y]]
                       (let [cells (for [dy [-1 0 1] dx [-1 0 1]
                                         :let [c [(+ x dx) (+ y dy)]]
                                         :when (in-bounds? board c)]
                                     (at v c))]
                         (/ (reduce + cells) (count cells))))
                     (coords board))
               (dec n))))))

(defn- symmetric-field
  "Smoothed noise in which each cell equals its rotated counterpart."
  [board seed]
  (let [w (:width board)
        raw (smooth board (random/uniform-floats seed (* w (:height board))) 2)
        at (fn [[x y]] (nth raw (+ x (* y w))))]
    (into {} (map (fn [c] [c (/ (reduce + (map at (rotations board c))) 4.0)]))
          (coords board))))

(defn- top-share
  "The `share` fraction of `cells` with the highest field value."
  [field cells share]
  (let [n (Math/round (* share (count cells)))]
    (set (take n (sort-by (fn [c] [(- (field c)) c]) cells)))))

(defn- terrain-for [board config seed]
  (let [elevation (symmetric-field board seed)
        moisture (symmetric-field board (+ 7919 (* 31 seed)))
        all (vec (coords board))
        {:keys [mountain forest]} (:terrain-share config)
        mountains (top-share elevation all mountain)
        forests (top-share moisture (remove mountains all)
                           (/ forest (- 1.0 mountain)))
        ;; every seat's castle and first unit stand on open field
        start-area (into #{} (mapcat (fn [s] (conj (neighbors board s) s
                                                   (unit-start board s))))
                         (vals (:starts config)))]
    (into {}
          (map (fn [c]
                 [c (cond (contains? start-area c) :field
                          (contains? mountains c) :mountain
                          (contains? forests c) :forest
                          :else :field)]))
          all)))

(defn valid-board? [board config]
  (let [starts (:starts config)
        players (seats-for (:players config 2))
        {:keys [radius min-each]} (:fairness config)
        terrain (:terrain board)]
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
         (every? (fn [start]
                   (every? #(<= min-each (terrain-near board start % radius)) terrains))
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
      (let [board (assoc base :terrain (terrain-for base config terrain-seed))]
        (cond
          (valid-board? board config) board
          (>= attempt 200) (throw (ex-info "Could not generate a fair board"
                                           {:seed seed}))
          :else (recur (inc attempt)
                       (random/next-random (random/seed-state (+ terrain-seed attempt)))))))))
