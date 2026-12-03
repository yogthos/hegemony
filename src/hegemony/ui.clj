(ns hegemony.ui
  "Declarative board and HUD. Board pieces are spawned prefabs; HUD entries
  patch the camera-parented text and panels saved in the .blend."
  (:require [clojure.string :as str]
            [hegemony.hud :as hud-text]
            [hegemony.rules.board :as board]
            [hegemony.rules.view :as view]
            [hegemony.scenery :as scenery]
            [hegemony.state :as state]))

(def ^:private hash01 scenery/hash01)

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
        controller (get-in view [:control coord])
        turn (fn [salt] [0 0 (* 2.0 Math/PI (hash01 coord salt))])
        bare? (and (nil? unit) (nil? building) (nil? castle))
        look (when terrain (scenery/tile-look view coord))]
    (cond-> [[:piece {:key [:tile coord] :prefab (:tile look) :location [x y 0]}]]
      castle
      (conj [:piece {:key [:castle coord]
                     :prefab (if (:ruin? castle) "P-castle-ruin"
                                 (str "P-castle-" (name (:owner castle))))
                     :location [x y 0] :rotation [0 0 (+ (get facing (:owner castle) 0) 0.9)]}])

      (and bare? (:deco look))
      (conj [:piece {:key [:deco coord] :prefab (:deco look)
                     :location [x y 0] :rotation (turn 2)
                     :scale (let [s (+ 0.85 (* 0.3 (hash01 coord 3)))] [s s s])}])

      (and terrain unit)
      (conj [:piece {:key [:unit coord]
                     :prefab (str "P-unit-" (name (:owner unit)) (when (:armed? unit) "-armed"))
                     :location [x y 0]
                     :rotation [0 0 (+ (get facing (:owner unit) 0)
                                       (* 0.6 (- (hash01 coord 4) 0.5)))]}])

      (and terrain (:cold? unit))
      (conj [:piece {:key [:frost coord] :prefab "P-frost" :location [x y 0]}])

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
  "Prefab for the pointer at `coord`: a translucent unit where one can go,
  or a plain frame where nothing can (or while another seat moves)."
  [view options coord]
  (let [player (get-in view [:turn :player])
        human? (or (not= :ai (:mode options)) (= player (:human-color options)))
        free? (not (or (get-in view [:units coord]) (get-in view [:buildings coord])
                       (get-in view [:castles coord])))
        p (name player)]
    (cond
      (not human?) "P-cursor"
      free? (str "P-ghost-unit-" p)
      :else (str "P-cursor-" p))))

(defn- cursor [view ui]
  (when-let [[x y :as c] (:hover ui)]
    (when (and (not (:winner view))
               (< -1 x (:width view)) (< -1 y (:height view)))
      (let [prefab (placement-preview view (:options @state/app) c)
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

(defn- tally
  "Each side's force on a building, strongest first: \"  ·  red 3, blue 2\"."
  [forces]
  (when (seq forces)
    (str "  ·  " (str/join ", " (for [[p f] (sort-by (fn [[p f]] [(- f) (.indexOf board/seats p)]) forces)]
                                   (str (name p) " " f))))))

(defn- tile-info [view coord]
  (if (nil? coord)
    ""
    (let [terrain (get-in view [:terrain coord])
          unit (get-in view [:units coord])
          building (get-in view [:buildings coord])
          castle (get-in view [:castles coord])
          controller (get-in view [:control coord])
          domain (get-in view [:domains coord])]
      (str (if (contains? (:woods view) coord) "Woods" (str/capitalize (name terrain)))
           (when castle
             (str "  -  " (str/capitalize (name (:owner castle))) " castle"
                  (when (:ruin? castle) " (ruin)")))
           (when building
             (str "  -  " (building-label (:kind building))
                  (if-let [o (:owner building)] (str " held by " (name o)) " (contested)")
                  (tally (:forces building))))
           (when unit (str "  -  " (name (:owner unit)) " unit"))
           (cond
             domain (str "  -  " (name (:owner domain)) " domain of " (:size domain)
                         ", garrison " (:garrison domain))
             (and controller (not unit) (not building)) (str "  -  " (name controller) " land"))))))

(defn- message [view]
  (view/status-message view))

(defn- player-entries [view options player]
  (let [seated? (contains? (set (:seats view)) player)
        {:keys [title lines]} (when seated?
                                (hud-text/player-panel player (get-in view [:players player])
                                                       (assoc options :target (:victory-points view)
                                                                      :seasonal? (contains? #{:harvest :both} (:season-rules view)))))
        tag (str/capitalize (name player))
        active? (= player (get-in view [:turn :player]))]
    [[:hud {:key [player :panel] :name (str tag "Panel") :visible? seated?}]
     [:hud {:key [player :title] :name (str "HUD" tag "Title") :text (or title "") :visible? seated?}]
     [:hud {:key [player :buffs] :name (str "HUD" tag "Buffs") :text (str/join "\n" lines)
            :visible? seated?}]
     [:hud {:key [player :bar] :name (str tag "ActiveBar") :visible? (and seated? active?)}]
     [:hud {:key [player :banner] :name (str "TurnBanner" tag) :visible? active?}]]))

(defn- button [k name label-name text overlay?]
  [[:hud {:key [k :button] :name name :visible? (not overlay?)}]
   [:hud {:key [k :label] :name label-name :visible? (not overlay?) :text text}]])

(defn- tile-entries
  "The hover label, on a panel while it has something to say."
  [view ui]
  (let [text (tile-info view (:hover ui))]
    [[:hud {:key :tile-panel :name "TilePanel" :visible? (not (str/blank? text))}]
     [:hud {:key :tile :name "HUDTile" :text text}]]))

(defn- hud [view ui]
  (let [winner (:winner view)
        options (:options @state/app)
        me (:player view)
        banner (hud-text/turn-banner view options)
        overlay? (some? winner)]
    (concat
      [[:hud {:key :turn :name "HUDTurn" :text (:title banner)}]
       [:hud {:key :turn-detail :name "HUDTurnDetail" :text (:detail banner)}]
       [:hud {:key :territory :name "HUDTerritory"
              :text (str (get-in view [:players me :points] 0) " points   ·   "
                         (:victory-points view) " to dominate")}]
       [:hud {:key :season-panel :name "SeasonPanel" :visible? (not= :off (:season-rules view))}]
       [:hud {:key :season :name "HUDSeason" :text (hud-text/season-note view)}]]
      (mapcat #(player-entries view options %) [:red :green :blue :yellow])
      [[:hud {:key :ai :name "HUDAI" :text (str (ai-label options (state/ai-stats)) "   ·   map " (:seed view))}]
       [:hud {:key :message :name "HUDMessage" :text (message view)}]
       [:hud {:key :help :name "HUDHelp"
              :text "Click place   WASD / drag / two fingers scroll   Wheel zoom   C centre\nN new game   2 3 4 players   H hot-seat"}]]
      (tile-entries view ui)
      (button :end-turn "EndTurnButton" "HUDEndTurn" "End turn  (E)" overlay?)
      [[:hud {:key :overlay :name "GameOverOverlay" :visible? overlay?}]
       [:hud {:key :game-over :name "HUDGameOver" :text "Game over  -  press N for a new map"
              :visible? overlay?}]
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
