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
    ;; the player's wall: their units, castle and the buildings they hold
    {:blocked? (fn [c] (or (= player (get-in units [c :owner])) (= player (get castles c))
                           (= player (get-in state [:analysis :buildings c :owner]))))
     :rival? (fn [c] (let [o (get-in units [c :owner])
                           k (get castles c)]
                       (or (and o (not= o player))
                           (and k (not= k player) (not (contains? out k))))))
     :structure? (fn [c] (or (contains? buildings c) (contains? castles c)))
     :empty? (fn [c] (not (or (contains? units c) (contains? buildings c)
                              (contains? castles c))))}))

(defn- land-value
  "What a piece of land would score as a domain, from its counts: grass
  is farmland with a farm in it, woods lumber with a mill, and each
  building scores itself (see game/domain-land)."
  [state grass woods farms mills mines]
  (let [{:keys [farmland lumber building]}
        (merge (:scoring board/default-config) (get-in state [:config :scoring]))]
    (+ (if (pos? farms) (* farmland grass) 0)
       (if (pos? mills) (* lumber woods) 0)
       (* building (+ farms mills mines)))))

(defn- tile-kinds
  "Per-tile counts closers and potential add up: [grass woods farm mill mine]."
  [state]
  (let [woods (get-in state [:board :woods] #{})
        terrain (get-in state [:board :terrain])
        buildings (:buildings state)
        castles (or (:castles state) {})]
    (fn [c]
      (if-let [k (get-in buildings [c :kind])]
        [0 0 (if (= :farm k) 1 0) (if (= :lumber-mill k) 1 0) (if (= :mine k) 1 0)]
        (cond
          (contains? castles c) [0 0 0 0 0]
          (woods c) [0 1 0 0 0]
          (= :plain (terrain c)) [1 0 0 0 0]
          :else [0 0 0 0 0])))))

;; aggregate fields per tile in closers: size, rivals, structures, then
;; the tile-kinds counts
(def ^:private fields 8)

(defn closers
  "{coord gain} for empty tiles where `player` placing a blocking piece
  splits a contested area so that a piece with a structure and no rival
  becomes a domain; gain is what that piece would score (land-value). One
  Tarjan pass over the tiles `player` does not block (array-backed: this
  runs at every node)."
  [state player]
  (let [b (:board state)
        w (long (:width b))
        h (long (:height b))
        n (* w h)
        {:keys [blocked? rival? structure? empty?]} (blocker-fns state player)
        kinds (tile-kinds state)
        coord (fn [i] [(rem i w) (quot i w)])
        blocked (boolean-array n)
        own (long-array (* n fields))
        disc (long-array n)
        low (long-array n)
        ;; subtree aggregates, and sums over children cut off at the node
        agg (long-array (* n fields))
        sep (long-array (* n fields))
        timer (volatile! 1)
        gain (volatile! (transient {}))
        ;; cuts found while walking one area; kept only if it is contested
        pending (volatile! [])
        add! (fn [^longs to i ^longs from j]
               (dotimes [f fields]
                 (aset to (+ (* i fields) f) (+ (aget to (+ (* i fields) f)) (aget from (+ (* j fields) f))))))
        piece (fn [^longs a i] (mapv #(aget a (+ (* i fields) %)) (range fields)))
        credit! (fn [u [size rivals structures grass woods farms mills mines]]
                  (when (and (pos? size) (zero? rivals) (pos? structures)
                             (empty? (coord u)))
                    (let [c (coord u)
                          v (land-value state grass woods farms mills mines)]
                      (when (pos? v)
                        (vswap! gain assoc! c (+ (get @gain c 0) v))))))
        neighbours (fn [i]
                     (let [x (rem i w) y (quot i w)]
                       (cond-> []
                         (> x 0) (conj (dec i))
                         (< x (dec w)) (conj (inc i))
                         (> y 0) (conj (- i w))
                         (< y (dec h)) (conj (+ i w)))))]
    (dotimes [i n]
      (let [c (coord i)
            vals (into [1 (if (rival? c) 1 0) (if (structure? c) 1 0)] (kinds c))]
        (aset blocked i (boolean (blocked? c)))
        (dotimes [f fields] (aset own (+ (* i fields) f) (long (nth vals f))))))
    (letfn [(dfs [u parent visited]
              (let [t @timer]
                (vreset! timer (inc t))
                (aset disc u t) (aset low u t)
                (add! agg u own u)
                (vswap! visited conj! u)
                (doseq [v (neighbours u)
                        :when (and (not (aget blocked v)) (not= v parent))]
                  (if (pos? (aget disc v))
                    (aset low u (min (aget low u) (aget disc v)))
                    (do (dfs v u visited)
                        (aset low u (min (aget low u) (aget low v)))
                        (add! agg u agg v)
                        (when (>= (aget low v) (aget disc u))
                          (add! sep u agg v)
                          (vswap! pending conj [u (piece agg v)])))))))]
      (dotimes [root n]
        (when (and (not (aget blocked root)) (zero? (aget disc root)))
          (let [visited (volatile! (transient []))]
            (vreset! pending [])
            (dfs root -1 visited)
            ;; only contested areas can yield a new domain by splitting; a
            ;; non-root cut vertex also leaves the root side as a piece
            (when (pos? (aget agg (+ (* root fields) 1)))
              (doseq [[u p] @pending]
                (credit! u p))
              (doseq [u (persistent! @visited)
                      :when (and (not= u root) (pos? (aget sep (* u fields))))]
                (credit! u (mapv (fn [f] (- (aget agg (+ (* root fields) f))
                                            (aget sep (+ (* u fields) f))
                                            (aget own (+ (* u fields) f))))
                                 (range fields)))))))))
    (persistent! @gain)))

(defn- gap?
  "Is empty tile `c` a one- or two-tile gap in a line of `player`'s
  blockers (units or the board edge) along x or y? Gaps in diagonal walls
  are the pockets' business (see `pockets`)."
  [b blocker? [x y]]
  (let [hit? (fn [c] (or (not (board/in-bounds? b c)) (blocker? c)))]
    (some (fn [[dx dy]]
            (let [at (fn [k] (hit? [(+ x (* k dx)) (+ y (* k dy))]))]
              ;; either tile of a two-tile gap counts, from both sides
              (or (and (at -1) (or (at 1) (at 2)))
                  (and (at 1) (at -2)))))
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

(defn- frameworks
  "Areas `player` has nearly enclosed: closed by their units and castle,
  the board edge and short gaps, holding no rival castle and at most two
  stray rival units (they can still be shut in and killed). Each as
  {:area :value :gaps}, `value` what it would score (land-value) less 30%
  per stray, `gaps` the gap tiles on its edge."
  [state player]
  (let [b (:board state)
        {:keys [blocked? rival?]} (blocker-fns state player)
        kinds (tile-kinds state)
        out (or (:out state) #{})
        rival-castle? (fn [c] (let [o (get (:castles state) c)] (and o (not= o player) (not (out o)))))
        gap-set (gaps state player)
        closed? #(or (blocked? %) (contains? gap-set %))]
    (keep (fn [area]
            (let [rivals (count (filter rival? area))]
              (when (and (<= rivals (min 2 (quot (count area) 25)))
                         (not-any? rival-castle? area))
                (let [[grass woods farms mills mines] (apply map + [0 0 0 0 0] (map kinds area))
                      v (* (- 1.0 (* 0.3 rivals)) (land-value state grass woods farms mills mines))]
                  (when (pos? v)
                    {:area area :value v
                     :gaps (into #{} (comp (mapcat #(board/neighbors b %)) (filter gap-set)) area)})))))
          (regions/components b closed?))))

(defn potential
  "What `player` has nearly enclosed would score (see frameworks)."
  [state player]
  (reduce + 0.0 (map :value (frameworks state player))))

(defn framework-gaps
  "{tile value}: gaps in `player`'s nearly closed walls, each worth the
  land it would let them wall off. A rival unit in any one of them breaks
  that wall."
  [state player]
  (reduce (fn [m {:keys [value gaps]}]
            (reduce #(update %1 %2 (fnil max 0.0) value) m gaps))
          {} (frameworks state player)))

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

;; --- territory ---------------------------------------------------------------

(defn severed-at
  "{tile tiles} where `player` placing a unit severs land from `victim`'s
  castle (every rival's, when no victim is given): the size of each piece
  one unit would wall off. That land can no longer hold the victim's units."
  ([state player]
   (apply merge-with + {} (map #(severed-at state player %) (rivals-of state player))))
  ([state player victim]
   (if-let [{:keys [cuts]} (cut-map state victim player)]
     (reduce (fn [m [u lo hi]] (update m u (fnil + 0) (- hi lo))) {} cuts)
     {})))

(defn- rival-walls
  "Tiles that block `player`: rival units, and structures supplying a rival
  but not them."
  [state supply? player]
  (let [units (:units state)
        rivals (rivals-of state player)]
    (fn [c]
      (if-let [u (get units c)]
        (not= player (:owner u))
        (and (not (supply? c player)) (some #(supply? c %) rivals))))))

(defn living-space
  "How many tiles `player`'s castle reaches without crossing a rival's
  walls: the land where their units can live. Nil without a castle."
  [state player]
  (when-let [home (castle-of state player)]
    (let [b (:board state)
          w (long (:width b))
          h (long (:height b))
          wall? (rival-walls state (supply-fn state) player)
          seen (boolean-array (* w h))
          [hx hy] home]
      (aset seen (+ hx (* w hy)) true)
      (loop [stack [(+ hx (* w hy))] n 1]
        (if-let [j (peek stack)]
          (let [j (long j) x (rem j w) y (quot j w)
                fresh (filterv (fn [i] (and (not (aget seen i))
                                            (not (wall? [(rem i w) (quot i w)]))))
                               (cond-> []
                                 (> x 0) (conj (dec j))
                                 (< x (dec w)) (conj (inc j))
                                 (> y 0) (conj (- j w))
                                 (< y (dec h)) (conj (+ j w))))]
            (doseq [i fresh] (aset seen i true))
            (recur (into (pop stack) fresh) (+ n (count fresh))))
          n)))))

(defn influence
  "{player tiles}: empty tiles strictly nearer (in steps over empty land)
  to one player's units and castle than to anyone else's, a Go player's
  rough territory count. One multi-source breadth-first pass."
  [state]
  (let [b (:board state)
        w (long (:width b))
        h (long (:height b))
        n (* w h)
        units (:units state)
        out (or (:out state) #{})
        sources (concat (map (fn [[c u]] [c (:owner u)]) units)
                        (remove (fn [[_ o]] (out o)) (:castles state)))
        players (vec (distinct (map second sources)))
        pid (zipmap players (range))
        ;; owner index per tile, -1 unclaimed, -2 contested
        owner (long-array n -1)
        dist (long-array n -1)
        blocked? (fn [c] (or (contains? units c) (contains? (:buildings state) c)
                             (contains? (:castles state) c)))
        idx (fn [[x y]] (+ x (* w y)))]
    (doseq [[c p] sources]
      (let [i (idx c)] (aset dist i 0) (aset owner i (long (pid p)))))
    (loop [frontier (mapv (comp idx first) sources)]
      (when (seq frontier)
        (let [nxt (volatile! (transient []))]
          (doseq [i frontier]
            (let [i (long i) x (rem i w) y (quot i w) o (aget owner i) d (aget dist i)]
              (doseq [j (cond-> []
                          (> x 0) (conj (dec i))
                          (< x (dec w)) (conj (inc i))
                          (> y 0) (conj (- i w))
                          (< y (dec h)) (conj (+ i w)))]
                (when-not (blocked? [(rem j w) (quot j w)])
                  (cond
                    (= -1 (aget dist j))
                    (do (aset dist j (inc d)) (aset owner j o) (vswap! nxt conj! j))
                    (and (= (aget dist j) (inc d)) (not= o (aget owner j)))
                    (aset owner j -2))))))
          (recur (persistent! @nxt)))))
    (let [counts (frequencies (for [i (range n)
                                    :let [o (aget owner i)]
                                    :when (and (>= o 0) (pos? (aget dist i)))]
                                o))]
      (into {} (map (fn [p] [p (get counts (pid p) 0)])) players))))

;; --- wall race ---------------------------------------------------------------

(defn wall-plan
  "`player`'s cheapest wall against `rival`: a chain of tiles across the
  band between the two castles, edge to edge (diagonal steps close a wall
  too), where the player's units, castle and held buildings cost nothing,
  an empty tile one unit, and anything else is in the way. Returns {:cost
  units-still-needed :path [empty tiles to fill]}, or nil when the castles
  are not opposite each other or no wall fits."
  [state player rival]
  (let [castle (castle-of state player)
        other (castle-of state rival)]
    (when (and castle other)
      (let [b (:board state)
            w (long (:width b))
            h (long (:height b))
            n (* w h)
            [px py] castle
            [rx ry] other
            ;; walls run across the axis on which the castles lie apart
            across? (>= (Math/abs (- py ry)) (Math/abs (- px rx)))
            [lo hi] (if across?
                      [(+ (min py ry) 4) (- (max py ry) 4)]
                      [(+ (min px rx) 4) (- (max px rx) 4)])
            units (:units state)
            cost (long-array n -1)]
        (when (<= lo hi)
          (dotimes [i n]
            (let [x (rem i w) y (quot i w) c [x y]
                  band (if across? y x)]
              (when (<= lo band hi)
                (aset cost i
                      (cond
                        (= player (get-in units [c :owner])) 0
                        (= player (get-in state [:analysis :buildings c :owner])) 0
                        (or (contains? units c) (contains? (:buildings state) c)
                            (contains? (:castles state) c)) -1
                        :else 1)))))
          (let [nbrs (fn [i]
                       (let [x (rem i w) y (quot i w)]
                         (for [dx [-1 0 1] dy [-1 0 1]
                               :when (not (and (zero? dx) (zero? dy)))
                               :let [nx (+ x dx) ny (+ y dy)]
                               :when (and (< -1 nx w) (< -1 ny h))]
                           (+ nx (* w ny)))))
                ;; cheapest cost from one edge to every tile, the tile's own
                ;; cost included (0-1 breadth-first)
                sweep (fn [edge?]
                        (let [dist (long-array n Long/MAX_VALUE)
                              starts (filter #(and (edge? %) (>= (aget cost %) 0)) (range n))]
                          (doseq [i starts] (aset dist i (aget cost i)))
                          (loop [now (vec (filter #(zero? (aget dist %)) starts))
                                 later (vec (filter #(= 1 (aget dist %)) starts))
                                 d 0]
                            (cond
                              (seq now)
                              (let [i (peek now)]
                                (if (> (aget dist i) d)
                                  (recur (pop now) later d)
                                  (let [[nw lt] (reduce (fn [[nw lt] j]
                                                          (let [cj (aget cost j)]
                                                            (if (and (>= cj 0) (< (+ d cj) (aget dist j)))
                                                              (do (aset dist j (+ d cj))
                                                                  (if (zero? cj) [(conj nw j) lt] [nw (conj lt j)]))
                                                              [nw lt])))
                                                        [(pop now) later] (nbrs i))]
                                    (recur nw lt d))))
                              (seq later) (recur later [] (inc d))
                              :else dist))))
                from-start (sweep (fn [i] (if across? (zero? (rem i w)) (zero? (quot i w)))))
                from-end (sweep (fn [i] (if across? (= (dec w) (rem i w)) (= (dec h) (quot i w)))))
                ends (filter #(and (if across? (= (dec w) (rem %1 w)) (= (dec h) (quot %1 w)))
                                   (< (aget from-start %) Long/MAX_VALUE))
                             (range n))]
            (when (seq ends)
              (let [best (reduce min (map #(aget from-start %) ends))]
                ;; every empty tile on some cheapest wall, so the answer does
                ;; not depend on which way the search ran
                {:cost best
                 :path (vec (for [i (range n)
                                  :when (= 1 (aget cost i))
                                  :when (< (aget from-start i) Long/MAX_VALUE)
                                  :when (< (aget from-end i) Long/MAX_VALUE)
                                  :when (= best (- (+ (aget from-start i) (aget from-end i)) 1))]
                              [(rem i w) (quot i w)]))}))))))))

;; --- pockets -----------------------------------------------------------------

(defn- pocket-kinds
  "Per tile, for `player` walling: 0 open (one unit fills it), 1 their
  wall, 2 a source (anyone else's unit or standing castle), 3 a building
  that can't be filled."
  ^bytes [state player]
  (let [b (:board state)
        w (long (:width b))
        n (* w (long (:height b)))
        units (:units state)
        castles (or (:castles state) {})
        out (or (:out state) #{})
        kind (byte-array n)]
    (dotimes [i n]
      (let [c [(rem i w) (quot i w)]
            o (get-in units [c :owner])
            k (get castles c)]
        (aset kind i
              (byte (cond
                      (= o player) 1
                      (and k (= k player)) 1
                      (= player (get-in state [:analysis :buildings c :owner])) 1
                      o 2
                      (and k (not (out k))) 2
                      k 1
                      (contains? (:buildings state) c) 3
                      :else 0)))))
    kind))

(defn- grid-nb [w n i]
  (let [x (rem i w)]
    (cond-> []
      (> x 0) (conj (dec i))
      (< x (dec w)) (conj (inc i))
      (>= i w) (conj (- i w))
      (< i (- n w)) (conj (+ i w)))))

(defn- dir-of
  "Index 0-3 of the step from tile i to its side neighbour j."
  ^long [w i j]
  (let [d (- j i)]
    (cond (= d -1) 0 (= d 1) 1 (neg? d) 2 :else 3)))

(defn- residual-search
  "One breadth-first search of the residual graph from the sources to
  tile `ti`. States: 2i into tile i, 2i+1 out of it. `net` holds the net
  flow from each tile to its four side neighbours (4i + direction).
  Returns the prev array; -2 marks a state not reached."
  ^ints [^bytes kind ^ints through ^ints net w n sources ti]
  (let [prev (int-array (* 2 n) -2)
        q (java.util.ArrayDeque.)
        visit! (fn [s from] (when (= -2 (aget prev s)) (aset prev s from) (.add q s)))]
    (doseq [s sources]
      (aset prev (inc (* 2 s)) -1)
      (.add q (inc (* 2 s))))
    (loop []
      (when-not (.isEmpty q)
        (let [v (long (.poll q))
              i (quot v 2)]
          (when-not (= v (* 2 ti))
            (if (even? v)
              (let [k (aget kind i)]
                ;; through the tile, if it has room
                (when (or (= k 3) (= k 2) (and (= k 0) (zero? (aget through i))))
                  (visit! (inc v) v))
                ;; back along flow that came in here
                (doseq [j (grid-nb w n i)]
                  (when (pos? (aget net (+ (* 4 j) (dir-of w j i)))) (visit! (inc (* 2 j)) v))))
              (do
                (doseq [j (grid-nb w n i)]
                  (when (not= 1 (aget kind j)) (visit! (* 2 j) v)))
                ;; undo flow through this tile
                (when (pos? (aget through i)) (visit! (dec v) v))))
            (recur)))))
    prev))

(defn- pocket-flow
  "Max-flow (capped at cap + 1) to target tile `ti`: [flow final-prev]."
  [kind w n sources ti cap]
  (let [through (int-array n)
        net (int-array (* 4 n))]
    (loop [f 0]
      (let [prev (residual-search kind through net w n sources ti)]
        (if (or (= -2 (aget prev (* 2 ti))) (> f cap))
          [f prev]
          (do
            (loop [v (* 2 ti)]
              (let [p (aget prev v)]
                (when (>= p 0)
                  (let [i (quot v 2) j (quot p 2)]
                    (if (= i j)
                      (aset through i (+ (aget through i) (if (odd? v) 1 -1)))
                      (let [a (+ (* 4 j) (dir-of w j i))
                            c (+ (* 4 i) (dir-of w i j))]
                        (aset net a (inc (aget net a)))
                        (aset net c (dec (aget net c))))))
                  (recur p))))
            (recur (inc f))))))))

(defonce ^:private pocket-cache (atom {}))

(defn pockets
  "The land `player` could wall off around each building nobody has
  walled in yet, and what it would take. For a target building, a vertex
  max-flow from every unit and castle not `player`'s to the building,
  moving through tiles' four sides: `player`'s units, castle and held
  buildings block, an empty tile carries one path (one unit fills it),
  another building any number (it can't be filled). The flow is the units
  still needed; the saturated tiles on the residual cut are where they
  go, and the tiles past them the pocket. Only targets costing at most
  `cap`; each as {:target :cost :cut #{tiles} :pocket #{tiles} :value
  :walls}, walls the pieces of `player`'s wall already around it (any
  lone building can be walled in from scratch: few walls, no threat),
  value as for frameworks (land-value of the pocket). Targets inside an
  earlier pocket share it."
  ([state player]
   ;; the search asks for the same position's pockets twice (candidates,
   ;; then its value): keep the last answer per player
   (let [k [(:units state) (:out state) (get-in state [:analysis :buildings])]
         [k' v] (get @pocket-cache player)]
     (if (and k' (identical? (first k) (first k')) (= k k'))
       v
       (let [v (pockets state player 4)]
         (swap! pocket-cache assoc player [k v])
         v))))
  ([state player cap]
   (let [b (:board state)
         w (long (:width b))
         n (* w (long (:height b)))
         kind (pocket-kinds state player)
         coord (fn [i] [(rem i w) (quot i w)])
         sources (filterv #(= 2 (aget kind %)) (range n))
         walled (into #{} (mapcat :tiles) (get-in state [:analysis :domains]))
         kinds (tile-kinds state)
         targets (sort (keep (fn [[c _]] (let [i (+ (first c) (* w (second c)))]
                                           (when (and (= 3 (aget kind i)) (not (walled c))) c)))
                             (:buildings state)))]
     (if (empty? sources)
       []
       (first
         (reduce (fn [[acc seen] t]
                   (if (seen t)
                     [acc seen]
                     (let [ti (+ (first t) (* w (second t)))
                           [flow prev] (pocket-flow kind w n sources ti cap)]
                       (if (> flow cap)
                         [acc seen]
                         (let [reach? (fn [i] (not= -2 (aget ^ints prev (* 2 i))))
                               cut (into #{} (comp (filter #(and (= 0 (aget kind %)) (reach? %)
                                                                 (= -2 (aget ^ints prev (inc (* 2 %))))))
                                                   (map coord))
                                         (range n))
                               pocket (into #{} (comp (filter #(and (not= 1 (aget kind %)) (not (reach? %))))
                                                      (map coord))
                                            (range n))
                               [grass woods farms mills mines] (apply map + [0 0 0 0 0] (map kinds pocket))]
                           [(conj acc {:target t :cost flow :cut cut :pocket pocket
                                       :value (land-value state grass woods farms mills mines)
                                       :walls (count (into #{} (comp (mapcat #(board/around b %))
                                                                     (filter #(= 1 (aget kind (+ (first %) (* w (second %)))))))
                                                           pocket))})
                            (into seen pocket)])))))
                 [[] #{}] targets))))))

(defn block-costs
  "{tile cost}: for each free tile among `tiles`, the units `owner` would
  still need to wall in `pocket`'s building after another player puts a
  unit there (capped at `cap` + 1). Lets the AI pick the placement that
  delays a rival's domain most: under corner walls plugging a gap often
  just moves the wall one tile in."
  [state owner {:keys [target]} tiles cap]
  (let [b (:board state)
        w (long (:width b))
        n (* w (long (:height b)))
        ^bytes kind (pocket-kinds state owner)
        sources (filterv #(= 2 (aget kind %)) (range n))
        ti (+ (first target) (* w (second target)))]
    (into {}
          (keep (fn [[x y :as c]]
                  (let [i (+ x (* w y))]
                    (when (= 0 (aget kind i))
                      (aset kind i (byte 2))
                      (let [[f] (pocket-flow kind w n (conj sources i) ti cap)]
                        (aset kind i (byte 0))
                        [c f])))))
          tiles)))
