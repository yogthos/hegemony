(ns hegemony.ai.shape
  "Domain-building geometry for the AI.

  `closers` finds the tiles where one more blocking piece (a unit or a
  wall) would seal off a new domain: articulation points of the area a
  player does not block, whose removal cuts off a piece holding a structure
  and no rival. `potential` estimates land a player has nearly enclosed, by
  treating one- and two-tile gaps in their wall lines as closed, the way a
  Go player reads a framework."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.regions :as regions]))

(defn- blocker-fns [state player]
  (let [units (:units state)
        walls (or (:walls state) #{})
        castles (or (:castles state) {})
        buildings (:buildings state)
        out (or (:out state) #{})]
    {:blocked? (fn [c] (or (contains? walls c) (= player (get-in units [c :owner]))))
     :rival? (fn [c] (let [o (get-in units [c :owner])
                           k (get castles c)]
                       (or (and o (not= o player))
                           (and k (not= k player) (not (contains? out k))))))
     :structure? (fn [c] (or (contains? buildings c) (contains? castles c)))
     :empty? (fn [c] (not (or (contains? units c) (contains? buildings c)
                              (contains? castles c) (contains? walls c))))}))

(defn closers
  "{coord gain} for empty tiles where `player` placing a blocking piece
  splits a contested area so that a piece with a structure and no rival
  becomes a domain; gain is that piece's size. One Tarjan pass over the
  tiles `player` does not block (array-backed: this runs at every node)."
  [state player]
  (let [b (:board state)
        w (long (:width b))
        h (long (:height b))
        n (* w h)
        {:keys [blocked? rival? structure? empty?]} (blocker-fns state player)
        coord (fn [i] [(rem i w) (quot i w)])
        blocked (boolean-array n)
        rival (long-array n)
        struct (long-array n)
        disc (long-array n)
        low (long-array n)
        ;; subtree aggregates, and sums over children cut off at the node
        a-size (long-array n) a-riv (long-array n) a-str (long-array n)
        s-size (long-array n) s-riv (long-array n) s-str (long-array n)
        timer (volatile! 1)
        gain (volatile! (transient {}))
        ;; cuts found while walking one area; kept only if it is contested
        pending (volatile! [])
        credit! (fn [u size rivals structures]
                  (when (and (pos? size) (zero? rivals) (pos? structures)
                             (empty? (coord u)))
                    (let [c (coord u)]
                      (vswap! gain assoc! c (+ (get @gain c 0) size)))))
        neighbours (fn [i]
                     (let [x (rem i w) y (quot i w)]
                       (cond-> []
                         (> x 0) (conj (dec i))
                         (< x (dec w)) (conj (inc i))
                         (> y 0) (conj (- i w))
                         (< y (dec h)) (conj (+ i w)))))]
    (dotimes [i n]
      (let [c (coord i)]
        (aset blocked i (boolean (blocked? c)))
        (aset rival i (if (rival? c) 1 0))
        (aset struct i (if (structure? c) 1 0))))
    (letfn [(dfs [u parent visited]
              (let [t @timer]
                (vreset! timer (inc t))
                (aset disc u t) (aset low u t)
                (aset a-size u 1) (aset a-riv u (aget rival u)) (aset a-str u (aget struct u))
                (vswap! visited conj! u)
                (doseq [v (neighbours u)
                        :when (and (not (aget blocked v)) (not= v parent))]
                  (if (pos? (aget disc v))
                    (aset low u (min (aget low u) (aget disc v)))
                    (do (dfs v u visited)
                        (aset low u (min (aget low u) (aget low v)))
                        (aset a-size u (+ (aget a-size u) (aget a-size v)))
                        (aset a-riv u (+ (aget a-riv u) (aget a-riv v)))
                        (aset a-str u (+ (aget a-str u) (aget a-str v)))
                        (when (>= (aget low v) (aget disc u))
                          (aset s-size u (+ (aget s-size u) (aget a-size v)))
                          (aset s-riv u (+ (aget s-riv u) (aget a-riv v)))
                          (aset s-str u (+ (aget s-str u) (aget a-str v)))
                          (vswap! pending conj [u (aget a-size v) (aget a-riv v) (aget a-str v)])))))))]
      (dotimes [root n]
        (when (and (not (aget blocked root)) (zero? (aget disc root)))
          (let [visited (volatile! (transient []))]
            (vreset! pending [])
            (dfs root -1 visited)
            ;; only contested areas can yield a new domain by splitting; a
            ;; non-root cut vertex also leaves the root side as a piece
            (when (pos? (aget a-riv root))
              (doseq [[u size rivals structures] @pending]
                (credit! u size rivals structures))
              (doseq [u (persistent! @visited)
                      :when (and (not= u root) (pos? (aget s-size u)))]
                (credit! u
                         (- (aget a-size root) (aget s-size u) 1)
                         (- (aget a-riv root) (aget s-riv u) (aget rival u))
                         (- (aget a-str root) (aget s-str u) (aget struct u)))))))))
    (persistent! @gain)))

(defn- gap?
  "Is empty tile `c` a one- or two-tile gap in a line of `player`'s
  blockers (units, walls or the board edge) along x or y?"
  [b blocker? [x y]]
  (let [hit? (fn [c] (or (not (board/in-bounds? b c)) (blocker? c)))]
    (some (fn [[dx dy]]
            (let [before [(- x dx) (- y dy)]]
              (and (hit? before)
                   (or (hit? [(+ x dx) (+ y dy)])
                       (hit? [(+ x dx dx) (+ y dy dy)])))))
          [[1 0] [0 1]])))

(defn gaps
  "Empty tiles that are short gaps in `player`'s wall lines; plain board
  edge on both sides does not count."
  [state player]
  (let [b (:board state)
        {:keys [blocked? empty?]} (blocker-fns state player)]
    (into #{}
          (filter #(and (empty? %) (gap? b blocked? %)
                        ;; two units' worth of wall must be nearby, so the
                        ;; empty board edge is not a framework
                        (some blocked? (board/neighbors b %))))
          (board/coords b))))

(defn potential
  "Tiles `player` has nearly enclosed: areas closed by their units, walls,
  the board edge and short gaps, holding no rival and at most `cap` tiles.
  Areas without a structure count half (a building can still go in)."
  ([state player] (potential state player 150))
  ([state player cap]
   (let [b (:board state)
         {:keys [blocked? rival? structure?]} (blocker-fns state player)
         gap-set (gaps state player)
         closed? #(or (blocked? %) (contains? gap-set %))]
     (reduce (fn [total area]
               (let [size (count area)
                     rivals (count (filter rival? area))
                     ;; a stray rival or two in a large area can still be
                     ;; shut in a small pocket and killed
                     tolerated (quot size 25)]
                 (cond
                   (> size cap) total
                   (> rivals tolerated) total
                   :else (+ total (* (if (some structure? area) 1.0 0.5)
                                     (- 1.0 (* 0.3 rivals))
                                     size)))))
             0.0
             (regions/components b closed?)))))
