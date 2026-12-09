(ns hegemony.ai.plan
  "Enclosure planning: the land a player could wall off, and the wall it
  would take, as one minimum cut.

  Every tile splits into an in and an out node joined by its fill cost: a
  free tile costs `lambda` points a unit (more where a rival is about as
  near: they can fill it first), the player's own wall nothing (it
  already blocks), anything that can't be filled more than any wall. Out
  nodes reach their four side neighbours, so a wall closes through
  diagonal steps, as domains do. The source feeds everything the player
  can't claim: rival units and castles and rival domains; a tile a
  rival's pieces are nearer costs for each step they are ahead. Each
  tile's in node pays the sink what the tile would score inside a
  domain, less when a rival is nearly as close. The minimum cut then
  maximises land walled off less lambda a unit, so a cheap diagonal
  across a rich corner beats a ring round a lone building. Cuts at a
  range of lambdas give walls from big to small; the plan is the one
  that wins the most of the points still needed soonest.

  Only pieces linked back to their castle claim land (see anchored)."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]))

(def ^:private scale
  "Capacities are integers: points times this."
  8)

(def ^:private inf 100000000)

(def ^:private default-lambda
  "Points a step of a rival's lead on a tile costs."
  2.5)

;; --- max flow (Dinic) --------------------------------------------------------

(defn- network [nodes edges]
  {:head (int-array nodes -1)
   :nxt (int-array (* 2 edges))
   :to (int-array (* 2 edges))
   :cap (int-array (* 2 edges))
   :m (int-array 1)})

(defn- edge! [{:keys [^ints head ^ints nxt ^ints to ^ints cap ^ints m]} u v c]
  (let [e (aget m 0)]
    (aset to e (int v)) (aset cap e (int c)) (aset nxt e (aget head u)) (aset head u (int e))
    (aset to (inc e) (int u)) (aset cap (inc e) (int 0)) (aset nxt (inc e) (aget head v))
    (aset head v (int (inc e)))
    (aset m 0 (int (+ e 2)))))

(defn- levels!
  "Breadth-first levels from `s` over edges with room; true when `t` is
  reached."
  [{:keys [^ints head ^ints nxt ^ints to ^ints cap]} ^ints level s t]
  (dotimes [i (alength level)] (aset level i (int -1)))
  (aset level s (int 0))
  (let [q (java.util.ArrayDeque.)]
    (.add q s)
    (loop []
      (when-not (.isEmpty q)
        (let [u (long (.poll q))]
          (loop [e (aget head u)]
            (when (>= e 0)
              (let [v (aget to e)]
                (when (and (pos? (aget cap e)) (neg? (aget level v)))
                  (aset level v (int (inc (aget level u))))
                  (.add q v)))
              (recur (aget nxt e)))))
        (recur)))
    (>= (aget level t) 0)))

(defn- push!
  "One augmenting path of the level graph from `u`, at most `f`: the flow
  pushed."
  [{:keys [^ints nxt ^ints to ^ints cap] :as g} ^ints level ^ints it u t f]
  (if (= u t)
    f
    (loop []
      (let [e (aget it u)]
        (if (neg? e)
          0
          (let [v (aget to e)
                d (if (and (pos? (aget cap e)) (= (aget level v) (inc (aget level u))))
                    (push! g level it v t (min f (aget cap e)))
                    0)]
            (if (pos? d)
              (do (aset cap e (int (- (aget cap e) d)))
                  (aset cap (bit-xor e 1) (int (+ (aget cap (bit-xor e 1)) d)))
                  d)
              (do (aset it u (aget nxt e))
                  (recur)))))))))

(defn- max-flow! [{:keys [^ints head] :as g} nodes s t]
  (let [level (int-array nodes)
        it (int-array nodes)]
    (loop []
      (when (levels! g level s t)
        (dotimes [i nodes] (aset it i (aget head i)))
        (loop []
          (when (pos? (push! g level it s t inf))
            (recur)))
        (recur)))))

(defn- reachable
  "Nodes the source still reaches over edges with room: the cut's near side."
  [{:keys [^ints head ^ints nxt ^ints to ^ints cap]} nodes s]
  (let [seen (boolean-array nodes)
        q (java.util.ArrayDeque.)]
    (aset seen s true)
    (.add q s)
    (loop []
      (when-not (.isEmpty q)
        (let [u (long (.poll q))]
          (loop [e (aget head u)]
            (when (>= e 0)
              (let [v (aget to e)]
                (when (and (pos? (aget cap e)) (not (aget seen v)))
                  (aset seen v true)
                  (.add q v)))
              (recur (aget nxt e)))))
        (recur)))
    seen))

;; --- the board as seen by one player -------------------------------------------

(defn- reach-distances
  "Steps to each tile, moving like a king, from the `seeds`."
  ^ints [w h seeds]
  (let [n (* w h)
        d (int-array n 9999)
        q (java.util.ArrayDeque.)]
    (doseq [i seeds] (aset d i (int 0)) (.add q i))
    (loop []
      (when-not (.isEmpty q)
        (let [i (long (.poll q))
              x (rem i w) y (quot i w)
              di (inc (aget d i))]
          (doseq [dx [-1 0 1] dy [-1 0 1]
                  :let [nx (+ x dx) ny (+ y dy)]
                  :when (and (< -1 nx w) (< -1 ny h))
                  :let [j (+ nx (* w ny))]
                  :when (> (aget d j) di)]
            (aset d j (int di))
            (.add q j)))
        (recur)))
    d))

(defn- anchored
  "The pieces of `players` that hold land: each castle, and the pieces
  reaching it in steps of at most two tiles through that player's own.
  A lone unit further out claims nothing: a wall can cut it off."
  [b piece-of castles players]
  (let [step (fn [[x y]] (for [dx (range -2 3) dy (range -2 3)
                               :let [c [(+ x dx) (+ y dy)]]
                               :when (board/in-bounds? b c)]
                           c))]
    (loop [seen (into #{} (keep (fn [[c p]] (when (and (players p) (= p (piece-of c))) c))) castles)
           frontier (seq seen)]
      (if (empty? frontier)
        seen
        (let [nxt (into #{} (comp (mapcat (fn [c] (let [p (piece-of c)]
                                                    (filter #(= p (piece-of %)) (step c)))))
                                  (remove seen))
                        frontier)]
          (recur (into seen nxt) (seq nxt)))))))

(defn- tiles
  "Per tile, for `player`: :kind (:own wall, :source, :fixed a building or
  ruin that can't be filled, :free) and :prize, the points it would score
  inside a domain. `extra` is {tile owner}: rival units to add."
  [state player extra]
  (let [b (:board state)
        w (long (:width b)) h (long (:height b)) n (* w h)
        units (:units state)
        castles (or (:castles state) {})
        out (or (:out state) #{})
        held (get-in state [:analysis :buildings])
        buildings (:buildings state)
        {:keys [farmland lumber building]} (merge (:scoring board/default-config) (get-in state [:config :scoring]))
        woods (get-in b [:woods] #{})
        terrain (:terrain b)
        domain-owner (fn [c] (some->> (get-in state [:analysis :domain-at c])
                                      (nth (get-in state [:analysis :domains]))
                                      :owner))
        coord (fn [i] [(rem i w) (quot i w)])
        own? (fn [c] (or (= player (get-in units [c :owner]))
                         (= player (get castles c))
                         (= player (get-in held [c :owner]))))
        rival? (fn [c] (or (let [o (get-in units [c :owner])] (and o (not= o player)))
                           (let [k (get castles c)] (and k (not= k player) (not (out k))))
                           (contains? extra c)))
        all (map coord (range n))
        idx (fn [[x y]] (+ x (* w y)))
        piece-of (fn [c] (or (get extra c)
                             (get-in units [c :owner])
                             (let [k (get castles c)] (when-not (out k) k))
                             (get-in held [c :owner])))
        d-own (reach-distances w h (map idx (anchored b piece-of castles #{player})))
        d-rival (reach-distances w h (map idx (anchored b piece-of castles
                                                        (disj (set (keep piece-of all)) player))))
        ;; land scores only with a farm (grass) or a mill (woods) inside:
        ;; count it near one nobody else has walled in
        near (fn [kind]
               (let [sites (filter (fn [[c bl]] (and (= kind (:kind bl))
                                                     (not (let [o (domain-owner c)] (and o (not= o player))))))
                                   buildings)]
                 (fn [c] (some (fn [[s _]] (<= (board/manhattan c s) 8)) sites))))
        farm-near (near :farm)
        mill-near (near :lumber-mill)]
    (mapv (fn [c]
            (let [i (idx c)
                  d (domain-owner c)
                  ;; how many steps sooner we reach it than a rival
                  margin (- (aget d-rival i) (aget d-own i))]
              (cond
                (own? c) {:kind :own :prize 0.0 :penalty 0.0 :reach 0}
                (or (rival? c) (and d (not= d player)))
                {:kind :source :prize 0.0 :penalty 0.0 :reach 0}
                :else
                (let [sure (min 1.0 (/ (+ 2.0 (max 0 margin)) 4.0))
                      prize (* sure (cond
                              (= d player) 0.0
                              (contains? buildings c) (double building)
                              (contains? castles c) 0.0
                              (woods c) (* lumber (if (mill-near c) 1.0 0.15))
                              (= :plain (terrain c)) (* farmland (if (farm-near c) 1.0 0.3))
                              :else 0.0))]
                  {:kind (if (or (contains? buildings c) (contains? castles c)) :fixed :free)
                   :prize prize
                   :reach (aget d-own i)
                   ;; a rival nearer it gets there first: claiming it
                   ;; means outpacing them
                   :penalty (if (neg? margin) (* default-lambda (- margin)) 0.0)
                   ;; a wall tile a rival is about as near to is one they
                   ;; can fill first: it costs more than a unit
                   :effort (if (neg? margin)
                             (+ 5.0 (* 2.0 (- margin)))
                             (+ 1.0 (/ 4.0 (* (inc margin) (inc margin)))))}))))
          all)))

(defn- side-neighbours [w n i]
  (let [x (rem i w)]
    (cond-> []
      (> x 0) (conj (dec i))
      (< x (dec w)) (conj (inc i))
      (>= i w) (conj (- i w))
      (< i (- n w)) (conj (+ i w)))))

(def ^:private overhead
  "Units added to a plan's effort for its :rate, points a unit."
  2.0)

(defn- solve
  "The minimum cut at `lambda` points a unit, over the tiles `ts`."
  [w n ts lambda]
  (let [nodes (+ 2 (* 2 n))
        s (* 2 n) t (inc s)
        g (network nodes (* 8 n))
        ]
    (dotimes [i n]
      (let [{:keys [kind prize penalty]} (nth ts i)
            in (* 2 i) out (inc in)]
        (when (pos? penalty)
          (edge! g s in (Math/round (* scale penalty))))
        (case kind
          :own nil
          :source (do (edge! g s in inf) (edge! g in out inf))
          :fixed (edge! g in out inf)
          :free (edge! g in out (Math/round (* scale lambda (:effort (nth ts i))))))
        (when (pos? prize) (edge! g in t (Math/round (* scale prize))))
        (when-not (= :own kind)
          (doseq [j (side-neighbours w n i)]
            (edge! g out (* 2 j) inf)))))
    (max-flow! g nodes s t)
    (let [^booleans seen (reachable g nodes s)
          coord (fn [i] [(rem i w) (quot i w)])
          claimed (filter #(and (not (aget seen (* 2 %))) (not= :own (:kind (nth ts %)))) (range n))
          wall (filter #(and (= :free (:kind (nth ts %)))
                             (aget seen (* 2 %)) (not (aget seen (inc (* 2 %)))))
                       (range n))
          ;; summed in whole scaled points, so a mirrored board adds up
          ;; the same whatever order its tiles come in
          value (/ (reduce + 0 (map #(let [{:keys [prize penalty]} (nth ts %)]
                                       (- (Math/round (* scale prize)) (Math/round (* scale penalty))))
                                    claimed))
                   (double scale))
          effort (/ (reduce + 0 (map #(Math/round (* 64.0 (:effort (nth ts %)))) wall)) 64.0)]
      {:claim (into #{} (map coord) claimed)
       :wall (into #{} (map coord) wall)
       :value value
       :cost (count wall)
       :effort effort
       :lambda lambda
       :net (- value (* lambda effort))})))

(defn- frontier
  "Every plan on the cut's frontier: as lambda rises the best cut walls
  less land with less wall, through a few breakpoints, found by cutting
  where the lines of two known plans cross (Eisner and Severance)."
  [w n ts]
  (let [cut #(solve w n ts %)
        line (fn [p l] (- (:value p) (* l (:effort p))))]
    (letfn [(between [a b depth]
              (if (or (zero? depth) (<= (- (:effort a) (:effort b)) 0.01))
                []
                (let [l (/ (- (:value a) (:value b)) (- (:effort a) (:effort b)))
                      c (cut l)]
                  (if (<= (line c l) (+ (line a l) 0.5))
                    []
                    (concat (between a c (dec depth)) [c] (between c b (dec depth)))))))]
      (let [lo (cut 0.5) hi (cut 40.0)]
        (concat [lo] (between lo hi 6) [hi])))))

(defn- need
  "Points `player` still needs to win: more land than that is worth
  nothing, so a smaller domain that gets there sooner is better."
  [state player]
  (max 1.0 (- (game/victory-points state) (game/score state player))))

(defn- worth-of [need income {:keys [value cost]}]
  (/ (min need (max 0.0 value)) (+ 1.0 (/ cost income))))

(defn- masked
  "`ts` with every tile outside `shape` given up to the rivals. A shape
  is nil (the whole board) or [corner d]: the tiles within d steps of a
  board corner, walled off by a diagonal."
  [w ts shape]
  (if-let [[corner d] shape]
    (vec (map-indexed (fn [i t]
                        (if (> (board/manhattan [(rem i w) (quot i w)] corner) d)
                          {:kind :source :prize 0.0 :penalty 0.0 :reach 0}
                          t))
                      ts))
    ts))

(defn- corner-shapes
  "Corners near `player`'s castle, walled off at, inside and beyond the
  diagonal through it: the cheapest big domains on the board, n units
  walling about n²/2 tiles."
  [state player]
  (let [b (:board state)
        home (game/home state player)]
    (when home
      (for [cx [0 (dec (:width b))] cy [0 (dec (:height b))]
            :let [corner [cx cy] d (board/manhattan home corner)]
            :when (<= d 14)
            dd [-3 0 3]]
        [corner (+ d dd)]))))

(def ^:private corner-rate
  "Points a unit a corner shape is cut at: the shape, not the rate,
  bounds it."
  2.0)

(defn- rated [goal income p]
  (assoc p :worth (worth-of goal income p)
         :rate (/ (max 0.0 (:value p)) (+ overhead (:effort p)))))

(declare best*)

(defn- best
  "The plan worth most (worth-of): points, up to what is needed to win,
  over the turns the wall takes. Cutting at one rate alone always
  prefers the richest land a unit, however big, and in a race to the
  victory points a smaller domain often wins sooner: so the frontier's
  plans are weighed against corners walled off by a diagonal. Each plan
  keeps its :shape and :lambda, for quick."
  [state player]
  (if (or (nil? (game/home state player)) (contains? (:out state) player))
    ;; land is held from a castle: without one there is nothing to plan
    {:claim #{} :wall #{} :value 0.0 :cost 0 :effort 0.0 :worth 0.0 :rate 0.0 :lambda 1.0 :net 0.0}
    (best* state player)))

(defn- best*
  [state player]
  (let [b (:board state)
        w (long (:width b)) n (* w (long (:height b)))
        ts (tiles state player {})
        goal (need state player)
        income (max 1 (game/income state player))
        plans (concat (map #(assoc % :shape nil) (frontier w n ts))
                      (for [shape (corner-shapes state player)]
                        (assoc (solve w n (masked w ts shape) corner-rate) :shape shape)))]
    (->> plans
         (map #(rated goal income %))
         (reduce (fn [acc r] (if (or (nil? acc) (> (:worth r) (:worth acc))) r acc)) nil))))

(defn- recut
  "`player`'s plan cut again in the shape and at the rate of `like`, with
  `extra` rival units: one cut, for positions near the one `like` came
  from."
  [state player like extra]
  (let [b (:board state)
        w (long (:width b)) n (* w (long (:height b)))]
    (rated (need state player) (max 1 (game/income state player))
           (assoc (solve w n (masked w (tiles state player extra) (:shape like)) (:lambda like))
                  :shape (:shape like)))))

(defonce ^:private cache (atom {}))

(defonce ^:private quick-cache (atom {}))

(defn- cached [store state player f]
  (let [k [(:units state) (:out state) (get-in state [:analysis :buildings])]
        [k' v] (get @store player)]
    (if (and k' (identical? (first k) (first k')) (= k k'))
      v
      (let [v (f)]
        (swap! store assoc player [k v])
        v))))

(defonce ^:private last-plan (atom {}))

(defn- remembered
  "The plan last chosen for `player` on this board (not a previous
  game's)."
  [state player]
  (let [[b p] (get @last-plan player)]
    (when (identical? b (:board state)) p)))

(defn plan
  "`player`'s best enclosure (see best): {:claim #{tiles} :wall #{free
  tiles still to fill} :value points :cost units :effort (units, a
  contested tile counting more) :rate points a unit of effort :worth
  :shape :lambda :net}. The claim may be several areas. The last answer
  per player is kept (the search asks about one position several
  times), and remembered for quick."
  [state player]
  (cached cache state player
          #(let [p (best state player)
                 ;; keep building the wall already begun unless another
                 ;; is clearly better: switching wastes the units laid
                 old (when-let [like (remembered state player)]
                       (recut state player like {}))
                 p (if (and old (seq (:claim old)) (>= (:worth old) (* 0.85 (:worth p))))
                     old
                     p)]
             (swap! last-plan assoc player [(:board state) p])
             p)))

(defn quick
  "`player`'s plan in the shape and at the rate last chosen by plan (one
  cut instead of a dozen): for positions inside a search."
  [state player]
  (if-let [like (remembered state player)]
    (cached quick-cache state player #(recut state player like {}))
    (plan state player)))

(defn worth
  "A plan's points, up to what its player needs to win, over the turns
  its wall still takes at their income."
  [p]
  (:worth p 0.0))

(defn block-gains
  "{tile points}: how much worth (see worth) `owner`'s plan loses when the
  player to move puts a unit on each free tile among `tiles`."
  [state owner tiles]
  (let [p (plan state owner)
        before (worth p)
        mover (get-in state [:turn :player])
        free? (fn [c] (not (or (contains? (:units state) c) (contains? (:buildings state) c)
                               (contains? (:castles state) c))))]
    (into {}
          (keep (fn [c]
                  (when (free? c)
                    [c (max 0.0 (- before (worth (recut state owner p {c mover}))))])))
          tiles)))
