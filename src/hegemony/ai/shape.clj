(ns hegemony.ai.shape
  "Domain-building geometry for the AI.

  `closers` finds the tiles where one more unit would seal off a new
  domain: articulation points of the area a
  player does not block, whose removal cuts off a piece holding a structure
  and no rival. `potential` estimates land a player has nearly enclosed, by
  treating one- and two-tile gaps in their unit lines as closed, the way a
  Go player reads a framework."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.placement :as placement]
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

(defn- castle-of [state player]
  (some (fn [[c o]] (when (= o player) c)) (:castles state)))

(defn cut-map
  "Where one `rival` unit would cut `victim`'s units off from their castle.
  One Tarjan pass from the castle over the tiles that are not the rival's
  walls (its units, and structures supplying only it). Returns {:disc
  :cuts}: `disc` is each tile's DFS order (0 for tiles the castle cannot
  reach) and each cut [u lo hi] says that a unit on empty tile u severs the
  tiles whose disc lies in [lo, hi). Nil when the victim has no castle."
  [state victim rival]
  (when-let [home (castle-of state victim)]
    (let [b (:board state)
          w (long (:width b))
          h (long (:height b))
          n (* w h)
          units (:units state)
          supply? (supply-fn state)
          [hx hy] home
          root (+ hx (* w hy))
          wall (boolean-array n)
          open (boolean-array n)
          disc (long-array n)
          low (long-array n)
          size (long-array n)
          timer (volatile! 1)
          cuts (volatile! (transient []))
          neighbours (fn [i]
                       (let [x (rem i w) y (quot i w)]
                         (cond-> []
                           (> x 0) (conj (dec i))
                           (< x (dec w)) (conj (inc i))
                           (> y 0) (conj (- i w))
                           (< y (dec h)) (conj (+ i w)))))]
      (dotimes [i n]
        (let [c [(rem i w) (quot i w)]]
          (if-let [u (get units c)]
            (aset wall i (boolean (= rival (:owner u))))
            (do (aset wall i (boolean (and (not= i root) (supply? c rival) (not (supply? c victim)))))
                (aset open i (boolean (not (or (contains? (:buildings state) c)
                                               (contains? (:castles state) c)))))))))
      (letfn [(dfs [u parent]
                (let [t @timer]
                  (vreset! timer (inc t))
                  (aset disc u t) (aset low u t) (aset size u 1)
                  (doseq [v (neighbours u)
                          :when (and (not (aget wall v)) (not= v parent))]
                    (if (pos? (aget disc v))
                      (aset low u (min (aget low u) (aget disc v)))
                      (do (dfs v u)
                          (aset low u (min (aget low u) (aget low v)))
                          (aset size u (+ (aget size u) (aget size v)))
                          (when (and (not= u root) (aget open u) (>= (aget low v) (aget disc u)))
                            (vswap! cuts conj! [[(rem u w) (quot u w)]
                                                (aget disc v) (+ (aget disc v) (aget size v))])))))))]
        (dfs root -1))
      {:disc disc :width w :cuts (persistent! @cuts)})))

(defn- disc-of [{:keys [disc width]} [x y]]
  (aget ^longs disc (+ x (* (long width) y))))

(defn- cutting
  "Cut tiles in `cm` that sever tile `t`."
  [cm t]
  (let [d (disc-of cm t)]
    (if (zero? d)
      #{}
      (into #{} (keep (fn [[u lo hi]] (when (and (<= lo d) (< d hi)) u))) (:cuts cm)))))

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

(defn- rivals-of [state owner]
  (into #{} (comp (map :owner) (remove #{owner})) (vals (:units state))))

(defn group-safety
  "[{:owner :group :kills}] for the groups of `owners` (only the one
  holding `at`, when given): `kills` the empty tiles where one rival unit
  would cut the group off from its castle, so it dies."
  ([state owners] (group-safety state owners nil))
  ([state owners at]
   (let [units (:units state)
         groups (cond->> (owner-groups units (set owners))
                  at (filter (fn [[_ g]] (contains? g at))))
         maps (memoize (fn [owner] (keep #(cut-map state owner %) (rivals-of state owner))))]
     (vec
       (for [[owner g] groups]
         {:owner owner :group g
          :kills (into #{} (mapcat #(cutting % (first g))) (maps owner))})))))

(defn kill-tiles
  "{tile units} where `player` placing a unit cuts rival groups off, from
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
  "{coord {:size :kills}} for the group `player` would form by placing at
  each of `coords`: its size, and how many tiles a rival could take to cut
  it off from the castle. A unit on a cut tile removes that cut."
  [state player coords]
  (let [units (:units state)
        maps (keep #(cut-map state player %) (rivals-of state player))]
    (into {}
          (for [c coords]
            (let [group (placement/unit-group (assoc units c {:owner player}) c)]
              [c {:size (count group)
                  :kills (count (into #{} (mapcat #(disj (cutting % c) c)) maps))}])))))
