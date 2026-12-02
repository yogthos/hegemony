(ns hegemony.rules.game
  "Turn flow for two to four players: unit, building and wall placement,
  domain expansion, income, scoring and victory."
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

(defn other-player
  "The next seat after `player` (the opponent in a two-player game)."
  [player]
  (case player :red :blue :blue :red :green :yellow :yellow :green))

(defn strength [state player]
  (if (get-in state [:armed player]) 2 1))

(defn controlled-buildings
  "`player`'s buildings of `kind` that work: those inside one of their
  domains. A building held only by force scores its tile but gives no buff."
  [state player kind]
  (count (filter (fn [[coord {k :kind}]]
                   (and (= kind k)
                        (= player (:owner (regions/domain-at (:analysis state) coord)))))
                 (:buildings state))))

(defn controlled-count
  "Tiles scoring for `player`."
  [state player]
  (count (filter #(= player (val %)) (get-in state [:analysis :control]))))

(defn unit-count [state player]
  (count (filter #(= player (:owner (val %))) (:units state))))

(defn income
  "Placements at the start of a turn: one, plus one while holding any farm
  (farms do not stack, like the mine-and-mill armament)."
  [state player]
  (if (pos? (controlled-buildings state player :farm)) 2 1))

(defn score
  "Points for `player`: every tile scoring for them (forests worth more),
  plus each structure inside their domains, plus a monopoly bonus for each
  building kind they hold enough of inside their domains."
  [state player]
  (let [{:keys [forest building castle monopoly monopoly-size]}
        (merge (:scoring board/default-config) (get-in state [:config :scoring]))
        terrain (get-in state [:board :terrain])
        tiles (keep (fn [[c o]] (when (= player o) c)) (get-in state [:analysis :control]))
        land (reduce + 0 (map #(if (= :forest (terrain %)) forest 1) tiles))
        domains (filter #(= player (:owner %)) (get-in state [:analysis :domains]))
        structures (mapcat :structures domains)
        kinds (keep #(get-in state [:buildings % :kind]) structures)
        castles (count (filter #(contains? (:castles state) %) structures))
        sets (count (filter #(>= % monopoly-size) (vals (frequencies kinds))))]
    (+ land (* building (count kinds)) (* castle castles) (* monopoly sets))))

(defn monopolies
  "Building kinds `player` holds a monopoly of."
  [state player]
  (let [size (or (get-in state [:config :scoring :monopoly-size])
                 (get-in board/default-config [:scoring :monopoly-size]))
        domains (filter #(= player (:owner %)) (get-in state [:analysis :domains]))
        kinds (keep #(get-in state [:buildings % :kind]) (mapcat :structures domains))]
    (set (keep (fn [[k n]] (when (>= n size) k)) (frequencies kinds)))))

(defn victory-points [state]
  (board/victory-points (:config state) (count (players state))))

(defn- armed-from [state]
  (into {} (map (fn [p] [p (and (pos? (controlled-buildings state p :mine))
                                (pos? (controlled-buildings state p :lumber-mill)))]))
        (players state)))

(defn- analyze [state units buildings walls]
  (regions/analyze (:board state) units buildings (:castles state {}) walls
                   (:armed state) (set (active-players state))))

(defn recompute
  "Re-run control analysis using the current armament snapshot, then derive
  armament for the next action. One action of delay breaks the circle
  between strength, building control and armament."
  [state]
  (let [state' (assoc state :analysis (analyze state (:units state) (:buildings state)
                                               (:walls state #{})))]
    (assoc state' :armed (armed-from state'))))

(defn normalize
  "Fill keys that older saved states lack."
  [state]
  (let [ps (players state)
        walls-each (get-in state [:config :wall-tokens]
                           (:wall-tokens board/default-config))]
    (cond-> state
      (nil? (:players state)) (assoc :players ps)
      (nil? (:castles state)) (assoc :castles {})
      (nil? (:walls state)) (assoc :walls #{})
      (nil? (:out state)) (assoc :out #{})
      (nil? (:wall-tokens state)) (assoc :wall-tokens (zipmap ps (repeat walls-each))))))

(defn settle
  "Recompute until armament is stable (for loaded scenarios)."
  [state]
  (loop [s (recompute (normalize state)) n 0]
    (let [s' (recompute s)]
      (if (or (= (:armed s) (:armed s')) (>= n 4)) s' (recur s' (inc n))))))

(defn supply-fn [state]
  (regions/supply-fn (:buildings state) (get-in state [:analysis :buildings])
                     (:castles state {}) (:walls state #{})))

(defn new-game [config seed]
  (let [generated (board/generate-board config seed)
        radius (:reveal-radius config)
        starts (:starts generated)
        ps (board/seats-for (:players config 2))
        first-units (into {} (map (fn [[p c]] [p (board/unit-start generated c)])) starts)]
    (settle
      {:config config
       :seed seed
       :board generated
       :players ps
       :castles (into {} (map (fn [[p c]] [c p])) starts)
       :walls #{}
       :out #{}
       :units (into {} (map (fn [[p c]] [c {:owner p}])) first-units)
       :buildings {}
       ;; the board is open unless :fog? is set
       :revealed (into {} (map (fn [p]
                                 [p (if (:fog? config)
                                      (as-> #{} r
                                        (placement/reveal-around generated r (starts p) radius)
                                        (placement/reveal-around generated r (first-units p) radius))
                                      (set (board/coords generated)))]))
                       ps)
       :tokens (zipmap ps (repeat (:building-tokens config)))
       :wall-tokens (zipmap ps (repeat (:wall-tokens config)))
       :armed (zipmap ps (repeat false))
       :analysis {}
       :turn {:player (:initial-player generated) :round 1 :placements-remaining 1
              :structures-remaining 1}
       :history []
       :winner nil
       :victory nil})))

;; --- end of turn and victory -----------------------------------------------

(defn- index-of [xs x]
  (or (first (keep-indexed (fn [i y] (when (= x y) i)) xs)) -1))

(defn- turn-order
  "Active seats starting from the round's first player."
  [state]
  (let [ps (players state)
        initial (get-in state [:board :initial-player])
        i (max 0 (index-of ps initial))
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
  "Seats left with no units at the end of a round are out; their castles
  remain as ruins that anyone may enclose."
  [state]
  (let [gone (filter #(zero? (unit-count state %)) (active-players state))]
    (if (seq gone)
      (recompute (update state :out (fnil into #{}) gone))
      state)))

(defn end-turn [state]
  (if (:winner state)
    state
    (let [player (get-in state [:turn :player])
          order (turn-order state)
          completing-round? (= player (peek order))
          state' (cond-> (update state :history conj [:end-turn player])
                   completing-round? eliminate)
          result (when completing-round? (round-result state'))]
      (if result
        (assoc state' :winner (first result) :victory (second result))
        (let [order' (turn-order state')
              idx (index-of order' player)
              next-player (if (and (not completing-round?) (>= idx 0) (< (inc idx) (count order')))
                            (nth order' (inc idx))
                            (first order'))
              round (get-in state [:turn :round])
              round' (cond-> round completing-round? inc)
              ;; komi: every seat after the first gets extra placements on
              ;; its first turn
              bonus (if (and (= 1 round') (not= next-player (first order')))
                      (get-in state [:config :second-player-bonus] 0)
                      0)]
          (assoc state' :turn {:player next-player
                               :round round'
                               :placements-remaining (+ bonus (income state' next-player))
                               :structures-remaining 1}))))))

(defn- structure-left?
  "Can the current player still take a structure action (build, wall or
  expand)? With no buildings or walls in hand an expand is still possible,
  but it does not hold the turn open: expand before the last unit."
  [state]
  (let [player (get-in state [:turn :player])]
    (and (pos? (get-in state [:turn :structures-remaining] 0))
         (or (pos? (get-in state [:tokens player] 0))
             (pos? (get-in state [:wall-tokens player] 0))))))

(defn- finish-action
  "Use up one action from `slot` (:placements-remaining for a unit,
  :structures-remaining for a build, wall or expand); the turn ends when
  nothing is left to do."
  [state slot]
  (let [state' (update-in state [:turn slot] (fnil dec 1))]
    (if (or (pos? (get-in state' [:turn :placements-remaining]))
            (structure-left? state'))
      {:state state' :turn-ended? false}
      {:state (end-turn state') :turn-ended? true})))

(defn- occupied? [state coord]
  (or (contains? (:units state) coord)
      (contains? (:buildings state) coord)
      (contains? (:castles state) coord)
      (contains? (:walls state) coord)))

(defn- precheck [state coord slot]
  (cond
    (:winner state) :game-over
    (not (board/in-bounds? (:board state) coord)) :out-of-bounds
    (not (pos? (get-in state [:turn slot] 1)))
    (if (= slot :placements-remaining) :no-placements :no-structure-action)
    (occupied? state coord) :occupied
    :else nil))

(defn- breach-check
  "Refuse acting inside another player's well-garrisoned domain."
  [state player coord]
  (when-not (regions/breach? (:board state) (:units state) (:analysis state)
                             #(strength state %) player coord)
    :garrisoned))

;; --- actions ---------------------------------------------------------------

(defn- resolve-captures
  "Apply captures after `player` changes the board to `units`, `buildings`
  and `walls`. Every other player's dead groups go first, as in Go; then
  the player's own. Checks the whole board, since a building changing
  hands can cost a distant group its liberty."
  ([state units buildings player] (resolve-captures state units buildings (:walls state #{}) player))
  ([state units buildings walls player]
   (let [b (:board state)
         limit (get-in state [:config :open-region-limit])
         castles (:castles state {})
         supply-for (fn [us] (regions/supply-fn buildings
                                                (regions/building-control
                                                  b us buildings #(strength state %))
                                                castles walls))
         others (remove #{player} (players state))
         enemy-dead (into #{} (mapcat #(placement/dead-units b units (supply-for units) % limit))
                          others)
         remaining (apply dissoc units enemy-dead)
         own-dead (placement/dead-units b remaining (supply-for remaining) player limit)]
     {:units (apply dissoc remaining own-dead)
      :captured enemy-dead
      :own-dead own-dead})))

(defn- reveal [state player coord]
  (update-in state [:revealed player]
             #(placement/reveal-around (:board state) % coord
                                       (get-in state [:config :reveal-radius]))))

(defn place
  "Place the current player's unit at `coord`."
  [state coord]
  (let [player (get-in state [:turn :player])]
    (if-let [reason (or (precheck state coord :placements-remaining) (breach-check state player coord))]
      {:ok? false :reason reason :state state}
      (let [result (resolve-captures state (assoc (:units state) coord {:owner player})
                                     (:buildings state) player)]
        (if (contains? (:own-dead result) coord)
          {:ok? false :reason :suicide :state state}
          (let [state' (-> state
                           (assoc :units (:units result))
                           (reveal player coord)
                           (update :history conj [:place player coord (:captured result)])
                           recompute)
                {:keys [state turn-ended?]} (finish-action state' :placements-remaining)]
            {:ok? true :state state :captured (:captured result) :turn-ended? turn-ended?}))))))

(defn build
  "Spend a building token on a revealed tile; terrain decides the building."
  [state coord]
  (let [player (get-in state [:turn :player])]
    (if-let [reason (or (precheck state coord :structures-remaining)
                        (when-not (pos? (get-in state [:tokens player])) :no-tokens)
                        (when-not (contains? (get-in state [:revealed player]) coord) :hidden)
                        (breach-check state player coord))]
      {:ok? false :reason reason :state state}
      (let [b (:board state)
            kind (board/building-for (get-in b [:terrain coord]))
            buildings (assoc (:buildings state) coord {:kind kind :builder player})
            result (resolve-captures state (:units state) buildings player)]
        ;; a building that would choke the builder's own units is refused
        (if (seq (:own-dead result))
          {:ok? false :reason :suicide :state state}
          (let [state' (-> state
                           (assoc :units (:units result) :buildings buildings)
                           (update-in [:tokens player] dec)
                           (update :history conj [:build player coord kind (:captured result)])
                           recompute)
                {:keys [state turn-ended?]} (finish-action state' :structures-remaining)]
            {:ok? true :state state :kind kind :captured (:captured result)
             :turn-ended? turn-ended?}))))))

(defn wall
  "Spend a wall token on a revealed tile outside every domain. Walls are
  neutral: they close an area for whoever borders it, and they give no
  liberty to anyone."
  [state coord]
  (let [player (get-in state [:turn :player])]
    (if-let [reason (or (precheck state coord :structures-remaining)
                        (when-not (pos? (get-in state [:wall-tokens player] 0)) :no-walls)
                        (when-not (contains? (get-in state [:revealed player]) coord) :hidden)
                        (when (regions/domain-at (:analysis state) coord) :in-domain))]
      {:ok? false :reason reason :state state}
      (let [walls (conj (:walls state #{}) coord)
            result (resolve-captures state (:units state) (:buildings state) walls player)]
        (if (seq (:own-dead result))
          {:ok? false :reason :suicide :state state}
          (let [state' (-> state
                           (assoc :units (:units result) :walls walls)
                           (update-in [:wall-tokens player] dec)
                           (update :history conj [:wall player coord (:captured result)])
                           recompute)
                {:keys [state turn-ended?]} (finish-action state' :structures-remaining)]
            {:ok? true :state state :captured (:captured result) :turn-ended? turn-ended?}))))))

(defn expansions
  "Ways `player` can expand onto `coord`: one of their domain's members
  beside it steps out onto it, and the tile it leaves joins the domain.
  Returns [{:from :state :captured :gain}] for moves that keep the player's
  own units alive and raise their score, best first."
  [state player coord]
  (let [b (:board state)
        units (:units state)
        domains (filter #(= player (:owner %)) (get-in state [:analysis :domains]))
        before (score state player)]
    (->> (for [from (board/neighbors b coord)
               :when (= player (get-in units [from :owner]))
               :when (some #(and (contains? (:members %) from)
                                 (not (contains? (:tiles %) coord)))
                           domains)
               :let [moved (-> units (dissoc from) (assoc coord {:owner player}))
                     result (resolve-captures state moved (:buildings state) player)]
               :when (empty? (:own-dead result))
               :let [s' (recompute (assoc state :units (:units result)))
                     gain (- (score s' player) before)]
               :when (pos? gain)]
           {:from from :state s' :captured (:captured result) :gain gain})
         (sort-by (fn [e] [(- (:gain e)) (:from e)])))))

(defn expand
  "Grow one of the current player's domains onto `coord` (Domaine's Expand):
  a member of the domain beside `coord` moves onto it."
  [state coord]
  (let [player (get-in state [:turn :player])]
    (if-let [reason (or (precheck state coord :structures-remaining)
                        (when-not (contains? (get-in state [:revealed player]) coord) :hidden)
                        (breach-check state player coord))]
      {:ok? false :reason reason :state state}
      (if-let [{:keys [from captured] s :state} (first (expansions state player coord))]
        (let [state' (-> s
                         (reveal player coord)
                         (update :history conj [:expand player from coord captured]))
              {:keys [state turn-ended?]} (finish-action state' :structures-remaining)]
          {:ok? true :state state :from from :captured captured :turn-ended? turn-ended?})
        {:ok? false :reason :no-growth :state state}))))

(defn apply-action
  "[:place c] | [:build c] | [:wall c] | [:expand c] | [:end-turn] → result
  map with :state."
  [state [kind coord]]
  (case kind
    :place (place state coord)
    :build (build state coord)
    :wall (wall state coord)
    :expand (expand state coord)
    :end-turn {:ok? true :state (end-turn state) :turn-ended? true}
    {:ok? false :reason :unknown-action :state state}))

(defn territory [state player]
  (let [total (* (get-in state [:board :width]) (get-in state [:board :height]))
        n (controlled-count state player)]
    {:controlled n :total total :percentage (/ (* 100.0 n) total)}))
