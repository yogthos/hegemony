(ns hegemony.upbge.tooltip
  "The hover tooltip: a small panel beside the tile under the pointer that
  fades in, follows the pointer from tile to tile and fades out over bare
  land. Its objects are camera-parented HUD pieces; their alpha comes from
  the object colour (see scene/material), so fading recompiles nothing."
  (:require [clojure.string :as str]
            [hegemony.hud :as hud]
            [hegemony.input :as input]
            [hegemony.state :as state]
            [hegemony.upbge.scene :as scene]
            [upbge-jolt.bge :as bge]
            [upbge-jolt.bridge :as b]
            [upbge-jolt.game :as game]))

(def ^:private panel-name "TipPanel")
(def ^:private text-name "HUDTip")

(defonce ^:private tip (atom {:alpha 0.0 :lines nil :coord nil :text nil}))

(defn- times [r [x y z]]
  (let [[a b c d e f g h i] r]
    [(+ (* a x) (* b y) (* c z))
     (+ (* d x) (* e y) (* f z))
     (+ (* g x) (* h y) (* i z))]))

(defn- clear-of
  "Move a panel centred at y (half-height hh, centre x, half-width hw)
  above or below each `[cx cy w h]` blocker it overlaps: the nearer side
  that stays within ±lim, with a small gap."
  [x y hw hh blockers gap lim]
  (reduce (fn [y [bx by bw bh]]
            (if (and (< (Math/abs (- x bx)) (+ hw (/ bw 2.0)))
                     (< (Math/abs (- y by)) (+ hh (/ bh 2.0))))
              (let [sides (sort-by #(Math/abs (- % y))
                                   [(+ by (/ bh 2.0) hh gap) (- by (/ bh 2.0) hh gap)])]
                (or (first (filter #(<= (Math/abs %) lim) sides)) (first sides)))
              y))
          y blockers))

(defn placement
  "Camera-space centre [x y] for a panel of HUD size `[w h]` beside tile
  `coord`: to its right on screen, or its left when that would run off the
  edge; moved off any `blockers` (camera-space [cx cy w h] of HUD panels in
  view) and kept inside the view vertically."
  ([camera-pos r ortho canvas size coord]
   (placement camera-pos r ortho canvas size coord []))
  ([camera-pos r ortho [width height] [w h] [tx ty] blockers]
   (let [k (/ ortho scene/camera-ortho)
         hw (/ ortho 2.0)
         hh (/ ortho 2.0 (/ (double width) height))
         [lx ly] (hud/to-camera camera-pos r [tx ty 0.45])
         gap (* k (+ 0.55 (/ w 2.0)))
         right (+ lx gap)
         x (if (> (+ right (* k (/ w 2.0))) (- hw (* 0.2 k))) (- lx gap) right)
         lim (- hh (* k (+ 0.2 (/ h 2.0))))
         clamp #(max (- lim) (min lim %))
         y (clamp (+ ly (* 0.35 k)))
         y' (clamp (clear-of x y (* k (/ w 2.0)) (* k (/ h 2.0)) blockers (* k 0.15) lim))]
     [x y'])))

(defn- blockers
  "Camera-space rectangles of the HUD panels now showing."
  [k]
  (for [[name [kind [bx by] size]] scene/hud-layout
        :when (and (= :panel kind) (re-find #"(Panel|Button)$" name) (not= name panel-name))
        :let [[w h] size
              obj (bge/object name)]
        :when (and obj (pos? (first (bge/scale obj))))]
    [(* k bx) (* k by) (* k (+ w 0.1)) (* k (+ h 0.1))]))

(defn- frame
  "What the tooltip objects should look like this frame: world positions,
  scales, alpha and the screen rectangle to keep sharp, or :hidden."
  [{:keys [alpha lines coord]}]
  (if (and (pos? alpha) coord lines)
    (let [camera (bge/object scene/camera-name)
          pos (bge/position camera)
          r (bge/orientation camera)
          ortho (:ortho @input/camera)
          canvas (bge/canvas-size)
          [w h :as size] (hud/tip-size lines)
          k (/ ortho scene/camera-ortho)
          [x y] (placement pos r ortho canvas size coord (blockers k))
          at (fn [z] (mapv + pos (times r [x y (* k z)])))
          sx (/ 1.0 ortho)
          sy (/ (/ (double (first canvas)) (second canvas)) ortho)]
      ;; in front of the HUD (its panels sit at -10.2, its text at -10)
      {:panel-at (at -9.7) :text-at (at -9.5)
       :panel-scale [(* k w) (* k h) k] :text-scale [k k k]
       :alpha alpha
       :rect [(+ 0.5 (* sx (- x (* k (/ w 2.0))))) (+ 0.5 (* sy (- y (* k (/ h 2.0)))))
              (+ 0.5 (* sx (+ x (* k (/ w 2.0))))) (+ 0.5 (* sy (+ y (* k (/ h 2.0)))))]})
    :hidden))

(defn- sharp-rect!
  "Tell the tilt-shift filter where the tooltip is, so it stays sharp."
  [rect]
  (try (doseq [[u v] (map vector ["tipX0" "tipY0" "tipX1" "tipY1"] rect)]
         (bge/filter-uniform! 0 u (double v)))
       (catch Exception _ nil)))

(defn- apply-frame!
  "Write `f` to the objects. Every write is a scene change that restarts
  EEVEE's anti-aliasing, so a still tooltip must not touch anything."
  [f]
  (let [panel (bge/object panel-name)
        text (bge/object text-name)]
    (when (and panel text)
      (if (= :hidden f)
        (do (bge/scale! panel [0 0 0])
            (bge/scale! text [0 0 0])
            (sharp-rect! [-1.0 -1.0 -1.0 -1.0]))
        (let [{:keys [panel-at text-at panel-scale text-scale alpha rect]} f]
          (bge/move! panel panel-at)
          (bge/move! text text-at)
          (bge/scale! panel panel-scale)
          (bge/scale! text text-scale)
          (doseq [o [panel text]]
            (b/set! (bge/blender-object o) "color" [1.0 1.0 1.0 alpha]))
          (sharp-rect! rect))))))

(defonce ^:private applied (atom nil))

(defn tick! [dt]
  (let [view (state/active-view)
        coord (:hover @state/ui)
        lines (when view (hud/tip-lines view coord))
        {:keys [alpha text] :as cur} @tip
        alpha' (hud/fade alpha (if lines 1.0 0.0) dt)
        ;; while fading out, keep the last text where it was
        cur' (cond-> (assoc cur :alpha alpha')
               lines (assoc :lines lines :coord coord))
        text' (some->> (:lines cur') (str/join "\n"))
        f (frame cur')]
    (reset! tip cur')
    (when (and text' (not= text' text))
      (scene/set-text! text-name text')
      (swap! tip assoc :text text'))
    (when (not= f @applied)
      (apply-frame! f)
      (reset! applied f))))

(defn start! []
  (reset! tip {:alpha 0.0 :lines nil :coord nil :text nil})
  (reset! applied nil)
  (game/on-frame! :hegemony-tooltip (fn [dt] (tick! dt))))

(defn stop! []
  (game/off-frame! :hegemony-tooltip))
