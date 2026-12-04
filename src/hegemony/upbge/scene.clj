(ns hegemony.upbge.scene
  "Editor-time scene construction and game-time object primitives.

  The .blend holds prefab objects in an excluded `Prefabs` collection. While
  the game runs, board objects are spawned from those prefabs and moved or
  removed; nothing on the board needs to exist ahead of time, so a new seed
  can produce a completely different map."
  (:require [clojure.string :as str]
            [hegemony.hud :as hud]
            [hegemony.upbge.models :as models]
            [hegemony.scenery :as scenery]
            [upbge-jolt.bge :as bge]
            [upbge-jolt.bpy :as bpy]
            [upbge-jolt.bridge :as b]
            [upbge-jolt.game :as game]
            [upbge-jolt.nodes :as nodes]))

(def board-size 20)
(def board-center (let [c (/ (dec board-size) 2.0)] [c c]))
(def camera-name "HegemonyCamera")

;; --- materials ---------------------------------------------------------------

(def ^:private emissive #{:hud-text :hud-panel :hud-accent :hud-frame :hud-header :hud-button :overlay :cursor :frost
                          :red-claim :blue-claim :green-claim :yellow-claim
                          :hud-red-panel :hud-blue-panel :hud-green-panel :hud-yellow-panel
                          :red-text :blue-text :green-text :yellow-text :hud-dim})

(def ^:private ghost #{:ghost-red :ghost-blue :ghost-green :ghost-yellow})

(def ^:private tip
  "Tooltip materials: emissive, with alpha read from the object's colour so
  the tooltip can fade without recompiling its shader."
  #{:tip-text :tip-panel})

(defn material-name [k] (str "H-" (name k)))

(defn material
  "Find or create the material for palette key `k`."
  [k]
  (or (b/lookup (b/data) "materials" (material-name k))
      (let [mat (nodes/material! (material-name k))
            bsdf (nodes/find (nodes/tree mat) "Principled BSDF")
            [r g bl] (get models/palette k [1 0 1])
            color [r g bl 1.0]]
        (when (ghost k)
          ;; translucent and lightly lit so the shape still reads; BLENDED
          ;; because DITHERED alpha needs TAA accumulation, which a running
          ;; game resets every frame
          (when (some #(= "surface_render_method" (:name %)) (b/props mat))
            (b/set! mat "surface_render_method" "BLENDED"))
          (b/set! mat "use_backface_culling" true))
        (when (tip k)
          (b/set! mat "surface_render_method" "BLENDED"))
        (cond
          (tip k)
          (let [nt (nodes/tree mat)
                params (nodes/object-params! nt)]
            (nodes/set-input! bsdf "Base Color" [0 0 0 1])
            (nodes/set-input! bsdf "Emission Color" color)
            (nodes/set-input! bsdf "Emission Strength" 1.0)
            (nodes/set-input! bsdf "Roughness" 1.0)
            (nodes/set-input! bsdf "Specular IOR Level" 0.0)
            (b/call (b/get nt "links") "new" {:output (:a params) :input (nodes/socket bsdf :in "Alpha")}))
          (ghost k)
          (do (nodes/set-input! bsdf "Base Color" color)
              (nodes/set-input! bsdf "Emission Color" color)
              (nodes/set-input! bsdf "Emission Strength" 0.35)
              (nodes/set-input! bsdf "Alpha" 0.6)
              (nodes/set-input! bsdf "Roughness" 0.6))
          (emissive k)
          (do (nodes/set-input! bsdf "Base Color" [0 0 0 1])
              (nodes/set-input! bsdf "Emission Color" color)
              (nodes/set-input! bsdf "Emission Strength" 1.0)
              (nodes/set-input! bsdf "Roughness" 1.0)
              (nodes/set-input! bsdf "Specular IOR Level" 0.0))
          :else
          (do (nodes/set-input! bsdf "Base Color" color)
              (nodes/set-input! bsdf "Roughness" (if (= k :water) 0.25 0.85))
              (nodes/set-input! bsdf "Specular IOR Level" (if (= k :water) 0.6 0.25))))
        mat)))

(defn- refresh-material-colors!
  "Re-apply palette colors to existing materials (live palette tweaks)."
  []
  (doseq [[k [r g bl]] models/palette
          :let [mat (b/lookup (b/data) "materials" (material-name k))]
          :when mat]
    (let [bsdf (nodes/find (nodes/tree mat) "Principled BSDF")]
      (nodes/set-input! bsdf (if (emissive k) "Emission Color" "Base Color") [r g bl 1.0])
      (when (ghost k) (nodes/set-input! bsdf "Emission Color" [r g bl 1.0])))))

;; --- meshes ------------------------------------------------------------------

(defn- remove-object! [name]
  (when-let [obj (bpy/object name)]
    (let [mesh (when (= "MESH" (b/get obj "type")) (b/get obj "data"))]
      (bpy/delete! obj)
      (when (and mesh (zero? (b/get mesh "users")))
        (b/call (b/get (b/data) "meshes") "remove" {:mesh mesh})))))

(defn build-mesh!
  "Mesh named `name` from a model part, with its materials assigned."
  [name part]
  (let [{:keys [verts faces materials material-indices]} (models/compile-model part)
        mesh (bpy/add-mesh! name verts faces)
        mats (b/get mesh "materials")]
    (doseq [k materials]
      (b/call mats "append" {:material (material k)}))
    (b/foreach-set! mesh "polygons" "material_index" material-indices)
    (b/call mesh "update" {})
    mesh))

(defn- collection [name]
  (or (b/lookup (b/data) "collections" name)
      (let [c (b/call (b/get (b/data) "collections") "new" {:name name})]
        (b/call (b/get (b/get (b/root) "collection") "children") "link" {:child c})
        c)))

(defn- hide-collection!
  "Hide (not exclude) a collection: UPBGE converts hidden objects into its
  inactive list, which is what bge/spawn! copies from. Excluded collections
  are not converted at all."
  [name]
  (doseq [layer (b/coll (b/root) "view_layers")]
    (when-let [lc (b/lookup (b/get layer "layer_collection") "children" name)]
      (b/set! lc "exclude" false)
      (b/set! lc "hide_viewport" true))))

(defn- add-to-collection! [coll-name name data]
  (let [obj (bpy/add-object! name data)]
    (b/call (b/get (collection coll-name) "objects") "link" {:object obj})
    obj))

(defn build-prefabs!
  "(Re)build every prefab object from hegemony.upbge.models."
  []
  (collection "Prefabs")
  (doseq [[name part] (models/prefabs)]
    (remove-object! name)
    (add-to-collection! "Prefabs" name (build-mesh! name part)))
  (hide-collection! "Prefabs")
  (count (models/prefabs)))

;; --- environment -------------------------------------------------------------

(defn- static-object! [name part location]
  (remove-object! name)
  (let [obj (add-to-collection! "Environment" name (build-mesh! name part))]
    (b/set! obj "location" location)
    obj))

(defn build-environment! []
  (let [[cx cy] board-center]
    (static-object! "Island"
                    (models/merge-parts
                      (models/lathe (let [r (* 0.7071 (+ board-size 1.2))]
                                      [[(+ r 0.15) -2.2] [(+ r 0.35) -0.75] [r -0.56]]) 4
                                    {:band-mats [:island :meadow] :top-mat :dirt
                                     :phase (/ Math/PI 4)}))
                    [cx cy 0])
    (static-object! "Sea" (models/box [120 120 0.1] :water) [cx cy -1.0])))

(defn- ensure-world! []
  (let [world (or (b/get (b/root) "world")
                  (let [w (b/call (b/get (b/data) "worlds") "new" {:name "HegemonyWorld"})]
                    (b/set! (b/root) "world" w)
                    w))]
    (b/set! world "use_nodes" true)
    (let [bg (nodes/find (b/get world "node_tree") "Background")]
      (nodes/set-input! bg "Color" [0.45 0.62 0.95 1.0])
      (nodes/set-input! bg "Strength" 0.55))
    world))

(def camera-rotation [(Math/toRadians 52.0) 0.0 (Math/toRadians 38.0)])
(def camera-ortho hud/default-ortho)
(def ^:private camera-distance 40.0)

(defn camera-location
  "Camera position looking at ground point `[tx ty]` (default: board centre)."
  ([] (camera-location board-center))
  ([[tx ty]]
   (let [[rx _ rz] camera-rotation
         fwd [(* -1 (Math/sin rz) (Math/sin rx)) (* (Math/cos rz) (Math/sin rx)) (- (Math/cos rx))]
         d camera-distance]
     [(- tx (* d (nth fwd 0))) (- ty (* d (nth fwd 1))) (- (* d (nth fwd 2)))])))

(defn- camera-object! [name ortho]
  (let [camera (or (bpy/object name)
                   (let [data (b/call (b/get (b/data) "cameras") "new" {:name name})]
                     (bpy/link! (bpy/add-object! name data))))
        data (b/get camera "data")]
    (b/set! data "type" "ORTHO")
    (b/set! data "ortho_scale" ortho)
    (b/set! data "clip_end" 200.0)
    camera))

(defn- ensure-camera!
  "The scene camera. Zoom changes its ortho scale while the game runs."
  []
  (doseq [n ["HegemonyCamera-14" "HegemonyCamera-18" "HegemonyCamera-28" "HegemonyCamera-36"]]
    (remove-object! n))
  (let [camera (camera-object! camera-name camera-ortho)]
    (b/set! camera "location" (camera-location))
    (b/set! camera "rotation_euler" camera-rotation)
    (b/set! (b/root) "camera" camera)
    camera))

(defn- ensure-sun! []
  (let [sun (or (bpy/object "HegemonySun")
                (let [data (b/call (b/get (b/data) "lights") "new" {:name "HegemonySun" :type "SUN"})]
                  (bpy/link! (bpy/add-object! "HegemonySun" data))))
        data (b/get sun "data")]
    (b/set! sun "rotation_euler" [(Math/toRadians 40) (Math/toRadians 12) (Math/toRadians -35)])
    (b/set! data "energy" 4.2)
    (b/set! data "color" [1.0 0.93 0.82])
    (b/set! data "angle" 0.05)
    (b/set! data "use_shadow" true)
    sun))

(defn- render-settings! []
  (let [eevee (b/get (b/root) "eevee")
        view (b/get (b/root) "view_settings")]
    (b/set! eevee "taa_samples" 4)
    ;; reprojection blends the previous frame in: changed HUD text shows the
    ;; old and new strings on top of each other for a while
    (b/set! eevee "use_taa_reprojection" false)
    (b/set! eevee "use_raytracing" false)
    (b/set! eevee "use_fast_gi" false)
    ;; UPBGE's PCF shadow filter: smooth soft shadows without per-frame grain
    (b/set! eevee "shadow_use_pcf" true)
    (b/set! eevee "shadow_pcf_offset" 1.5)
    (b/set! view "view_transform" "Standard")
    (b/set! view "look" "None")
    (b/set! view "exposure" 0.15)))

;; --- HUD (text and panels parented to the camera) ----------------------------

(def hud-root "HUDRoot")

(def hud-margin
  "Gap between the HUD and the edge of the view; every block lines up on it."
  0.3)

(def hud-layout
  "name → [kind location size material]. HUDRoot-local coordinates; the
  view spans about ±11 by ±6.2 at the default ortho scale. HUDRoot is
  parented to the camera and scaled with the zoom, so the HUD keeps its
  screen size and position while the map moves underneath it.

  Three blocks sit on a common margin: whose turn it is and End turn at the
  top left, one slim row per seat at the top right, controls along the
  bottom left. A coloured stripe on a block's left edge marks whose it is."
  (let [left (- 11.0 hud-margin) top (- 6.19 hud-margin)
        text-x (+ (- left) 0.35)]
    (merge
      {"TurnPanel" [:panel [(+ (- left) 2.4) (- top 1.0) -10.2] [4.8 2.0] :hud-panel]
       "HUDTurn" [:label [text-x (- top 0.39) -10] 0.42 :hud-text]
       "HUDTurnDetail" [:label [text-x (- top 1.02) -10] 0.28 :hud-text]
       "HUDSeason" [:label [text-x (- top 1.28) -10] 0.26 :hud-accent]
       "EndTurnButton" [:panel [(+ (- left) 1.5) (- top 2.62) -10] [3.0 0.75] :hud-button]
       "HUDEndTurn" [:label [(+ (- left) 1.5) (- top 2.67) -9.8] 0.32 :hud-text]
       ;; bottom strip: AI status over the controls
       "BottomPanel" [:panel [(+ (- left) 4.8) (+ (- top) 0.43) -10.2] [9.6 0.86] :hud-panel]
       "HUDAI" [:label [text-x (+ (- top) 0.63) -10] 0.26 :hud-accent]
       "HUDHelp" [:label [text-x (+ (- top) 0.26) -10] 0.24 :hud-text]
       "HUDMessage" [:label [0 -4.45 -10] 0.4 :hud-accent]
       ;; hover tooltip: moved, sized and faded each frame by upbge.tooltip
       "TipPanel" [:panel [0 0 -10.2] [1 1] :tip-panel]
       "HUDTip" [:label [0 0 -10] hud/tip-text-size :tip-text]
       ;; overlays
       "HUDGameOver" [:label [0 -0.2 -8] 0.8 :hud-text]
       "HUDWinner" [:label [0 1.1 -8] 0.95 :hud-accent]
       "GameOverOverlay" [:panel [0 0 -9] [40 30] :overlay]}
      ;; the turn block's stripe takes the colour of the seat to move
      (into {} (for [seat [:red :green :blue :yellow]]
                 [(str "TurnBanner" (str/capitalize (name seat)))
                  [:panel [(+ (- left) 0.06) (- top 1.0) -10.1] [0.12 2.0]
                   (keyword (str "hud-" (name seat) "-panel"))]]))
      ;; one row per seat, stacked in the order seats fill
      (into {}
            (for [[i seat] (map-indexed vector [:red :blue :green :yellow])
                  :let [tag (str/capitalize (name seat))
                        w 5.0 h 1.4
                        x0 (- left w)
                        y (- top (/ h 2.0) (* i (+ h 0.2)))]
                  entry [[(str tag "Panel") [:panel [(+ x0 (/ w 2.0)) y -10.2] [w h] :hud-panel]]
                         [(str tag "ActiveBar") [:panel [(+ x0 0.06) y -10.1] [0.12 h]
                                                 (keyword (str (name seat) "-claim"))]]
                         [(str "HUD" tag "Title") [:label [(+ x0 0.35) (+ y 0.39) -10] 0.34
                                                   (keyword (str (name seat) "-text"))]]
                         [(str "HUD" tag "Points") [:label [(- left 0.25) (+ y 0.39) -10] 0.34 :hud-text]]
                         [(str "HUD" tag "Buffs") [:label [(+ x0 0.35) (+ y 0.0) -10] 0.28 :hud-text]]]]
              entry)))))

(def ^:private retired-hud ["HUDStats" "HUDBonuses" "HUDSeed" "TopLeftPanel" "TopRightPanel"
                            "WallButton" "HUDWall" "P-wall" "P-ghost-wall" "ExpandButton" "HUDExpand"
                            "HandoffOverlay" "HUDHandoff" "P-fog" "BuildButton" "HUDBuild" "P-cursor-build"
                            "P-ghost-farm-red" "P-ghost-mine-red" "P-ghost-lumber-mill-red"
                            "P-ghost-farm-green" "P-ghost-mine-green" "P-ghost-lumber-mill-green"
                            "P-ghost-farm-blue" "P-ghost-mine-blue" "P-ghost-lumber-mill-blue"
                            "P-ghost-farm-yellow" "P-ghost-mine-yellow" "P-ghost-lumber-mill-yellow"
                            "P-tile-plain" "P-deco-plain" "P-deco-field" "P-deco-forest" "P-deco-mountain"
                            "HUDTile" "TilePanel" "SeasonPanel" "HUDTerritory"])

(def ^:private align-of
  (merge {"HUDHelp" "LEFT" "HUDAI" "LEFT" "HUDTurn" "LEFT" "HUDTurnDetail" "LEFT" "HUDSeason" "LEFT"}
         (into {} (for [t ["Red" "Green" "Blue" "Yellow"] n ["Title" "Buffs"]]
                    [(str "HUD" t n) "LEFT"]))
         (into {} (for [t ["Red" "Green" "Blue" "Yellow"]] [(str "HUD" t "Points") "RIGHT"]))))

(def ^:private align-y-of
  (into {"HUDSeason" "TOP"} (for [t ["Red" "Green" "Blue" "Yellow"]] [(str "HUD" t "Buffs") "TOP"])))

(def ^:private hidden-at-start
  "Everything but red's banner and panel starts hidden; the UI shows the
  seats in play."
  (into #{"GameOverOverlay" "HUDGameOver" "HUDWinner" "TipPanel" "HUDTip"}
        (for [t ["Green" "Blue" "Yellow"]
              n [(str "TurnBanner" t) (str t "Panel") (str t "ActiveBar")
                 (str "HUD" t "Title") (str "HUD" t "Points") (str "HUD" t "Buffs")]]
          n)))

(defn- font []
  (or (b/lookup (b/data) "fonts" "Futura Medium")
      (try (b/call (b/get (b/data) "fonts") "load"
                   {:filepath "/System/Library/Fonts/Supplemental/Futura.ttc"})
           (catch Exception _ nil))))

(defn- ensure-hud-root! [camera]
  (let [root (or (bpy/object hud-root)
                 (bpy/link! (bpy/add-object! hud-root nil)))]
    (b/set! root "parent" camera)
    (b/set! root "location" [0 0 0])
    (b/set! root "rotation_euler" [0 0 0])
    (b/set! root "scale" [1 1 1])
    root))

(def ^:private panel-style
  "Panels drawn with a light frame, and the height of the darker header
  band across the top of those that title a block."
  (merge {"TurnPanel" {:header 0.78} "EndTurnButton" {} "BottomPanel" {}}
         (into {} (for [t ["Red" "Green" "Blue" "Yellow"]] [(str t "Panel") {:header 0.62}]))))

(defn- panel-part
  "Mesh part for a HUD panel: a flat box, plus for styled panels a frame
  just behind it and a header band with a rule under it."
  [name [w h] mat]
  (let [body (models/translate (models/box [w h 0.02] mat) [0 0 -0.01])]
    (if-let [{:keys [header]} (panel-style name)]
      (let [t 0.05]
        (apply models/merge-parts
               body
               (models/translate (models/box [(+ w (* 2 t)) (+ h (* 2 t)) 0.02] :hud-frame) [0 0 -0.04])
               (when header
                 (let [y (- (/ h 2.0) (/ header 2.0))]
                   [(models/translate (models/box [w header 0.02] :hud-header) [0 y 0.0])
                    (models/translate (models/box [w 0.03 0.02] :hud-frame) [0 (- (/ h 2.0) header) 0.005])]))))
      body)))

(defn build-hud! []
  (let [camera (bpy/object camera-name)
        root (ensure-hud-root! camera)
        f (font)]
    (doseq [n retired-hud] (remove-object! n))
    ;; scenery from before the seasonal tilesets
    (doseq [n (scenery/base-names)] (remove-object! n))
    (doseq [[name [kind location size mat]] hud-layout]
      (remove-object! name)
      (let [obj (if (= kind :label)
                  (let [curve (or (b/lookup (b/data) "curves" (str name "-font"))
                                  (b/call (b/get (b/data) "curves") "new"
                                          {:name (str name "-font") :type "FONT"}))]
                    (b/set! curve "size" size)
                    (b/set! curve "align_x" (get align-of name "CENTER"))
                    (b/set! curve "align_y" (get align-y-of name "CENTER"))
                    (b/set! curve "body" "")
                    (when f (b/set! curve "font" f))
                    (bpy/link! (bpy/add-object! name curve)))
                  (let [part (panel-part name size mat)]
                    (bpy/link! (bpy/add-object! name (build-mesh! name part)))))]
        (when (= kind :label) (nodes/assign! obj (material mat)))
        (b/set! obj "visible_shadow" false)
        (b/set! obj "parent" root)
        (b/set! obj "location" location)
        (b/set! obj "rotation_euler" [0 0 0])
        (b/set! obj "scale" (if (hidden-at-start name) [0 0 0] [1 1 1]))))
    (count hud-layout)))

(defn remove-legacy-objects!
  "Drop objects from the pre-prefab board (Tile-*, Unit-*, Resource-*)."
  []
  (doseq [obj (bpy/objects)
          :let [n (bpy/name-of obj)]
          :when (re-find #"^(Tile|Unit|Resource|Fog|HUDResources|Cube)" n)]
    (bpy/delete! obj)))

(defn bootstrap!
  "Build the whole editor scene. Safe to re-run."
  []
  (remove-legacy-objects!)
  (render-settings!)
  (ensure-world!)
  (ensure-camera!)
  (ensure-sun!)
  (build-prefabs!)
  (collection "Environment")
  (build-environment!)
  (build-hud!)
  (refresh-material-colors!)
  true)

;; --- game-time primitives ----------------------------------------------------

(defn object [name]
  (if (game/running?)
    (bge/object name)
    (bpy/object name)))

(defonce ^{:doc "prefab name → parked replicas ready for reuse"} pool (atom {}))

(defn reset-pool! [] (reset! pool {}) nil)

(def ^:private parked [0.0 0.0 -60.0])

(defn spawn!
  "A live copy of prefab `prefab`: a parked one when available, else a new
  replica. UPBGE keeps drawing removed replicas in this build, so pieces
  are recycled rather than removed."
  [prefab]
  (let [[old _] (swap-vals! pool (fn [p] (update p prefab #(when (seq %) (pop %)))))
        obj (peek (get old prefab))]
    (or obj (bge/spawn! prefab))))

(defn place!
  "Move, turn and scale a spawned object."
  [obj {:keys [location rotation scale]}]
  (when location (bge/move! obj location))
  (bge/rotate-to! obj (or rotation [0 0 0]))
  (bge/scale! obj (or scale [1 1 1]))
  obj)

(defn remove!
  "Park a spawned piece for reuse."
  [obj prefab]
  (when obj
    (bge/scale! obj [0 0 0])
    (bge/move! obj parked)
    (swap! pool update prefab (fnil conj []) obj))
  nil)

(defn set-text!
  "Set a HUD label. Writes the curve body even in game: bge/text! does not
  show on these FONT objects in UPBGE's EEVEE path."
  [name text]
  (when-let [obj (object name)]
    (let [bo (if (game/running?) (bge/blender-object obj) obj)]
      (b/set! (b/get bo "data") "body" (str text)))))

(defn set-visible!
  "Show or hide a HUD object by scale. In game the scale is a world scale,
  so a visible object takes its parent's (the zoom-scaled HUD root)."
  [name visible?]
  (when-let [obj (object name)]
    (if (game/running?)
      (bge/scale! obj (if visible?
                        (if-let [p (bge/parent obj)] (bge/scale p) [1 1 1])
                        [0 0 0]))
      (b/set! obj "scale" (if visible? [1 1 1] [0 0 0])))))

(defn apply-camera!
  "Point the running game's camera at ground point `target` with
  orthographic scale `ortho`, and scale the HUD root so the overlay keeps
  its screen size."
  [target ortho]
  (let [rig (bge/object camera-name)
        k (/ ortho camera-ortho)]
    (bge/move! rig (camera-location target))
    (bge/rotate-to! rig camera-rotation)
    (bge/ortho! rig ortho)
    (bge/camera! rig)
    (bge/scale! (bge/object hud-root) [k k k])
    true))

(defn reset-camera! []
  (if (game/running?)
    (apply-camera! board-center hud/default-ortho)
    (ensure-camera!))
  true)
