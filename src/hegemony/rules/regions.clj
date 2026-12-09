(ns hegemony.rules.regions
  "Correlation of forces and domains.

  Force is the sum of the strengths of a player's units in groups that
  touch a building (orthogonally): a unit beside it brings every unit
  connected to it. The strictly greatest force controls the building and
  gets its buff. A tie controls nothing.

  Land is scored by domains, after Klaus Teuber's Domaine. For a player P,
  take the connected areas of tiles that hold neither P's units, nor P's
  castle, nor a building P holds (those stand in P's wall).
  Such an area is a domain of P when it holds no other player's units, no
  other active player's castle, at least one structure (a building in it,
  or P's castle or a building P holds on its edge) and at least one of P's
  units borders it. A domain belongs to P
  whole, at any size, together with the units bordering it, corners
  included (its members).

  Members whose eight neighbours all lie in the domain or in P's units are
  its garrison; the rest are its outer wall. Another player may
  only enter a domain when the strength of their units pressing on its
  members exceeds the garrison's (see `breach?`)."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.placement :as placement]))

(defn- force-of [units strength coords]
  (reduce (fn [forces coord]
            (if-let [owner (get-in units [coord :owner])]
              (update forces owner (fnil + 0) (strength owner))
              forces))
          {}
          coords))

(defn- winner
  "The player with the strictly greatest positive force, if any."
  [forces]
  (let [[[p f] [_ g]] (sort-by (comp - val) forces)]
    (when (and p (pos? f) (or (nil? g) (> f g))) p)))

(defn building-control
  "{coord {:owner player-or-nil :forces {player n}}} for every building.
  A unit beside a building brings its whole group: every unit connected to
  it counts, each once."
  [board units buildings strength]
  (let [group-of (into {} (for [g (placement/all-groups units) c g] [c g]))]
    (into {}
          (map (fn [[coord _]]
                 (let [touching (into #{} (mapcat #(get group-of %)) (board/neighbors board coord))
                       forces (force-of units strength touching)]
                   [coord {:owner (winner forces) :forces forces}])))
          buildings)))

(defn supply-fn
  "Liberty predicate for placement/liberties: plain ground supplies
  everyone, a building only its controller, a castle only its owner."
  ([buildings control] (supply-fn buildings control {}))
  ([buildings control castles]
   (fn [coord owner]
     (cond
       (contains? castles coord) (= owner (get castles coord))
       (contains? buildings coord) (= owner (get-in control [coord :owner]))
       :else true))))

(defn components
  "Connected areas of tiles that are not `blocked?`, as sets of coords.
  Array-backed: this runs for every player on every action."
  [board blocked?]
  (let [w (long (:width board))
        h (long (:height board))
        n (* w h)
        ;; 0 unvisited, 1 seen or blocked
        seen (byte-array n)]
    (loop [i 0
           regions (transient [])]
      (if (= i n)
        (persistent! regions)
        (if (or (= 1 (aget seen i))
                (blocked? [(rem i w) (quot i w)]))
          (do (aset seen i (byte 1))
              (recur (inc i) regions))
          (let [region (loop [stack [i]
                              region (transient #{})]
                         (if (empty? stack)
                           (persistent! region)
                           (let [j (long (peek stack))
                                 x (rem j w)
                                 y (quot j w)
                                 stack (pop stack)]
                             (if (and (zero? (aget seen j)) (not (blocked? [x y])))
                               (do (aset seen j (byte 1))
                                   (recur (cond-> stack
                                            (> x 0) (conj (dec j))
                                            (< x (dec w)) (conj (inc j))
                                            (> y 0) (conj (- j w))
                                            (< y (dec h)) (conj (+ j w)))
                                          (conj! region [x y])))
                               (recur stack region)))))]
            (recur (inc i) (conj! regions region))))))))

(def ^:private ring8 [[-1 -1] [0 -1] [1 -1] [-1 0] [1 0] [-1 1] [0 1] [1 1]])

(defn- around [board [x y]]
  (into [] (comp (map (fn [[dx dy]] [(+ x dx) (+ y dy)]))
                 (filter #(board/in-bounds? board %)))
        ring8))

(defn- player-regions
  "Every area of the board as seen by `player`, with why it is or is not a
  domain."
  [board units buildings castles control active player]
  (let [;; a player's castle, and a building they hold, stand in their wall
        ;; like one of their units (as in the cut-off rule)
        own? #(or (= player (get-in units [% :owner]))
                  (= player (get castles %))
                  (= player (get-in control [% :owner])))]
    (for [tiles (components board own?)]
      (let [foreign-unit? (some #(let [o (get-in units [% :owner])]
                                   (and o (not= o player)))
                                tiles)
            foreign-castle? (some #(let [o (get castles %)]
                                     (and o (not= o player) (contains? active o)))
                                  tiles)
            ;; members only matter for areas free of rivals
            members (if foreign-unit?
                      #{}
                      (into #{} (comp (mapcat #(around board %)) (filter own?)) tiles))
            ;; buildings inside, and the owner's castle and held buildings
            ;; on its edge
            structures (into (filterv #(or (contains? buildings %) (contains? castles %)) tiles)
                             (filter #(or (= player (get castles %)) (contains? buildings %)))
                             members)
            reason (cond foreign-unit? :contested
                         foreign-castle? :foreign-castle
                         (empty? structures) :no-structure
                         (empty? members) :no-border
                         :else :domain)
            garrison (when (= :domain reason)
                       (into #{}
                             (filter (fn [m] (and (get units m)
                                                  (every? #(or (contains? tiles %) (own? %))
                                                          (around board m)))))
                             members))]
        {:owner (when (= :domain reason) player)
         :player player
         :reason reason
         :tiles tiles
         :members members
         :garrison garrison
         :structures structures}))))

(defn analyze
  "Full control analysis. `armed` is {player bool}: armed units count 2;
  `active` is the set of players still in the game.

  :control maps every tile to the player scoring it (nil for nobody):
  domain tiles and members, plus buildings outside any domain for whoever
  controls them by force. :buildings gives each building's controller by
  force (who gets its buff) and whether it lies in a domain. :domains lists
  the domains, :regions every area examined (for explanations and the AI),
  :domain-at indexes domain tiles."
  [board units buildings castles armed active]
  (let [strength (fn [player] (if (get armed player) 2 1))
        by-force (building-control board units buildings strength)
        regions (vec (mapcat #(player-regions board units buildings castles by-force active %)
                             active))
        domains (filterv :owner regions)
        domain-at (into {} (for [[i d] (map-indexed vector domains) c (:tiles d)] [c i]))
        owner-at (fn [c] (some->> (domain-at c) (nth domains) :owner))
        buildings-ctl (into {}
                            (map (fn [[c ctl]]
                                   [c (cond-> ctl (owner-at c) (assoc :domain? true))]))
                            by-force)
        control (-> (into {} (map (fn [c] [c nil])) (board/coords board))
                    (into (keep (fn [[c {:keys [owner]}]] (when owner [c owner]))) buildings-ctl)
                    (into (for [d domains c (concat (:tiles d) (:members d))] [c (:owner d)])))]
    {:control control
     :domains domains
     :domain-at domain-at
     :regions regions
     :buildings buildings-ctl}))

(defn domain-at
  "The domain containing tile `coord`, if any."
  [analysis coord]
  (some->> (get-in analysis [:domain-at coord]) (nth (:domains analysis))))

(defn garrison-strength [domain strength]
  (* (count (:garrison domain)) (strength (:owner domain))))

(defn siege-strength
  "Strength of `player`'s units pressing on the members of `domain`."
  [board units domain player strength]
  (* (strength player)
     (count (into #{}
                  (comp (mapcat #(board/neighbors board %))
                        (filter #(= player (get-in units [% :owner]))))
                  (:members domain)))))

(defn breach?
  "May `player` act on tile `coord`? Always, unless it lies in another
  player's domain whose garrison is at least as strong as the siege."
  [board units analysis strength player coord]
  (let [d (domain-at analysis coord)]
    (or (nil? d)
        (= player (:owner d))
        (> (siege-strength board units d player strength)
           (garrison-strength d strength)))))
