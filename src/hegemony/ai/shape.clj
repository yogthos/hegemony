(ns hegemony.ai.shape
  "Domain-building geometry for the AI.

  `closers` finds the tiles where one more unit would seal off a new
  domain: articulation points of the area a
  player does not block, whose removal cuts off a piece holding a structure
  and no rival. `potential` estimates land a player has nearly enclosed, by
  treating one- and two-tile gaps in their unit lines as closed, the way a
  Go player reads a framework."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.regions :as regions]))

(defn- blocker-fns [state player]
  (let [units (:units state)
        castles (or (:castles state) {})
        buildings (:buildings state)
        out (or (:out state) #{})]
    {:blocked? (fn [c] (= player (get-in units [c :owner])))
     :rival? (fn [c] (let [o (get-in units [c :owner])
                           k (get castles c)]
                       (or (and o (not= o player))
                           (and k (not= k player) (not (contains? out k))))))
     :structure? (fn [c] (or (contains? buildings c) (contains? castles c)))
     :empty? (fn [c] (not (or (contains? units c) (contains? buildings c)
                              (contains? castles c))))}))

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
  blockers (units or the board edge) along x or y?"
  [b blocker? [x y]]
  (let [hit? (fn [c] (or (not (board/in-bounds? b c)) (blocker? c)))]
    (some (fn [[dx dy]]
            (let [before [(- x dx) (- y dy)]]
              (and (hit? before)
                   (or (hit? [(+ x dx) (+ y dy)])
                       (hit? [(+ x dx dx) (+ y dy dy)])))))
          [[1 0] [0 1]])))

(defn gaps
  "Empty tiles that are short gaps in `player`'s unit lines; plain board
  edge on both sides does not count."
  [state player]
  (let [b (:board state)
        {:keys [blocked? empty?]} (blocker-fns state player)]
    (into #{}
          (filter #(and (empty? %) (gap? b blocked? %)
                        ;; a unit must be nearby, so the
                        ;; empty board edge is not a framework
                        (some blocked? (board/neighbors b %))))
          (board/coords b))))

(defn potential
  "Tiles `player` has nearly enclosed: areas closed by their units,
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

;; --- enclosure reading -------------------------------------------------------

(defn- supply-fn [state]
  (regions/supply-fn (:buildings state) (get-in state [:analysis :buildings])
                     (or (:castles state) {})))

(defn- passable
  "boolean-array over tiles: can `owner`'s groups spread through it (own
  units, and empty tiles that supply them)?"
  [state supply? owner]
  (let [b (:board state)
        w (long (:width b))
        n (* w (long (:height b)))
        units (:units state)
        a (boolean-array n)]
    (dotimes [i n]
      (let [c [(rem i w) (quot i w)]]
        (aset a i (boolean (if-let [u (get units c)]
                             (= owner (:owner u))
                             (supply? c owner))))))
    a))

(defn- flood
  "Tiles reached from `starts` through `pass`, never entering `blocked`
  (-1 for none). Fills `order` breadth-first and returns how many were
  reached, or -1 once past `limit`. `seen` holds a stamp per tile."
  [w h ^booleans pass starts blocked limit ^longs seen stamp ^longs order]
  (let [w (long w) h (long h) limit (long limit) stamp (long stamp) blocked (long blocked)]
    (loop [ss starts tail 0]
      (if-let [i (first ss)]
        (do (aset seen (long i) stamp) (aset order tail (long i)) (recur (rest ss) (inc tail)))
        (loop [head 0 tail tail]
          (cond
            (> tail limit) -1
            (= head tail) tail
            :else
            (let [i (aget order head)
                  x (rem i w)
                  push (fn [tail j]
                         (if (and (aget pass j) (not= j blocked) (not= stamp (aget seen j)))
                           (do (aset seen j stamp) (aset order tail j) (inc tail))
                           tail))
                  tail (if (> x 0) (push tail (dec i)) tail)
                  tail (if (< x (dec w)) (push tail (inc i)) tail)
                  tail (if (>= i w) (push tail (- i w)) tail)
                  tail (if (< i (* w (dec h))) (push tail (+ i w)) tail)]
              (recur (inc head) tail))))))))

(defn- owner-groups [units owners]
  (loop [todo (filter #(owners (get-in units [% :owner])) (keys units))
         seen #{}
         groups []]
    (if-let [c (first todo)]
      (if (seen c)
        (recur (rest todo) seen groups)
        (let [owner (get-in units [c :owner])
              g (loop [stack [c] g #{}]
                  (if-let [x (peek stack)]
                    (if (g x)
                      (recur (pop stack) g)
                      (recur (into (pop stack) (filter #(= owner (get-in units [% :owner]))
                                                       (board/adjacent x)))
                             (conj g x)))
                    g))]
          (recur (rest todo) (into seen g) (conj groups [owner g]))))
      groups)))

(def ^:private scan 40)
(def ^:private hemmed 60)

(defn group-safety
  "[{:owner :group :area :kills}] for the groups of `owners` (only the one
  holding `at`, when given): `area` is how many tiles the group reaches
  (nil past 60), `kills` the empty tiles where one rival unit would leave it
  30 tiles or fewer, so it dies."
  ([state owners] (group-safety state owners nil))
  ([state owners at]
   (let [b (:board state)
         w (long (:width b))
         h (long (:height b))
         n (* w h)
         units (:units state)
         supply? (supply-fn state)
         limit (get-in state [:config :open-region-limit] 30)
         occupied? (fn [i] (let [c [(rem i w) (quot i w)]]
                             (or (contains? units c) (contains? (:buildings state) c)
                                 (contains? (:castles state) c))))
         seen (long-array n)
         order (long-array (+ n 4))
         stamp (volatile! 0)
         pass-of (memoize #(passable state supply? %))
         groups (cond->> (owner-groups units (set owners))
                  at (filter (fn [[_ g]] (contains? g at))))]
     (vec
       (for [[owner g] groups]
         (let [pass ^booleans (pass-of owner)
               starts (map (fn [[x y]] (+ x (* w y))) g)
               reached (flood w h pass starts -1 hemmed seen (vswap! stamp inc) order)
               k (min scan (if (neg? reached) hemmed reached))
               near (vec (for [j (range k) :let [i (aget order j)] :when (not (occupied? i))] i))
               ;; something must already hem the group in for one unit to close it
               walled? (some (fn [j]
                               (let [i (aget order j) x (rem i w)]
                                 (some #(not (aget pass %))
                                       (cond-> []
                                         (> x 0) (conj (dec i))
                                         (< x (dec w)) (conj (inc i))
                                         (>= i w) (conj (- i w))
                                         (< i (* w (dec h))) (conj (+ i w))))))
                             (range k))
               kills (if walled?
                       (into #{}
                             (comp (filter #(<= 0 (flood w h pass starts % limit seen (vswap! stamp inc) order)))
                                   (map (fn [i] [(rem i w) (quot i w)])))
                             near)
                       #{})]
           {:owner owner :group g :area (when-not (neg? reached) reached) :kills kills}))))))

(defn kill-tiles
  "{tile units} where `player` placing a unit encloses rival groups, from
  `safety` (group-safety over every player) when given."
  ([state player] (kill-tiles state player (group-safety state (distinct (map :owner (vals (:units state)))))))
  ([_state player safety]
   (reduce (fn [m {:keys [owner group kills]}]
             (if (= owner player)
               m
               (reduce #(update %1 %2 (fnil + 0) (count group)) m kills)))
           {}
           safety)))

(defn placement-safety
  "{coord {:size :area :kills}} for the group `player` would form by placing
  at each of `coords`, read as in group-safety with the unit in place."
  [state player coords]
  (let [b (:board state)
        w (long (:width b))
        h (long (:height b))
        n (* w h)
        units (:units state)
        supply? (supply-fn state)
        limit (get-in state [:config :open-region-limit] 30)
        base ^booleans (passable state supply? player)
        occupied? (fn [i] (let [c [(rem i w) (quot i w)]]
                            (or (contains? units c) (contains? (:buildings state) c)
                                (contains? (:castles state) c))))
        seen (long-array n)
        order (long-array (+ n 4))
        stamp (volatile! 0)
        nbrs (fn [i] (let [x (rem i w)]
                       (cond-> []
                         (> x 0) (conj (dec i))
                         (< x (dec w)) (conj (inc i))
                         (>= i w) (conj (- i w))
                         (< i (* w (dec h))) (conj (+ i w)))))]
    (into {}
          (for [[x y :as c] coords]
            (let [ci (+ x (* w y))
                  pass ^booleans (aclone base)
                  _ (aset pass ci true)
                  ;; the new unit and every friendly unit it joins
                  group (loop [stack [ci] g #{}]
                          (if-let [i (peek stack)]
                            (if (g i)
                              (recur (pop stack) g)
                              (recur (into (pop stack)
                                           (filter #(= player (get-in units [[(rem % w) (quot % w)] :owner])))
                                           (nbrs i))
                                     (conj g i)))
                            g))
                  occupied? (fn [i] (or (= i ci) (occupied? i)))
                  reached (flood w h pass group -1 hemmed seen (vswap! stamp inc) order)
                  k (min scan (if (neg? reached) hemmed reached))
                  walled? (some (fn [j] (some #(not (aget pass %)) (nbrs (aget order j)))) (range k))
                  kills (if walled?
                          (count (filter #(and (not (occupied? %))
                                               (<= 0 (flood w h pass group % limit seen (vswap! stamp inc) order)))
                                         (map #(aget order %) (range k))))
                          0)]
              [c {:size (count group) :area (when-not (neg? reached) reached) :kills kills}])))))
