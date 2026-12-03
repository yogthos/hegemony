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
                  (when-let [season (:season view)] (str (str/capitalize (name season)) "   ·   "))
                  (plural (or placements-remaining 0) "unit"))}))

(def ^:private next-season {:spring :summer :summer :autumn :autumn :winter :winter :spring})

(def ^:private harvest-notes
  {:spring "mines arm their holders" :summer "mines arm their holders"
   :autumn "harvest, +1 unit per farm" :winter "lumber mills give +1 unit"})

(def ^:private kind-names {:farm "farms" :mine "mines" :lumber-mill "lumber mills"})

(defn- paying [yields season]
  (for [k [:farm :mine :lumber-mill]
        :let [n (get-in yields [k season] 0)] :when (pos? n)]
    (str (kind-names k) " bank " n " a round")))

(defn season-note
  "What the season pays now, and how long it lasts."
  [{:keys [season season-rules season-left yields winter-supply?]}]
  (if (or (nil? season) (= :off season-rules))
    ""
    (let [parts (cond
                  (and winter-supply? (= :winter season))
                  ["groups not beside your castle or a held mill freeze when it ends"]
                  :else
                  (cond-> []
                    (not= :stores season-rules) (conj (harvest-notes season))
                    (not= :harvest season-rules) (into (paying yields season))))
          later (if (and season-left (> season-left 1))
                  (str season-left " rounds left")
                  (str "next: " (name (next-season season))))]
      (str (str/capitalize (name season)) ": "
           (if (seq parts) (str/join ", " parts) "nothing to bank")
           "   ·   " later))))

(def ^:private kind-plural {:farm "farms" :mine "mines" :lumber-mill "lumber mills"})

(defn player-panel
  "Header and lines for one player's panel: points towards the target,
  buffs, monopolies and supplies. Building counts are only present for the
  viewer, so the armament hint shows on their own panel."
  [player {:keys [armed? income points monopolies out? mines mills stores cold parts]}
   {:keys [mode human-color target] :as options}]
  (let [who (cond (not= :ai mode) ""
                  (= player human-color) "  (you)"
                  (contains? (ai-colors options) player) "  (AI)"
                  :else "")
        buffs (cond-> []
                armed? (conj "Armed: units count double")
                (and income (> income 1)) (conj (str "Income: " income " units per turn"))
                (seq monopolies) (conj (str "Monopoly: "
                                            (str/join ", " (map kind-plural (sort monopolies))))))
        ;; the breakdown replaces the old stores line
        buffs (cond-> buffs
                (and (nil? parts) stores (pos? stores)) (conj (str "Stores: " stores " points"))
                (and cold (pos? cold)) (conj (str "Cold: " cold (if (= 1 cold) " unit" " units") " will freeze")))
        hint (when (and (not armed?) mines (pos? (+ mines mills)) (not (:seasonal? options)))
               (str "Mine " (min mines 1) "/1  Mill " (min mills 1) "/1 for armament"))]
    {:title (str (str/upper-case (name player)) who (when out? "  -  out"))
     :lines (-> [(str (or points 0) " / " target " points")]
                (cond-> (and parts (pos? (reduce + 0 (vals parts))))
                  (conj (str "Land " (:land parts 0) "  ·  Buildings " (:buildings parts 0)
                             "  ·  Stores " (:stores parts 0))))
                (into (cond hint (conj buffs hint)
                            (empty? buffs) ["No buffs yet"]
                            :else buffs)))}))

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
          castle (conj (str (cap (:owner castle)) " castle" (when (:ruin? castle) " (ruin)")))
          unit (conj (str (cap (:owner unit)) " unit"))
          (:cold? unit) (conj "will freeze when winter ends")
          domain (conj (str (cap (:owner domain)) " domain  ·  " (:size domain) " tiles, garrison "
                            (:garrison domain)))
          (and land (not domain) (not unit) (not b) (not castle)) (conj (str (cap land) " land")))))))

(def tip-text-size
  "Font size of the tooltip label, in HUD units."
  0.32)

(defn tip-size
  "[width height] of the panel behind `lines`, in HUD units."
  [lines]
  (let [chars (reduce max 0 (map count lines))]
    [(+ 0.7 (* chars 0.55 tip-text-size))
     (+ 0.34 (* (count lines) 1.45 tip-text-size))]))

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
