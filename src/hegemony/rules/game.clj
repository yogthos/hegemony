(ns hegemony.rules.game
  "Turn flow for two to four players: unit placement, captures, building
  control, income, scoring and victory. Buildings come with the map."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.regions :as regions]))

(defn players
  "Seats in this game, in turn order."
  [state]
  (or (:players state) [:red :blue]))

(defn active-players
  "Seats still in the game."
  [state]
  (into [] (remove (or (:out state) #{})) (players state)))

(defn opponents [state player]
  (into [] (remove #{player}) (active-players state)))

(defn strength [state player]
  (if (get-in state [:armed player]) 2 1))

(defn controlled-buildings
  "`player`'s working buildings of `kind`: those where their groups touching
  it are stronger than anyone else's. A tie works for nobody."
  [state player kind]
  (count (filter (fn [[coord {k :kind}]]
                   (and (= kind k)
                        (= player (get-in state [:analysis :buildings coord :owner]))))
                 (:buildings state))))

(defn unit-count [state player]
  (count (filter #(= player (:owner (val %))) (:units state))))

(def season-order [:spring :summer :autumn :winter])

(defn- season-config [state]
  (merge (:seasons board/default-config) (get-in state [:config :seasons])))

(defn season-rules [state] (:rules (season-config state)))

(defn season-at
  "The season of `round`."
  [state round]
  (nth season-order (mod (quot (dec round) (max 1 (:length (season-config state)))) 4)))

(defn season [state] (season-at state (get-in state [:turn :round] 1)))

(defn season-left
  "Rounds of the current season still to play, this one included."
  [state]
  (let [len (max 1 (:length (season-config state)))
        round (get-in state [:turn :round] 1)]
    (- len (mod (dec round) len))))

(defn income
  "Placements at the start of a turn. With :harvest seasons: one, plus one
  per farm (up to two) at the autumn harvest, plus one in winter for
  holding a lumber mill. Otherwise one, plus one while holding any farm."
  [state player]
  (let [held #(pos? (controlled-buildings state player %))]
    (if (= :harvest (season-rules state))
      (case (season state)
        :autumn (+ 1 (min 2 (controlled-buildings state player :farm)))
        :winter (if (held :lumber-mill) 2 1)
        1)
      (if (held :farm) 2 1))))

(defn- enclosed-buildings
  "Coords of the buildings inside `player`'s domains: the only buildings
  that score. Holding one from outside gives its buff, not points."
  [state player]
  (into #{}
        (comp (filter #(= player (:owner %)))
              (mapcat :structures)
              (filter #(contains? (:buildings state) %)))
        (get-in state [:analysis :domains])))

(defn domain-land
  "What a domain's land is worth: with a farm in it every grass tile is
  farmland (`farmland` each), with a lumber mill every woods tile is lumber
  (`lumber` each). Bare land, and land around a mine alone, is worth
  nothing."
  [state {:keys [tiles structures]}]
  (let [{:keys [farmland lumber]} (merge (:scoring board/default-config) (get-in state [:config :scoring]))
        kinds (into #{} (keep #(get-in state [:buildings % :kind])) structures)
        woods (get-in state [:board :woods] #{})
        open? (fn [c] (not (or (contains? (:buildings state) c) (contains? (:castles state) c))))
        terrain (get-in state [:board :terrain])]
    (+ (if (kinds :farm)
         (* farmland (count (filter #(and (open? %) (= :plain (terrain %)) (not (woods %))) tiles)))
         0)
       (if (kinds :lumber-mill)
         (* lumber (count (filter #(and (open? %) (woods %)) tiles)))
         0))))

(defn kills
  "Enemy units `player` has eliminated."
  [state player]
  (get-in state [:kills player] 0))

(defn score-parts
  "Where `player`'s points come from. :land is the farmland and lumber of
  their domains (see domain-land) plus their castle inside one;
  :buildings is each building inside their domains; :kills the enemy
  units they eliminated."
  [state player]
  (let [{:keys [building castle kill]}
        (merge (:scoring board/default-config) (get-in state [:config :scoring]))
        domains (filter #(= player (:owner %)) (get-in state [:analysis :domains]))
        castles (count (filter #(contains? (:castles state) %) (mapcat :structures domains)))]
    {:land (+ (reduce + 0 (map #(domain-land state %) domains))
              (* castle castles))
     :buildings (* building (count (enclosed-buildings state player)))
     :kills (* kill (kills state player))}))

(defn score
  "Points for `player`: the sum of score-parts."
  [state player]
  (reduce + 0 (vals (score-parts state player))))

(defn victory-points [state]
  (board/victory-points (:config state) (count (players state))))

(defn- armed-from
  "With :harvest seasons a mine arms its holder in spring and summer;
  otherwise holding a mine and a lumber mill arms all year."
  [state]
  (let [harvest? (= :harvest (season-rules state))
        forge? (#{:spring :summer} (season state))]
    (into {} (map (fn [p] [p (if harvest?
                               (boolean (and forge? (pos? (controlled-buildings state p :mine))))
                               (and (pos? (controlled-buildings state p :mine))
                                    (pos? (controlled-buildings state p :lumber-mill))))]))
          (players state))))

(defn- analyze [state units buildings]
  (regions/analyze (:board state) units buildings (:castles state {})
                   (:armed state) (set (active-players state))))

(defn recompute
  "Re-run control analysis using the current armament snapshot, then derive
  armament for the next action. One action of delay breaks the circle
  between strength, building control and armament."
  [state]
  (let [state' (assoc state :analysis (analyze state (:units state) (:buildings state)))]
    (assoc state' :armed (armed-from state'))))

(defn normalize
  "Fill keys that older saved states lack."
  [state]
  (let [ps (players state)]
    (cond-> (-> state
                (dissoc :walls :wall-tokens :revealed :tokens)
                (update :turn dissoc :structures-remaining))
      (nil? (:players state)) (assoc :players ps)
      (nil? (:castles state)) (assoc :castles {})
      ;; banked stores are gone: their season rules keep only the buffs
      (#{:both :stores} (get-in state [:config :seasons :rules]))
      (update-in [:config :seasons :rules] {:both :harvest :stores :off})
      (nil? (:out state)) (assoc :out #{}))))

(defn settle
  "Recompute until armament is stable (for loaded scenarios)."
  [state]
  (loop [s (recompute (normalize state)) n 0]
    (let [s' (recompute s)]
      (if (or (= (:armed s) (:armed s')) (>= n 4)) s' (recur s' (inc n))))))

(defn supply-fn [state]
  (regions/supply-fn (:buildings state) (get-in state [:analysis :buildings])
                     (:castles state {})))

(defn new-game [config seed]
  (let [generated (board/generate-board config seed)
        starts (:starts generated)
        ps (board/seats-for (:players config 2))
        first-units (into {} (map (fn [[p c]] [p (board/unit-start generated c)])) starts)]
    (settle
      {:config config
       :seed seed
       :board generated
       :players ps
       :castles (into {} (map (fn [[p c]] [c p])) starts)
       :out #{}
       :units (into {} (map (fn [[p c]] [c {:owner p}])) first-units)
       ;; a neutral building on every resource site
       :buildings (into {}
                        (keep (fn [[c t]] (when-let [kind (board/building-for t)]
                                            [c {:kind kind}])))
                        (:terrain generated))
       :armed (zipmap ps (repeat false))
       :analysis {}
       :turn {:player (:initial-player generated) :round 1 :placements-remaining 1}
       :history []
       :winner nil
       :victory nil})))

;; --- end of turn and victory -----------------------------------------------

(defn- index-of [xs x]
  (or (first (keep-indexed (fn [i y] (when (= x y) i)) xs)) -1))

(defn- turn-order
  "Active seats starting from the round's first player. With `:turn-order
  :alternate` the opener moves one seat on every round, so no seat keeps
  the first move; otherwise it is the game's first player, or whoever is
  behind once a year has turned."
  [state]
  (let [ps (players state)
        alternate? (= :alternate (get-in state [:config :turn-order]))
        initial (if alternate?
                  (get-in state [:board :initial-player])
                  (or (:lead state) (get-in state [:board :initial-player])))
        i (cond-> (max 0 (index-of ps initial))
            alternate? (-> (+ (dec (get-in state [:turn :round] 1))) (mod (count ps))))
        out (or (:out state) #{})]
    (into [] (remove out) (concat (drop i ps) (take i ps)))))

(defn- best
  "The single player with the most points among `candidates`, or :draw."
  [points candidates]
  (let [[[p a] [_ b]] (sort-by (comp - val) (select-keys points candidates))]
    (if (and b (= a b)) :draw p)))

(defn- round-result [state]
  (let [active (active-players state)
        points (into {} (map (fn [p] [p (score state p)])) active)
        threshold (victory-points state)
        dominant (filter #(>= (points %) threshold) active)]
    (cond
      (seq dominant) [(best points dominant) :domination]
      (empty? active) [:draw :elimination]
      (= 1 (count active)) [(first active) :elimination]
      (>= (get-in state [:turn :round]) (get-in state [:config :max-rounds]))
      [(best points active) :round-limit]
      :else nil)))

(defn- eliminate
  "Seats without a castle left with no units at the end of a round are
  out. (A seat with a castle is out only when the castle falls.) Castles
  of fallen seats remain as ruins that anyone may enclose."
  [state]
  (let [castled (set (vals (:castles state)))
        gone (filter #(and (not (castled %)) (zero? (unit-count state %))) (active-players state))]
    (if (seq gone)
      (recompute (update state :out (fnil into #{}) gone))
      state)))

(defn woods-shelter
  "How woods shelter units from the freeze: :unit (a unit standing in woods
  gets through), :group (it keeps its whole group warm) or :off."
  [state]
  (or (:woods-shelter (season-config state)) :off))

(defn- warmed?
  "Whether `group` gets through winter: it touches its owner's castle or,
  with woods sheltering groups, one of its units stands in woods."
  [state group]
  (let [owner (get-in state [:units (first group) :owner])
        woods (get-in state [:board :woods] #{})]
    (or (and (= :group (woods-shelter state)) (some woods group))
        (some #(= owner (get-in state [:castles %]))
              (mapcat #(board/neighbors (:board state) %) group)))))

(defn rounds-to-thaw
  "Rounds left before winter's freeze, this one included, or nil when
  winter supply is off."
  [state]
  (when (and (:winter-supply (season-config state))
             (not= :off (season-rules state)))
    (let [len (max 1 (:length (season-config state)))
          round (get-in state [:turn :round] 1)
          ;; the freeze comes at the end of every (4 * len)-th round
          year (* 4 len)]
      (inc (mod (- year (mod round year)) year)))))

(defn cold-units
  "With `:winter-supply` on, the units winter would take if it ended now:
  every group cut off from its castle, less any the woods shelter."
  [state]
  (if (rounds-to-thaw state)
    (let [woods (get-in state [:board :woods] #{})]
      (into #{} (comp (remove #(warmed? state %)) cat
                      (remove #(and (= :unit (woods-shelter state)) (woods %))))
            (placement/all-groups (:units state))))
    #{}))

(defn- year-lead
  "The seat to open the new year: whoever has the fewest points. A tie
  keeps the current opener."
  [state]
  (let [active (active-players state)
        points (into {} (map (fn [p] [p (score state p)])) active)
        low (reduce min (vals points))
        current (or (:lead state) (get-in state [:board :initial-player]))]
    (if (= low (get points current)) current (first (filter #(= low (points %)) active)))))

(defn- thaw
  "At the end of winter's last round, groups cut off from supply freeze and
  the player behind opens the new year."
  [state]
  (if (= 1 (rounds-to-thaw state))
    (let [cold (cold-units state)
          state' (if (seq cold)
                   (-> state
                       (update :units #(apply dissoc % cold))
                       (update :history conj [:freeze (into {} (map (fn [c] [c (get-in state [:units c :owner])])) cold)])
                       recompute)
                   state)]
      (assoc state' :lead (year-lead state')))
    state))

(defn end-turn [state]
  (if (:winner state)
    state
    (let [player (get-in state [:turn :player])
          order (turn-order state)
          completing-round? (= player (peek order))
          state' (cond-> (update state :history conj [:end-turn player])
                   completing-round? (-> eliminate thaw))
          result (when completing-round? (round-result state'))]
      (if result
        (assoc state' :winner (first result) :victory (second result))
        (let [round (get-in state [:turn :round])
              round' (cond-> round completing-round? inc)
              order' (turn-order (assoc-in state' [:turn :round] round'))
              idx (index-of order' player)
              next-player (if (and (not completing-round?) (>= idx 0) (< (inc idx) (count order')))
                            (nth order' (inc idx))
                            (first order'))
              ;; komi: every seat after the first gets extra placements on
              ;; its first turn
              bonus (if (and (= 1 round') (not= next-player (first order')))
                      (get-in state [:config :second-player-bonus] 0)
                      0)
              ;; a new round may bring a new season: re-derive armament first
              state'' (cond-> (assoc-in state' [:turn :round] round')
                        completing-round? recompute)]
          (assoc state'' :turn {:player next-player
                                :round round'
                                :placements-remaining (+ bonus (income state'' next-player))}))))))

(defn- finish-placement
  "Use up one placement; the turn ends with the last."
  [state]
  (let [state' (update-in state [:turn :placements-remaining] (fnil dec 1))]
    (if (pos? (get-in state' [:turn :placements-remaining]))
      {:state state' :turn-ended? false}
      {:state (end-turn state') :turn-ended? true})))

(defn- occupied? [state coord]
  (or (contains? (:units state) coord)
      (contains? (:buildings state) coord)
      (contains? (:castles state) coord)))

(defn- precheck [state coord]
  (cond
    (:winner state) :game-over
    (not (board/in-bounds? (:board state) coord)) :out-of-bounds
    (not (pos? (get-in state [:turn :placements-remaining] 1))) :no-placements
    (occupied? state coord) :occupied
    :else nil))

(defn- breach-check
  "Refuse acting inside another player's well-garrisoned domain."
  [state player coord]
  (when-not (regions/breach? (:board state) (:units state) (:analysis state)
                             #(strength state %) player coord)
    :garrisoned))

;; --- actions ---------------------------------------------------------------

(defn home
  "`player`'s castle, or nil."
  [state player]
  (some (fn [[c o]] (when (= o player) c)) (:castles state)))

(defn- resolve-captures
  "Apply captures after `player` changes the board to `units` and
  `buildings`. Every other player's losses go first, as in Go; then the
  player's own. A seat whose castle has no liberties left falls with all
  its units; otherwise groups without liberties die, as do units one rival
  has walled off from their castle. Checks the whole board, since a
  building changing hands can cost a distant group its liberty."
  [state units buildings player]
  (let [b (:board state)
        castles (:castles state {})
        active (set (active-players state))
        control-for (fn [us] (regions/building-control b us buildings #(strength state %)))
        owned (fn [us p] (into #{} (keep (fn [[c u]] (when (= p (:owner u)) c))) us))
        losses (fn [us p]
                 (let [control (control-for us)
                       supply? (regions/supply-fn buildings control castles)
                       ;; a ruin walls for nobody
                       structure-owner (fn [c] (or (active (get castles c)) (get-in control [c :owner])))
                       h (home state p)]
                   (if (placement/castle-fallen? b us supply? structure-owner p h)
                     {:fallen? true :dead (owned us p)}
                     {:dead (placement/dead-units b us supply? structure-owner p h)})))
        others (remove #{player} (active-players state))
        enemy (into {} (map (fn [p] [p (losses units p)])) others)
        enemy-dead (into #{} (mapcat :dead) (vals enemy))
        remaining (apply dissoc units enemy-dead)
        own (losses remaining player)]
    {:units (apply dissoc remaining (:dead own))
     :captured enemy-dead
     :fallen (into #{} (keep (fn [[p l]] (when (:fallen? l) p))) enemy)
     :own-dead (:dead own)
     :own-fallen? (:fallen? own)}))

(defn- fall
  "Seats in `fallen` are out; with one seat left it wins."
  [state fallen]
  (if (empty? fallen)
    state
    (let [state' (-> state
                     (update :out (fnil into #{}) fallen)
                     (update :history conj [:fall fallen]))
          active (active-players state')]
      (cond-> state'
        (= 1 (count active)) (assoc :winner (first active) :victory :elimination)))))

(defn place
  "Place the current player's unit at `coord`."
  [state coord]
  (let [player (get-in state [:turn :player])]
    (if-let [reason (or (precheck state coord) (breach-check state player coord))]
      {:ok? false :reason reason :state state}
      (let [result (resolve-captures state (assoc (:units state) coord {:owner player})
                                     (:buildings state) player)]
        (if (or (:own-fallen? result) (contains? (:own-dead result) coord))
          {:ok? false :reason :suicide :state state}
          (let [state' (-> state
                           (assoc :units (:units result))
                           (update :history conj [:place player coord (:captured result)])
                           (update-in [:kills player] (fnil + 0) (count (:captured result)))
                           (fall (:fallen result))
                           recompute)
                {:keys [state turn-ended?]} (if (:winner state')
                                              {:state state' :turn-ended? true}
                                              (finish-placement state'))]
            {:ok? true :state state :captured (:captured result) :fallen (:fallen result)
             :turn-ended? turn-ended?}))))))

(defn apply-action
  "[:place c] | [:end-turn] → result map with :state."
  [state [kind coord]]
  (case kind
    :place (place state coord)
    :end-turn {:ok? true :state (end-turn state) :turn-ended? true}
    {:ok? false :reason :unknown-action :state state}))
