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
  (let [{:keys [player round placements-remaining structures-remaining]} (:turn view)
        team (str/upper-case (name player))]
    {:color player
     :title (cond
              (and (= :ai mode) (= player human-color)) "YOUR TURN"
              (contains? (ai-colors options) player) (str team " (AI) IS MOVING")
              :else (str team "'S TURN"))
     ;; what is left of the turn: units, and the one build or expand
     :detail (str "Round " round "   ·   "
                  (str/join "  +  " (cond-> []
                                      (pos? (or placements-remaining 0)) (conj (plural placements-remaining "unit"))
                                      (pos? (or structures-remaining 0)) (conj "build or expand"))))}))

(def ^:private kind-plural {:farm "farms" :mine "mines" :lumber-mill "lumber mills"})

(defn player-panel
  "Header and lines for one player's panel: points towards the target,
  buffs, monopolies and supplies. Building counts are only present for the
  viewer, so the armament hint shows on their own panel."
  [player {:keys [armed? income tokens points monopolies out? mines mills]}
   {:keys [mode human-color target] :as options}]
  (let [who (cond (not= :ai mode) ""
                  (= player human-color) "  (you)"
                  (contains? (ai-colors options) player) "  (AI)"
                  :else "")
        buffs (cond-> []
                armed? (conj "Armed: units count double")
                (and income (> income 1)) (conj "Farm: +1 unit per turn")
                (seq monopolies) (conj (str "Monopoly: "
                                            (str/join ", " (map kind-plural (sort monopolies))))))
        hint (when (and (not armed?) mines (pos? (+ mines mills)))
               (str "Mine " (min mines 1) "/1  Mill " (min mills 1) "/1 for armament"))]
    {:title (str (str/upper-case (name player)) who (when out? "  -  out"))
     :lines (-> [(str (or points 0) " / " target " points")]
                (into (cond hint (conj buffs hint)
                            (empty? buffs) ["No buffs yet"]
                            :else buffs))
                (conj (str "Left: " (plural (or tokens 0) "building"))))}))

;; --- camera ------------------------------------------------------------------

(def zoom-levels
  "Orthographic scales of the cameras on the rig. UPBGE ignores ortho_scale
  changes at runtime, so zooming switches between pre-built cameras."
  [14.0 18.0 22.0 28.0 36.0])

(def default-zoom 2)

(defn step-zoom [index delta]
  (max 0 (min (dec (count zoom-levels)) (+ index delta))))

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
