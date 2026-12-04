(ns hegemony.hud
  "Pure HUD text and camera math, kept apart from the engine so it can be
  tested without UPBGE."
  (:require [clojure.string :as str]))

(defn- plural [n word] (str n " " word (when (not= 1 n) "s")))

(defn ai-colors
  "Seats the AI plays (older options name a single :ai-color)."
  [{:keys [mode ai-colors ai-color]}]
  (if (= :ai mode)
    (set (or ai-colors (when ai-color [ai-color])))
    #{}))

(defn turn-banner
  "Title, detail line and team colour for whoever is to move."
  [view {:keys [mode human-color] :as options}]
  (let [{:keys [player round placements-remaining]} (:turn view)
        team (str/upper-case (name player))]
    {:color player
     :title (cond
              (and (= :ai mode) (= player human-color)) "YOUR TURN"
              (contains? (ai-colors options) player) (str team " (AI) IS MOVING")
              :else (str team "'S TURN"))
     ;; units left to place this turn
     :detail (str "Round " round "   ·   "
                  (when-let [season (:season view)]
                    (str (str/capitalize (name season))
                         (when-let [left (:season-left view)]
                           (if (> left 1) (str ", " left " rounds left") ", last round"))
                         "   ·   "))
                  (plural (or placements-remaining 0) "unit"))}))

(defn wrap
  "Break `text` into lines of at most `width` characters, at spaces."
  [text width]
  (->> (str/split (str text) #" ")
       (remove str/blank?)
       (reduce (fn [lines w]
                 (let [last-line (peek lines)]
                   (if (and last-line (<= (+ (count last-line) 1 (count w)) width))
                     (conj (pop lines) (str last-line " " w))
                     (conj lines w))))
               [])
       (str/join "\n")))

(def ^:private harvest-notes
  {:spring "mines arm their holders" :summer "mines arm their holders"
   :autumn "harvest, +1 unit per farm" :winter "lumber mills give +1 unit"})

(def ^:private kind-names {:farm "farms" :mine "mines" :lumber-mill "lumber mills"})

(defn- paying [yields season]
  (for [k [:farm :mine :lumber-mill]
        :let [n (get-in yields [k season] 0)] :when (pos? n)]
    (str (kind-names k) " bank " n " a round")))

(defn season-note
  "What the season pays now (its length is in the turn banner)."
  [{:keys [season season-rules season-left yields winter-supply? woods-shelter]}]
  (if (or (nil? season) (= :off season-rules))
    ""
    (let [parts (cond
                  (and winter-supply? (= :winter season))
                  [(if (= :group woods-shelter)
                     "groups not beside your castle or a held mill, nor in woods, freeze when winter ends"
                     "groups not beside your castle or a held mill freeze when winter ends")]
                  :else
                  (cond-> []
                    (not= :stores season-rules) (conj (harvest-notes season))
                    (not= :harvest season-rules) (into (paying yields season))))
          text (if (seq parts) (str/join ", " parts) "nothing to bank")]
      (str (str/upper-case (subs text 0 1)) (subs text 1)))))

(def ^:private kind-plural {:farm "farms" :mine "mines" :lumber-mill "lumber mills"})

(def panel-chars
  "Characters that fit on a line of a player panel."
  44)

(defn- pack
  "Lay `items` out on lines of at most `width` characters, joined by `sep`,
  never splitting an item."
  [items sep width]
  (reduce (fn [lines item]
            (let [last-line (peek lines)]
              (if (and last-line (<= (+ (count last-line) (count sep) (count item)) width))
                (conj (pop lines) (str last-line sep item))
                (conj lines item))))
          [] items))

(defn player-panel
  "Title, points towards the target and lines for one player's panel: where
  the points come from, then buffs and supplies run together. Building
  counts are only present for the viewer, so the armament hint shows on
  their own panel."
  [player {:keys [armed? income points monopolies out? mines mills stores cold parts]}
   {:keys [mode human-color target] :as options}]
  (let [who (cond (not= :ai mode) ""
                  (= player human-color) "  (you)"
                  (contains? (ai-colors options) player) "  (AI)"
                  :else "")
        hint (when (and (not armed?) mines (pos? (+ mines mills)) (not (:seasonal? options)))
               (str "Mine " (min mines 1) "/1  Mill " (min mills 1) "/1 to arm"))
        buffs (cond-> []
                armed? (conj "Armed")
                (and income (> income 1)) (conj (str income " units a turn"))
                (seq monopolies) (conj (str "Monopoly: " (str/join ", " (map kind-plural (sort monopolies)))))
                (and (nil? parts) stores (pos? stores)) (conj (str "Stores " stores))
                (and cold (pos? cold)) (conj (str cold " will freeze"))
                hint (conj hint))]
    {:title (str (str/upper-case (name player)) who (when out? "  -  out"))
     :points (str (or points 0) " / " target)
     :lines (cond-> []
              parts (conj (str "Land " (:land parts 0) "  ·  Buildings " (:buildings parts 0)
                               "  ·  Stores " (:stores parts 0)))
              (seq buffs) (into (pack buffs "  ·  " panel-chars)))}))

;; --- camera ------------------------------------------------------------------

;; Zoom is the camera's orthographic scale (the width of ground in view),
;; set on the running camera every frame, so it can change smoothly.
(def ortho-range [14.0 36.0])
(def default-ortho 22.0)

(defn- clamp-ortho [o]
  (let [[lo hi] ortho-range] (max lo (min hi (double o)))))

(defn pinch-ortho
  "Apply one frame's pinch amount `m` (GHOST's int(magnification * 125),
  about 1 per event; positive spreads the fingers) to ortho scale `o`."
  [o m]
  (clamp-ortho (* o (Math/exp (* -0.012 m)))))

(defn wheel-ortho
  "One mouse-wheel notch: `delta` -1 zooms in, 1 zooms out, by a quarter."
  [o delta]
  (clamp-ortho (* o (Math/pow 1.25 delta))))

(defn clamp-target
  "Keep the camera's ground target within a tile of the board."
  [{:keys [width height]} [x y]]
  [(max -1.0 (min (double width) (double x)))
   (max -1.0 (min (double height) (double y)))])

(defn edge-direction
  "Screen-edge scroll direction for a normalized pointer `[nx ny]` (y grows
  downward), as [right up]."
  [[nx ny]]
  (let [m 0.015]
    (if-not (and (<= 0.0 nx 1.0) (<= 0.0 ny 1.0))
      [0 0]
      [(cond (< nx m) -1 (> nx (- 1 m)) 1 :else 0)
       (cond (< ny m) 1 (> ny (- 1 m)) -1 :else 0)])))

;; --- hover tooltip -------------------------------------------------------------

(def ^:private seat-order [:red :green :blue :yellow])
(def ^:private building-names {:farm "Farm" :mine "Mine" :lumber-mill "Lumber mill"})

(def ^:private harvest-gifts
  "What holding a building gives through the seasons with harvest rules
  (mirrors game/income and game/armed)."
  {:farm {:autumn "+1 unit a turn"}
   :mine {:spring "units count double" :summer "units count double"}
   :lumber-mill {:winter "+1 unit a turn"}})

(def ^:private season-names [[:spring "Spring"] [:summer "Summer"] [:autumn "Autumn"] [:winter "Winter"]])

(defn- building-gifts
  "Tooltip lines on what a building of `kind` is worth and gives."
  [{:keys [scoring season-rules yields winter-supply?]} kind]
  (let [{:keys [building monopoly monopoly-size]} scoring
        rules (or season-rules :off)
        kind-name (str/lower-case (building-names kind))]
    (cond-> []
      building (conj (str building " points while held"
                          (when monopoly
                            (str ", +" monopoly " with "
                                 (if (= 2 monopoly-size) "a second " (str monopoly-size " of each "))
                                 kind-name))))
      (not= :off rules)
      (into (for [[season label] season-names
                  :let [gift (when (not= :stores rules) (get-in harvest-gifts [kind season]))
                        bank (when (not= :harvest rules) (get-in yields [kind season]))
                        parts (cond-> [] gift (conj gift) (and bank (pos? bank)) (conj (str "banks " bank " a round")))]
                  :when (seq parts)]
              (str label ": " (str/join ", " parts))))
      (and winter-supply? (= :lumber-mill kind)) (conj "Keeps groups beside it from freezing"))))

(defn tip-lines
  "Lines for the tooltip over `coord`, or nil when there is nothing to say
  (bare land, or no tile under the pointer)."
  [view coord]
  (when coord
    (let [{:keys [kind owner forces] :as b} (get-in view [:buildings coord])
          castle (get-in view [:castles coord])
          unit (get-in view [:units coord])
          domain (get-in view [:domains coord])
          land (get-in view [:control coord])
          cap #(str/capitalize (name %))]
      (not-empty
        (cond-> []
          b (conj (str (building-names kind) (if owner (str " held by " (name owner)) " (contested)")))
          (and b (seq forces))
          (conj (str/join "  ·  " (for [[p f] (sort-by (fn [[p f]] [(- f) (.indexOf seat-order p)]) forces)]
                                    (str (name p) " " f))))
          b (into (building-gifts view kind))
          castle (conj (str (cap (:owner castle)) " castle" (when (:ruin? castle) " (ruin)")))
          unit (conj (str (cap (:owner unit)) " unit"))
          (:cold? unit) (conj "will freeze when winter ends")
          domain (conj (str (cap (:owner domain)) " domain  ·  " (:size domain) " tiles, garrison "
                            (:garrison domain)))
          (and land (not domain) (not unit) (not b) (not castle)) (conj (str (cap land) " land"))
          (and (= :group (:woods-shelter view)) (contains? (:woods view) coord))
          (conj "Woods  ·  keeps a group in it warm"))))))

(def tip-text-size
  "Font size of the tooltip label, in HUD units."
  0.32)

(defn tip-size
  "[width height] of the panel behind `lines`, in HUD units."
  [lines]
  (let [chars (reduce max 0 (map count lines))]
    [(+ 0.7 (* chars 0.38 tip-text-size))
     (+ 0.4 (* (count lines) 1.1 tip-text-size))]))

(defn fade
  "Alpha `a` moved toward `target` over a frame of `dt` seconds: about a
  sixth of a second from nothing to full."
  [a target dt]
  (let [step (* 6.5 dt)]
    (if (< a target) (min target (+ a step)) (max target (- a step)))))

(defn to-camera
  "World point `p` in the frame of a camera at `pos` with row-major
  orientation `r` (columns are the camera's axes in world space)."
  [pos r p]
  (let [[a b c d e f g h i] r
        [x y z] (mapv - p pos)]
    [(+ (* a x) (* d y) (* g z))
     (+ (* b x) (* e y) (* h z))
     (+ (* c x) (* f y) (* i z))]))
