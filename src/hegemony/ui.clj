(ns hegemony.ui
  "Declarative board and HUD. Board pieces are spawned prefabs; HUD entries
  patch the camera-parented text and panels saved in the .blend."
  (:require [clojure.string :as str]
            [hegemony.hud :as hud-text]
            [hegemony.rules.board :as board]
            [hegemony.rules.view :as view]
            [hegemony.state :as state]))

(defn- hash01 [[x y] salt]
  (/ (double (mod (+ (* 73856093 x) (* 19349663 y) (* 83492791 salt)) 1000)) 1000.0))

(def ^:private building-label {:farm "Farm" :mine "Mine" :lumber-mill "Lumber mill"})

(def ^:private facing
  "Unit heading per seat, roughly towards the centre from its side."
  {:red -0.9 :green 0.65 :blue 2.2 :yellow -2.45})

(defn- tile-pieces [view coord]
  (let [[x y] coord
        terrain (get-in view [:terrain coord])
        unit (get-in view [:units coord])
        building (get-in view [:buildings coord])
        castle (get-in view [:castles coord])
        wall? (contains? (:walls view) coord)
        controller (get-in view [:control coord])
        turn (fn [salt] [0 0 (* 2.0 Math/PI (hash01 coord salt))])
        bare? (and (nil? unit) (nil? building) (nil? castle) (not wall?))]
    (cond-> (if terrain
              [[:piece {:key [:tile coord] :prefab (str "P-tile-" (name terrain))
                        :location [x y 0]}]]
              [[:piece {:key [:tile coord] :prefab "P-fog" :location [x y 0]
                        :rotation [0 0 (* (/ Math/PI 2) (Math/floor (* 4 (hash01 coord 1))))]}]])
      ;; castles are landmarks, shown even through the fog
      castle
      (conj [:piece {:key [:castle coord]
                     :prefab (if (:ruin? castle) "P-castle-ruin"
                                 (str "P-castle-" (name (:owner castle))))
                     :location [x y 0] :rotation [0 0 (+ (get facing (:owner castle) 0) 0.9)]}])

      (and terrain bare?)
      (conj [:piece {:key [:deco coord] :prefab (str "P-deco-" (name terrain))
                     :location [x y 0] :rotation (turn 2)
                     :scale (let [s (+ 0.85 (* 0.3 (hash01 coord 3)))] [s s s])}])

      (and terrain wall?)
      (conj [:piece {:key [:wall coord] :prefab "P-wall" :location [x y 0]}])

      (and terrain unit)
      (conj [:piece {:key [:unit coord]
                     :prefab (str "P-unit-" (name (:owner unit)) (when (:armed? unit) "-armed"))
                     :location [x y 0]
                     :rotation [0 0 (+ (get facing (:owner unit) 0)
                                       (* 0.6 (- (hash01 coord 4) 0.5)))]}])

      (and terrain building)
      (conj [:piece {:key [:building coord] :prefab (str "P-" (name (:kind building)))
                     :location [x y 0] :rotation [0 0 -0.6]}]
            [:piece {:key [:banner coord]
                     :prefab (str "P-banner-" (name (or (:owner building) :none)))
                     :location [(+ x 0.32) (+ y 0.3) 0]}])

      (and terrain controller bare?)
      (conj [:piece {:key [:claim coord] :prefab (str "P-claim-" (name controller))
                     :location [x y 0]}]))))

(defn- placement-preview
  "Prefab for the pointer at `coord`: a translucent copy of what the
  current click would put there (unit, building, wall or the unit an
  expansion moves), or a plain frame where nothing can go (or while
  another seat moves)."
  [view ui options coord]
  (let [player (get-in view [:turn :player])
        human? (or (not= :ai (:mode options)) (= player (:human-color options)))
        free? (not (or (get-in view [:units coord]) (get-in view [:buildings coord])
                       (get-in view [:castles coord]) (contains? (:walls view) coord)))
        terrain (get-in view [:terrain coord])
        p (name player)]
    (cond
      (not human?) "P-cursor"
      (= :build (:mode ui))
      (if (and free? terrain (pos? (get-in view [:tokens player] 0)))
        (str "P-ghost-" (name (board/building-for terrain)) "-" p)
        "P-cursor-build")
      (= :wall (:mode ui))
      (if (and free? terrain (pos? (get-in view [:wall-tokens player] 0))) "P-ghost-wall" "P-cursor-build")
      (= :expand (:mode ui))
      (if (and free? terrain) (str "P-ghost-unit-" p) "P-cursor-build")
      free? (str "P-ghost-unit-" p)
      :else (str "P-cursor-" p))))

(defn- cursor [view ui]
  (when-let [[x y :as c] (:hover ui)]
    (when (and (not (:handoff? view)) (not (:winner view))
               (< -1 x (:width view)) (< -1 y (:height view)))
      (let [prefab (placement-preview view ui (:options @state/app) c)
            seat (some (fn [t] (when (re-find (re-pattern (str "ghost-unit-" (name t))) prefab) t))
                       (keys facing))]
        [[:piece {:key :cursor
                  :prefab prefab
                  :location [x y 0]
                  :rotation [0 0 (cond seat (get facing seat)
                                       (re-find #"ghost-(farm|mine|lumber)" prefab) -0.6
                                       :else 0)]}]
         c]))))

(defn ai-label [options stats]
  (if (= :ai (:mode options))
    (str "AI plays " (str/join ", " (map name (sort (hud-text/ai-colors options))))
         (cond
           (:last-error stats) "   ·   error, run (ai-retry!)"
           (:thinking stats) "   ·   thinking..."
           (get-in stats [:stats :visits]) (str "   ·   " (get-in stats [:stats :visits]) " playouts")
           :else ""))
    "Hot-seat"))

(defn handoff-label [view options]
  (cond
    (:winner view) "Game over  -  press N for a new map"
    (= :ai (:mode options))
    (if (contains? (hud-text/ai-colors options) (get-in view [:turn :player]))
      "The AI is moving"
      "Your turn  -  click to continue")
    :else (str "Pass to " (name (get-in view [:turn :player])) "  -  click to continue")))

(defn- tile-info [view coord]
  (cond
    (nil? coord) ""
    (not (contains? (:revealed view) coord))
    (if-let [c (get-in view [:castles coord])]
      (str (str/capitalize (name (:owner c))) " castle")
      "Unexplored")
    :else
    (let [terrain (get-in view [:terrain coord])
          unit (get-in view [:units coord])
          building (get-in view [:buildings coord])
          castle (get-in view [:castles coord])
          controller (get-in view [:control coord])
          domain (get-in view [:domains coord])]
      (str (str/capitalize (name terrain))
           (when castle
             (str "  -  " (str/capitalize (name (:owner castle))) " castle"
                  (when (:ruin? castle) " (ruin)")))
           (when (contains? (:walls view) coord) "  -  wall")
           (when building
             (str "  -  " (building-label (:kind building))
                  (if-let [o (:owner building)] (str " held by " (name o)) " (contested)")))
           (when unit (str "  -  " (name (:owner unit)) " unit"))
           (cond
             domain (str "  -  " (name (:owner domain)) " domain of " (:size domain)
                         ", garrison " (:garrison domain))
             (and controller (not unit) (not building)) (str "  -  " (name controller) " land"))))))

(def ^:private mode-help
  {:build "Build: field = farm, forest = lumber mill, mountain = mine"
   :wall "Wall: a neutral wall closes land for whoever borders it"
   :expand "Expand: click just outside your domain's wall to move it out"})

(defn- message [view ui]
  (let [m (view/status-message view)
        player (:player view)]
    (cond
      (seq m) m
      (= :build (:mode ui)) (str (mode-help :build) "  (" (get-in view [:tokens player]) " left)")
      (= :wall (:mode ui)) (str (mode-help :wall) "  (" (get-in view [:wall-tokens player]) " left)")
      (= :expand (:mode ui)) (mode-help :expand)
      :else "")))

(defn- player-entries [view options player]
  (let [seated? (contains? (set (:seats view)) player)
        {:keys [title lines]} (when seated?
                                (hud-text/player-panel player (get-in view [:players player])
                                                       (assoc options :target (:victory-points view))))
        tag (str/capitalize (name player))
        active? (= player (get-in view [:turn :player]))]
    [[:hud {:key [player :panel] :name (str tag "Panel") :visible? seated?}]
     [:hud {:key [player :title] :name (str "HUD" tag "Title") :text (or title "") :visible? seated?}]
     [:hud {:key [player :buffs] :name (str "HUD" tag "Buffs") :text (str/join "\n" lines)
            :visible? seated?}]
     [:hud {:key [player :bar] :name (str tag "ActiveBar") :visible? (and seated? active?)}]
     [:hud {:key [player :banner] :name (str "TurnBanner" tag) :visible? active?}]]))

(defn- button [k name label-name text mode ui overlay?]
  [[:hud {:key [k :button] :name name :visible? (not overlay?)}]
   [:hud {:key [k :label] :name label-name :visible? (not overlay?)
          :text (if (and mode (= mode (:mode ui))) (str "> " text " <") text)}]])

(defn- hud [view ui]
  (let [handoff? (:handoff? view)
        winner (:winner view)
        options (:options @state/app)
        me (:player view)
        banner (hud-text/turn-banner view options)
        overlay? (or handoff? (some? winner))]
    (concat
      [[:hud {:key :turn :name "HUDTurn" :text (:title banner)}]
       [:hud {:key :turn-detail :name "HUDTurnDetail" :text (:detail banner)}]
       [:hud {:key :territory :name "HUDTerritory"
              :text (str (if (:all-visible? view) "" "You ")
                         (get-in view [:players me :points] 0) " points   ·   "
                         (:victory-points view) " to dominate")}]]
      (mapcat #(player-entries view options %) [:red :green :blue :yellow])
      [[:hud {:key :ai :name "HUDAI" :text (str (ai-label options (state/ai-stats)) "   ·   map " (:seed view))}]
       [:hud {:key :message :name "HUDMessage" :text (message view ui)}]
       [:hud {:key :help :name "HUDHelp"
              :text "Click place   WASD / drag / two fingers scroll   Wheel zoom   C centre\nN new game   2 3 4 players   H hot-seat"}]
       [:hud {:key :tile :name "HUDTile" :text (tile-info view (:hover ui))}]]
      (button :build "BuildButton" "HUDBuild" "Build  (B)" :build ui overlay?)
      (button :wall "WallButton" "HUDWall" "Wall  (V)" :wall ui overlay?)
      (button :expand "ExpandButton" "HUDExpand" "Expand  (X)" :expand ui overlay?)
      (button :end-turn "EndTurnButton" "HUDEndTurn" "End turn  (E)" nil ui overlay?)
      [[:hud {:key :overlay :name "HandoffOverlay" :visible? overlay?}]
       [:hud {:key :handoff :name "HUDHandoff" :text (handoff-label view options) :visible? overlay?}]
       [:hud {:key :winner :name "HUDWinner"
              :text (when winner (view/status-message view)) :visible? (some? winner)}]])))

(defn root []
  (let [view (state/view)
        ui @state/ui
        [cursor-piece] (cursor view ui)]
    (into [:board {:name "HegemonyBoard"}]
          (concat (mapcat #(tile-pieces view %) (board/coords view))
                  (when cursor-piece [cursor-piece])
                  (hud view ui)))))
