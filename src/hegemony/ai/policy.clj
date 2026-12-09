(ns hegemony.ai.policy
  "Hand-written stand-in for KataGo's policy and value networks.

  The policy scores candidate actions from local shape: captures, saving
  groups in atari, sealing domains (shape/closers), closing gaps in unit
  lines, garrisoning threatened domains, invading weak ones, and winning
  control of buildings. The value head scores a position from points, nearly enclosed land (shape/potential),
  income, armament, units and liberties, against the strongest rival."
  (:require [hegemony.ai.plan :as plan]
            [hegemony.ai.shape :as shape]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.random :as random]
            [hegemony.rules.regions :as regions]))

(def ^:dynamic *classic*
  "Seats that play without the territory terms (severing land, living
  space, influence), for self-play comparisons."
  #{})

(def ^:private kind-weight {:farm 9.0 :mine 6.0 :lumber-mill 6.0})

(defn- benefit
  "What holding a `kind` is worth for a round of `season`, on kind-weight's
  scale."
  [state kind season]
  (case (game/season-rules state)
    :harvest (case kind
               :farm (if (= :autumn season) 10.0 0.0)
               :lumber-mill (if (= :winter season) 9.0 0.0)
               :mine (if (#{:spring :summer} season) 8.0 0.0))
    (kind-weight kind)))

(def ^:private horizon 6)

(defn season-weight
  "A building's worth over the next few rounds, nearer ones counting more:
  control takes a while to win, so the AI fights for farms before harvest."
  [state kind]
  (let [round (get-in state [:turn :round] 1)
        ds (range horizon)
        w (map #(Math/pow 0.8 %) ds)]
    (/ (reduce + (map (fn [d wd] (* wd (benefit state kind (game/season-at state (+ round d))))) ds w))
       (reduce + w))))

(def ^:private safety-cache (atom nil))

(defn safety
  "shape/group-safety for every player, cached for the last position seen
  (candidates and the value head ask about the same node)."
  [state]
  (let [key [(:units state) (:buildings state) (get-in state [:analysis :buildings])]
        [k v] @safety-cache]
    (if (and k (every? true? (map identical? k key)))
      v
      (let [v (shape/group-safety state (game/players state))]
        (reset! safety-cache [key v])
        v))))

(defn- group-info
  "[{:owner :group :liberties :castle?}] for every group on the board, each
  standing castle joined to the units beside it (it falls with them)."
  [state]
  (let [supply? (game/supply-fn state)
        units (reduce (fn [us p] (placement/with-castle us p (game/home state p)))
                      (:units state) (game/active-players state))]
    (mapv (fn [g] (let [owner (get-in units [(first g) :owner])]
                    {:owner owner
                     :group g
                     :castle? (boolean (some #(get-in units [% :castle?]) g))
                     ;; enemy colours beside it: two or more can't capture it
                     :walls (into #{} (comp (mapcat #(board/neighbors (:board state) %))
                                            (keep #(get-in units [% :owner]))
                                            (remove #{owner}))
                                  g)
                     :liberties (placement/liberties (:board state) units supply? g)}))
          (placement/all-groups units))))

(defn- tie-key-fn
  "Orders equally scored tiles the same way for every seat, so a mirrored
  position gets mirrored choices: nearer the centre, then nearer the
  mover's own units, then by the smallest tile of the rotation orbit, then
  by the tile as seen from the mover's castle."
  [state]
  (let [b (:board state)
        player (get-in state [:turn :player])
        own (or (seq (keep (fn [[c u]] (when (= player (:owner u)) c)) (:units state)))
                (keep #(get-in b [:starts %]) [player]))
        cx (/ (dec (:width b)) 2.0)
        cy (/ (dec (:height b)) 2.0)
        ;; quarter turns that carry the mover's castle onto the first seat's
        castle-of (fn [p] (some (fn [[c q]] (when (= p q) c)) (:castles state)))
        mine (castle-of player)
        home (castle-of (first (game/players state)))
        turns (or (when (and mine home)
                    (first (keep-indexed #(when (= home %2) %1) (board/rotations b mine))))
                  0)]
    (fn [[x y :as c]]
      [(+ (Math/abs (- x cx)) (Math/abs (- y cy)))
       (if (seq own) (reduce min (map #(board/manhattan c %) own)) 0)
       (first (sort (board/rotations b c)))
       ;; tiles of one orbit: compare them in the mover's own frame
       (nth (board/rotations b c) turns)])))

(defn- ranked
  "`scored` [[tile score] ...] best first, ties broken by tie-key-fn."
  [state scored]
  (let [k (tie-key-fn state)]
    (sort-by (fn [[c sc]] [(- sc) (k c)]) scored)))

(defn- free? [state c]
  (not (or (contains? (:units state) c) (contains? (:buildings state) c)
           (contains? (:castles state) c))))

(defn- building-need
  "Value of adding `gain` of `player`'s force to the building at `coord`."
  [state player coord gain]
  (let [{:keys [forces owner]} (get-in state [:analysis :buildings coord])
        kind (get-in state [:buildings coord :kind])
        mine (get forces player 0)
        theirs (reduce max 0 (vals (dissoc forces player)))
        s gain
        weight (season-weight state kind)
        pairs? (and (#{:mine :lumber-mill} kind)
                    (not (get-in state [:armed player])))]
    (cond
      ;; a lead one rival unit could erase needs shoring up
      (= owner player) (if (<= (- mine theirs) s) (* 0.9 weight) (* 0.15 weight))
      (> (+ mine s) theirs) (* (if pairs? 1.6 1.2) weight)
      ;; a tie takes a rival's building from them
      (and owner (= (+ mine s) theirs)) (* 0.8 weight)
      :else (* 0.3 weight))))

(defn chill
  "How much winter's freeze weighs now: nothing until winter, then rising
  to 1 in its final round. Starting earlier pulls units off the harvest."
  [state]
  (if (and (game/rounds-to-thaw state) (= :winter (game/season state)))
    (/ 1.0 (game/season-left state))
    0.0))

(defn- warmth-at
  "Placement bonus for linking `player`'s cold groups to supply: tile → the
  cold units a unit there would bring in."
  [state player]
  (let [w (chill state)
        cold (when (pos? w) (game/cold-units state))]
    (if (empty? cold)
      {}
      (let [b (:board state)
            units (:units state)
            own? #(= player (get-in units [% :owner]))
            warm-tile? (fn [c] (or (= player (get-in state [:castles c]))
                                   (and (own? c) (not (cold c)))))
            ;; with woods sheltering groups, a unit placed in woods warms
            ;; every group it joins
            sheltering (if (= :group (game/woods-shelter state)) (get-in state [:board :woods] #{}) #{})
            groups (filter #(and (own? (first %)) (cold (first %))) (placement/all-groups units))
            group-of (into {} (for [g groups c g] [c g]))]
        (into {}
              (for [g groups
                    c (distinct (mapcat #(board/neighbors b %) g))
                    :when (free? state c)
                    :let [nbrs (board/neighbors b c)]
                    :when (or (some warm-tile? nbrs) (sheltering c))]
                [c (* w (count (into #{} (comp (keep group-of) cat) nbrs)))]))))))

(defn- shape-of
  "Per-player geometry used by several candidate kinds. At the search
  root (`deep?`) plans are chosen afresh; deeper they are recut in the
  root's shape (plan/quick)."
  [state player deep?]
  (let [enemies (game/opponents state player)]
    {:closers (shape/closers state player)
     :gaps (shape/gaps state player)
     :rival-closers (apply merge-with max {} (map #(shape/closers state %) enemies))
     ;; gaps in rival walls, by the land each would let them wall off
     :rival-gaps (apply merge-with max {} (map #(shape/framework-gaps state %) enemies))
     ;; the wall race against each rival: our cheapest wall, and theirs
     :walls (keep #(shape/wall-plan state player %) enemies)
     :rival-walls (keep #(shape/wall-plan state % player) enemies)
     ;; buildings each side could wall in, and the units it would take
     :pockets (shape/pockets state player)
     :rival-pockets (for [e enemies p (shape/pockets state e)] (assoc p :owner e))
     ;; the enclosure winning the most points a unit, ours and theirs
     :plan ((if deep? plan/plan plan/quick) state player)
     :rival-plans (for [e enemies] (assoc ((if deep? plan/plan plan/quick) state e) :owner e))}))

(defn- block-tries
  "Where to try blocking a rival's wall: its tiles nearest our own
  pieces (we can hold those), and once it is nearly closed the tiles
  beside it too, where a unit can push it in."
  [state player wall claim]
  (let [b (:board state)
        ours (concat (keep (fn [[c u]] (when (= player (:owner u)) c)) (:units state))
                     (keep (fn [[c p]] (when (= p player) c)) (:castles state)))
        tries (if (<= (count wall) 6)
                (into #{} (comp (mapcat #(cons % (board/around b %))) (remove claim)) wall)
                wall)
        dist (fn [t] (reduce min 99 (map #(board/manhattan t %) ours)))]
    (take 16 (sort-by (juxt dist identity) tries))))

(defn- plan-tiles
  "{tile bonus}: fill our own plan's wall, each unit worth its share of
  the plan's points; and get in the way of a rival's. At the search root (`deep?`)
  tiles on (or beside) a rival's wall are tried as our unit
  (plan/block-gains, block-tries); deeper, a tile on their wall scores
  their rate. Blocking counts triple against a domain that would win
  the game before ours."
  [state player {:keys [plan rival-plans]} deep?]
  (let [own (when (seq (:claim plan))
              ;; each unit's share of what the plan wins, weighted: finishing a
              ;; domain first is what wins the race
              (let [v (min 40.0 (* 3.0 (/ (:value plan) (max 1 (:cost plan)))))]
                (map (fn [t] [t v]) (:wall plan))))
        turns (fn [p who] (/ (:cost p) (max 1 (game/income state who))))
        mine (if (seq (:claim plan)) (turns plan player) 99)
        block (for [{:keys [owner wall claim rate value] :as p} rival-plans
                    :when (seq claim)
                    ;; a domain that wins them the game before ours wins
                    ;; it for us must be stopped
                    :let [urgent? (and (>= value (- (game/victory-points state) (game/score state owner)))
                                       (<= (turns p owner) mine))
                          k (if urgent? 3.0 1.0)]
                    [t v] (if deep?
                            (plan/block-gains state owner (block-tries state player wall claim))
                            ;; a unit on their wall costs them about a unit
                            (map (fn [t] [t (min 20.0 rate)]) wall))]
                [t (* k v)])]
    (reduce (fn [m [t v]] (update m t (fnil + 0.0) v)) {} (concat own block))))

(defn- threatened-domains
  "Own domains whose strongest siege is at least their garrison: they need
  more units inside."
  [state player]
  (let [b (:board state)
        strength #(game/strength state %)]
    (filter (fn [d]
              (and (= player (:owner d))
                   (some #(>= (regions/siege-strength b (:units state) d % strength)
                              (max 1 (regions/garrison-strength d strength)))
                         (game/opponents state player))))
            (get-in state [:analysis :domains]))))

(defn- wall-tiles
  "{tile bonus} for the empty tiles of each wall plan: worth more the
  fewer units the wall still needs."
  [plans base]
  (reduce (fn [m {:keys [cost path]}]
            (let [v (+ 2.0 (/ base (+ 2.0 cost)))]
              (reduce #(update %1 %2 (fnil max 0.0) v) m path)))
          {} plans))

(defn- pocket-worth
  "What walling a pocket in is worth: its points, and the hold on each
  building in it (a domain's buildings can't be taken back)."
  [state {:keys [pocket value]}]
  (+ value (* 6.0 (count (filter #(contains? (:buildings state) %) pocket)))))

(defn- pocket-urgency
  "How soon a pocket closes: 1 when its owner can close it on their next
  turn, halving for each unit more."
  [state owner cost]
  (let [turn (inc (max 1 (game/income state owner)))]
    (if (<= cost turn) 1.0 (Math/pow 0.5 (- cost turn)))))

(defn- pocket-tiles
  "{tile bonus}: where to stop rivals walling in buildings, and where to
  wall in our own. For each rival pocket that could close within a couple
  of turns, every free tile in or beside its cut on our side is tried as a
  unit of ours (shape/block-costs): the bonus is how far it pushes the
  pocket's closing off. Tiles inside are not tried: closing the wall cuts
  a unit there off, and it dies. Our own pockets pay at their cut, more
  the fewer units they still need."
  [state player pockets rival-pockets]
  (let [b (:board state)
        free? #(free? state %)
        defend (for [{:keys [owner cost cut walls] :as pk} rival-pockets
                     ;; only walls they have started
                     :when (>= walls 2)
                     :let [u (pocket-urgency state owner cost)]
                     :when (>= u 0.25)
                     :let [worth (pocket-worth state pk)
                           tries (into (set cut) (comp (mapcat #(board/around b %)) (filter free?)
                                                       (remove (:pocket pk)))
                                       cut)]
                     [t c'] (shape/block-costs state owner pk tries 4)
                     :let [gain (- u (if (> c' 4) 0.0 (pocket-urgency state owner c')))]
                     :when (pos? gain)]
                 [t (* 3.0 gain worth)])
        attack (for [{:keys [cost cut] :as pk} pockets
                     :let [v (/ (* 1.2 (pocket-worth state pk)) cost)]
                     t cut]
                 [t v])]
    (reduce (fn [m [t v]] (update m t (fnil max 0.0) v)) {} (concat defend attack))))

(defn- placement-scores [state player {:keys [closers gaps rival-closers rival-gaps walls rival-walls pockets rival-pockets] :as geometry} deep?]
  (let [b (:board state)
        units (:units state)
        analysis (:analysis state)
        strength #(game/strength state %)
        groups (group-info state)
        ;; a castle in atari is the whole seat: worth far more than its units
        worth (fn [{:keys [group castle?]}] (+ (count group) (if castle? 40 0)))
        capture-at (reduce (fn [m {:keys [owner liberties walls] :as g}]
                             (if (and (not= owner player) (= 1 (count liberties))
                                      (every? #{player} walls))
                               (update m (first liberties) (fnil + 0) (worth g))
                               m))
                           {} groups)
        save-at (reduce (fn [m {:keys [owner liberties castle? walls] :as g}]
                          (cond
                            (and (= owner player) (= 1 (count liberties)) (<= (count walls) 1))
                            (update m (first liberties) (fnil + 0) (worth g))
                            ;; keep a castle well clear of atari
                            (and (= owner player) castle? (= 2 (count liberties)))
                            (reduce #(update %1 %2 (fnil + 0) 4) m liberties)
                            :else m))
                        {} groups)
        friendly (keep (fn [[c u]] (when (= player (:owner u)) c)) units)
        threatened (set (threatened-domains state player))
        safe (safety state)
        kill-at (shape/kill-tiles state player safe)
        ;; build our wall across the board, and get in the way of theirs
        own-wall (wall-tiles walls 40.0)
        pocket-at (pocket-tiles state player pockets rival-pockets)
        plan-at (plan-tiles state player geometry deep?)
        ;; land a rival is about to wall off: a unit there dies when it
        ;; closes
        doomed (fn [c] (reduce max 0.0 (for [{:keys [claim cost]} (:rival-plans geometry)
                                             :when (contains? claim c)]
                                         (if (<= cost 6) 20.0 6.0))))
        block-wall (wall-tiles rival-walls 60.0)
        aggressive? (not (*classic* player))
        ;; land one unit walls off from a rival's castle, and land a rival
        ;; would wall off from ours
        sever-at (if aggressive? (shape/severed-at state player) {})
        guard-at (if aggressive?
                   (apply merge-with + {} (map #(shape/severed-at state % player)
                                               (game/opponents state player)))
                   {})
        ;; tiles where a rival would cut our groups off: occupy them first
        save-enclosed (reduce (fn [m {:keys [owner group kills]}]
                                (if (= owner player)
                                  (reduce #(update %1 %2 (fnil + 0) (count group)) m kills)
                                  m))
                              {} safe)
        own-castle (some (fn [[c p]] (when (= p player) c)) (:castles state))
        warmth (warmth-at state player)
        ;; a unit joins every own group beside it; a group touching a
        ;; building brings all its units, so joining one that does not yet
        ;; touch adds its whole size
        ;; the castle joins a group for liberties, but adds no strength
        own-groups (keep (fn [{:keys [owner group]}]
                           (when (= owner player)
                             (not-empty (into #{} (remove #(contains? (:castles state) %)) group))))
                         groups)
        group-of (into {} (for [g own-groups c g] [c g]))
        ;; units join and touch buildings at corners too
        touches? (fn [g t] (some #(contains? (set (board/around b %)) t) g))
        ;; [building added-force] for every building the new unit's group
        ;; would touch: those beside the tile, and those beside the groups
        ;; it joins (a groups already touching one adds nothing new to it)
        building-gain (fn [ring]
                        (let [joined (distinct (keep group-of ring))
                              s (strength player)
                              targets (into #{} (filter #(contains? (:buildings state) %))
                                            (concat ring (for [g joined c g t (board/around b c)] t)))]
                          (for [t targets]
                            [t (* s (inc (reduce + 0 (map count (remove #(touches? % t) joined)))))])))
        ;; only consider the neighbourhood of existing units and castles:
        ;; distant placements on a 20x20 board are almost never the best move
        ;; grow from our own units and castle; meet rivals only at contact
        own-sites (concat friendly (keep (fn [[c p]] (when (= p player) c)) (:castles state)))
        rival-sites (keep (fn [[c u]] (when (not= player (:owner u)) c)) units)
        nearby (into #{}
                     (concat
                       (for [[ux uy] own-sites dx (range -2 3) dy (range -2 3)
                             :let [c [(+ ux dx) (+ uy dy)]]
                             :when (board/in-bounds? b c)]
                         c)
                       ;; corners too: a gap in a diagonal wall touches
                       ;; its units only there
                       (mapcat #(board/around b %) rival-sites)
                       ;; every building's free sides: control is the point
                       (mapcat #(board/around b %) (keys (:buildings state)))
                       (keys warmth)
                       (keys pocket-at)
                       (keys plan-at)))]
    (for [coord nearby
          :when (free? state coord)
          :let [d (regions/domain-at analysis coord)]
          ;; skip enemy domains we may not enter
          :when (or (nil? d) (= player (:owner d))
                    (regions/breach? b units analysis strength player coord))]
      (let [nbrs (board/neighbors b coord)
            own-adj (count (filter #(= player (get-in units [% :owner])) nbrs))
            enemy-adj (count (filter #(let [o (get-in units [% :owner])] (and o (not= o player))) nbrs))
            [x y] coord
            diag (count (filter #(= player (get-in units [% :owner]))
                                [[(dec x) (dec y)] [(inc x) (dec y)] [(dec x) (inc y)] [(inc x) (inc y)]]))
            bld (reduce + 0.0 (map (fn [[t gain]] (building-need state player t gain))
                                   (building-gain (board/around b coord))))
            nearest (if (seq friendly) (apply min (map #(board/manhattan coord %) friendly)) 9)
            home (if own-castle (board/manhattan coord own-castle) 99)
            inside (cond
                     (nil? d) 0.0
                     (= player (:owner d))
                     ;; a unit inside our own domain only pays as garrison
                     (if (contains? threatened d) 9.0 -6.0)
                     :else -20.0)]
        [coord (+ (* 30.0 (get capture-at coord 0))
                  (* 12.0 (get save-at coord 0))
                  (* 25.0 (get kill-at coord 0))
                  (* 14.0 (get save-enclosed coord 0))
                  (* 0.25 (min 80 (get sever-at coord 0)))
                  (* 0.2 (min 80 (get guard-at coord 0)))
                  (* 6.0 (get warmth coord 0.0))
                  (* 1.2 (get closers coord 0))
                  (if (contains? gaps coord) 3.0 0.0)
                  ;; stop a rival walling off land: their last gap first
                  (* 1.0 (get rival-closers coord 0))
                  (* 0.5 (min 120.0 (get rival-gaps coord 0.0)))
                  (get own-wall coord 0.0)
                  (get block-wall coord 0.0)
                  (get pocket-at coord 0.0)
                  (get plan-at coord 0.0)
                  (- (doomed coord))
                  inside
                  bld
                  (* 1.5 (min own-adj 2))
                  (* 0.5 (min diag 1))
                  (* 1.5 enemy-adj)
                  (case nearest 1 1.0 2 3.0 3 2.0 0.0)
                  ;; early on, frame the land around the castle
                  (if (<= 2 home 5) 1.5 0.0))]))))

(defn- without-traps
  "Re-score the best `n` placements, charging for joining a group a rival
  could then cut off from its castle."
  [state player scored n]
  (let [best (take n (ranked state scored))
        risk (shape/placement-safety state player (map first best))]
    (map (fn [[c sc]]
           (let [{:keys [size kills]} (risk c)]
             [c (- sc (if (pos? kills) (+ 8.0 (* 4.0 size)) 0.0))]))
         best)))

(defn- framework-delta
  "How much a blocking piece at `coord` grows `player`'s nearly enclosed
  land against the best rival's (shape/potential before and after)."
  [state player rivals coord]
  (let [after (assoc-in state [:units coord] {:owner player})
        diff (fn [s] (- (shape/potential s player)
                        (if (seq rivals) (reduce max (map #(shape/potential s %) rivals)) 0.0)))]
    (- (diff after) (diff state))))

(defn- with-framework
  "Re-rank the best `n` scored placements by their framework gain."
  [state player scored n]
  (let [rivals (game/opponents state player)
        best (take n (ranked state scored))]
    (map (fn [[c s]] [c (+ s (* 0.8 (framework-delta state player rivals c)))]) best)))

(defn candidate-actions
  "Top candidate actions for the player to move with normalized priors.
  With `deep?` (the search root) placements are also re-ranked by how much
  land they frame (`framework-delta`)."
  ([state] (candidate-actions state false))
  ([state deep?]
   (let [player (get-in state [:turn :player])]
     (if (:winner state)
       []
       (let [unit? (pos? (get-in state [:turn :placements-remaining] 0))
             geometry (shape-of state player deep?)
             top (fn [kind n scored]
                   (->> (ranked state scored)
                        (take n)
                        (map (fn [[c s]] {:action [kind c] :score s}))))
             places (when unit?
                      (cond->> (without-traps state player (placement-scores state player geometry deep?) 10)
                        deep? (#(with-framework state player % 10))))
             tie (tie-key-fn state)
             all (sort-by (fn [c] [(- (:score c)) (tie (second (:action c)))])
                          (top :place 12 places))
             weights (map #(Math/exp (/ (:score %) 6.0)) all)
             total (+ 0.01 (reduce + weights))]
         (conj (mapv (fn [c w] (assoc c :prior (/ w total))) all weights)
               {:action [:end-turn] :prior (/ 0.01 total) :score -100.0}))))))

(defn- liberty-total [groups player]
  (reduce + 0 (map #(count (:liberties %)) (filter #(= player (:owner %)) groups))))

(defn group-risk
  "{player units-at-risk}: a group the next rival move can cut off counts
  whole (less when its owner moves first)."
  [state]
  (let [mover (get-in state [:turn :player])]
    (reduce (fn [m {:keys [owner group kills]}]
              (let [w (if (seq kills) (if (= owner mover) 0.4 1.0) 0.0)]
                (update m owner (fnil + 0.0) (* w (count group)))))
            {}
            (safety state))))

(defn evaluate
  "Value of `state` for `ai-color`: each term is the AI's figure minus the
  strongest rival's."
  [state ai-color]
  (let [rivals (game/opponents state ai-color)
        winner (:winner state)
        win-loss (cond (= ai-color winner) 1.0
                       (or (nil? winner) (= :draw winner)) 0.0
                       :else -1.0)
        target (double (game/victory-points state))
        groups (group-info state)
        diff (fn [f] (let [mine (f ai-color)]
                       (- mine (if (seq rivals) (reduce max (map f rivals)) 0))))
        points (diff #(game/score state %))
        potential (diff #(shape/potential state %))
        ;; buildings each side is about to wall in
        pockets (diff (fn [p] (reduce + 0.0 (map #(* (pocket-urgency state p (:cost %)) (pocket-worth state %))
                                                 (filter #(>= (:walls %) 2) (shape/pockets state p))))))
        ;; the best enclosure each side is building
        plans (diff #(plan/worth (plan/quick state %)))
        income (diff #(game/income state %))
        armed (diff #(if (get-in state [:armed %]) 1.0 0.0))
        units (/ (diff #(game/unit-count state %)) 20.0)
        liberties (/ (diff #(liberty-total groups %)) 40.0)
        safety (let [risk (group-risk state)] (diff #(- (get risk % 0.0))))
        aggressive? (not (*classic* ai-color))
        area (double (* (get-in state [:board :width]) (get-in state [:board :height])))
        space (if aggressive? (/ (diff #(or (shape/living-space state %) 0)) area) 0.0)
        ;; the wall race: units the strongest rival still needs to wall us
        ;; off, less what we need to wall them off
        race (let [mine (keep #(:cost (shape/wall-plan state ai-color %)) rivals)
                   theirs (keep #(:cost (shape/wall-plan state % ai-color)) rivals)]
               (if (and (seq mine) (seq theirs))
                 (/ (- (min 20 (reduce min theirs)) (min 20 (reduce min mine))) 20.0)
                 0.0))
        sway (if aggressive?
               (let [inf (shape/influence state)] (/ (diff #(get inf % 0)) area))
               0.0)
        cold (let [w (chill state)
                   frozen (when (pos? w) (frequencies (keep #(get-in state [:units % :owner])
                                                            (game/cold-units state))))]
               (diff #(- (* w (get frozen % 0)))))
        holdings (let [held (frequencies (keep (fn [[c b]]
                                                  (when-let [o (get-in state [:analysis :buildings c :owner])]
                                                    [o (:kind b)]))
                                                (:buildings state)))]
                   (diff (fn [p] (reduce + 0.0 (keep (fn [[[o k] n]] (when (= o p) (* n (season-weight state k))))
                                                     held)))))
        score (max -1.0 (min 1.0 (+ (* 0.9 (/ points target))
                                    (* 0.35 (/ potential target))
                                    (* 0.5 (/ pockets target))
                                    (* 0.6 (/ plans target))
                                    (* 0.10 income) (* 0.08 armed)
                                    (* 0.06 units) (* 0.05 liberties)
                                    (* 0.06 safety) (* 0.03 cold) (* 0.004 holdings)
                                    (* 0.5 space) (* 0.3 sway) (* 0.4 race))))]
    {:win-loss win-loss
     :score-mean score
     :score-mean-sq (* score score)
     :lead points
     :utility (+ win-loss (* 0.4 score))}))

(defn rollout
  "Short epsilon-greedy playout from `state` (KataGo uses none; with no
  value network we lean on a few cheap greedy moves)."
  [state ai-color options rng-state]
  (let [depth (get options :rollout-depth 4)
        epsilon (get options :rollout-epsilon 0.15)]
    (loop [state state rng rng-state step 0]
      (if (or (:winner state) (>= step depth))
        {:evaluation (evaluate state ai-color) :rng-state rng}
        (let [candidates (candidate-actions state)]
          (if (empty? candidates)
            {:evaluation (evaluate state ai-color) :rng-state rng}
            (let [rng' (random/next-random rng)
                  pick (if (< (mod rng' 1000) (* epsilon 1000))
                         (nth candidates (mod (quot rng' 1000) (count candidates)))
                         (first candidates))
                  result (game/apply-action state (:action pick))]
              (recur (:state result) rng' (inc step)))))))))
