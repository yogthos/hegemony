(ns hegemony.upbge.models
  "Pure low-poly geometry for the board's prefabs.

  A part is {:verts [[x y z] ...] :faces [[i ...] ...] :mats [kw ...]} with
  one material keyword per face. Models are merged parts; `compile-model`
  turns one into verts, faces, per-face material indices and the material
  list, ready for bpy/add-mesh!."
  (:require [hegemony.rules.random :as random]))

(def tau (* 2.0 Math/PI))

;; --- part constructors -------------------------------------------------------

(defn lathe
  "Solid of revolution. `profile` is [[radius z] ...] bottom to top; a zero
  radius at either end becomes a point. `band-mats` gives a material per
  band (last one repeats); caps use :bottom-mat / :top-mat."
  [profile segments {:keys [band-mats top-mat bottom-mat phase jitter seed]
                     :or {phase 0.0 jitter 0.0 seed 1}}]
  (let [rolls (random/uniform-floats seed (* segments (count profile)))
        ring (fn [i [r z]]
               (if (zero? r)
                 [[0.0 0.0 z]]
                 (mapv (fn [j]
                         (let [a (+ phase (* tau (/ j segments)))
                               k (+ 1.0 (* jitter (- (nth rolls (+ j (* i segments))) 0.5)))]
                           [(* r k (Math/cos a)) (* r k (Math/sin a)) z]))
                       (range segments))))
        rings (vec (map-indexed ring profile))
        offsets (vec (reductions + 0 (map count rings)))
        verts (vec (apply concat rings))
        band-mat (fn [i] (nth band-mats (min i (dec (count band-mats)))))
        bands (for [i (range (dec (count rings)))
                    :let [a (nth rings i) b (nth rings (inc i))
                          oa (nth offsets i) ob (nth offsets (inc i))]]
                (cond
                  (= 1 (count a))
                  (for [j (range segments)]
                    [[oa (+ ob (mod (inc j) segments)) (+ ob j)] (band-mat i)])
                  (= 1 (count b))
                  (for [j (range segments)]
                    [[(+ oa j) (+ oa (mod (inc j) segments)) ob] (band-mat i)])
                  :else
                  (for [j (range segments)
                        :let [j' (mod (inc j) segments)]]
                    [[(+ oa j) (+ oa j') (+ ob j') (+ ob j)] (band-mat i)])))
        first-ring (first rings) last-ring (last rings)
        caps (concat
               (when (and bottom-mat (> (count first-ring) 1))
                 [[(vec (reverse (range 0 segments))) bottom-mat]])
               (when (and top-mat (> (count last-ring) 1))
                 [[(vec (range (- (count verts) segments) (count verts))) top-mat]]))
        faces (concat (apply concat bands) caps)]
    {:verts verts :faces (mapv first faces) :mats (mapv second faces)}))

(defn box
  "Axis-aligned box of size [w d h] with its base centred at the origin."
  [[w d h] mat & [top-mat]]
  (let [x (/ w 2.0) y (/ d 2.0)]
    {:verts [[(- x) (- y) 0] [x (- y) 0] [x y 0] [(- x) y 0]
             [(- x) (- y) h] [x (- y) h] [x y h] [(- x) y h]]
     :faces [[0 3 2 1] [4 5 6 7] [0 1 5 4] [1 2 6 5] [2 3 7 6] [3 0 4 7]]
     :mats [mat (or top-mat mat) mat mat mat mat]}))

(defn gable-roof
  "Triangular prism roof of footprint [w d], ridge along x, height h."
  [[w d h] mat & [end-mat]]
  (let [x (/ w 2.0) y (/ d 2.0) e (or end-mat mat)]
    {:verts [[(- x) (- y) 0] [x (- y) 0] [x y 0] [(- x) y 0]
             [(- x) 0 h] [x 0 h]]
     :faces [[0 1 5 4] [2 3 4 5] [1 2 5] [3 0 4] [0 3 2 1]]
     :mats [mat mat e e mat]}))

(defn ball [r segments rings mat & [opts]]
  (lathe (vec (for [i (range (inc rings))
                    :let [t (* Math/PI (/ i rings))]]
                [(if (or (zero? i) (= i rings)) 0.0 (* r (Math/sin t)))
                 (- r (* r (Math/cos t)))]))
         segments
         (merge {:band-mats [mat]} opts)))

;; --- transforms --------------------------------------------------------------

(defn- map-verts [part f] (update part :verts #(mapv f %)))

(defn translate [part [dx dy dz]]
  (map-verts part (fn [[x y z]] [(+ x dx) (+ y dy) (+ z dz)])))

(defn scale [part [sx sy sz]]
  (map-verts part (fn [[x y z]] [(* x sx) (* y sy) (* z sz)])))

(defn rotate-z [part a]
  (let [c (Math/cos a) s (Math/sin a)]
    (map-verts part (fn [[x y z]] [(- (* x c) (* y s)) (+ (* x s) (* y c)) z]))))

(defn rotate-y [part a]
  (let [c (Math/cos a) s (Math/sin a)]
    (map-verts part (fn [[x y z]] [(+ (* x c) (* z s)) y (- (* z c) (* x s))]))))

(defn rotate-x [part a]
  (let [c (Math/cos a) s (Math/sin a)]
    (map-verts part (fn [[x y z]] [x (- (* y c) (* z s)) (+ (* y s) (* z c))]))))

(defn merge-parts [& parts]
  (reduce (fn [acc p]
            (let [n (count (:verts acc))]
              {:verts (into (:verts acc) (:verts p))
               :faces (into (:faces acc) (map (fn [f] (mapv #(+ n %) f)) (:faces p)))
               :mats (into (:mats acc) (:mats p))}))
          {:verts [] :faces [] :mats []}
          (remove nil? (flatten (map #(if (map? %) [%] %) parts)))))

(defn compile-model
  "{:verts :faces :material-indices :materials} from a merged part."
  [part]
  (let [materials (vec (distinct (:mats part)))
        index (zipmap materials (range))]
    {:verts (:verts part)
     :faces (:faces part)
     :materials materials
     :material-indices (mapv index (:mats part))}))

;; --- the board's prefabs -----------------------------------------------------

(def ^:private slab-r (* 0.485 (Math/sqrt 2.0)))

(defn tile [top side]
  ;; chunky slab, top at z=0, small chamfer like a cut turf block
  (lathe [[(* 0.97 slab-r) -0.55] [slab-r -0.09] [(* 0.9 slab-r) 0.0]]
         4 {:band-mats [side top] :top-mat top :bottom-mat side :phase (/ Math/PI 4)}))

(defn pine [h seed]
  (merge-parts
    (lathe [[0.045 0] [0.04 (* 0.25 h)]] 5 {:band-mats [:trunk]})
    (lathe [[0.0 (* 0.18 h)] [(* 0.26 h) (* 0.2 h)] [0.0 (* 0.72 h)]] 7
           {:band-mats [:leaf-dark :leaf-dark] :bottom-mat :leaf-dark :jitter 0.25 :seed seed
            :phase (* 0.7 seed)})
    (lathe [[0.0 (* 0.48 h)] [(* 0.19 h) (* 0.5 h)] [0.0 h]] 7
           {:band-mats [:leaf :leaf] :jitter 0.25 :seed (inc seed) :phase (* 1.3 seed)})))

(defn forest-deco []
  (merge-parts
    (translate (pine 0.62 3) [-0.17 -0.12 0])
    (translate (pine 0.48 5) [0.2 0.05 0])
    (translate (pine 0.38 7) [-0.05 0.24 0])
    (translate (pine 0.3 9) [0.22 -0.27 0])))

(defn rock [r h seed mat]
  (lathe [[(* 1.0 r) 0] [(* 0.92 r) (* 0.45 h)] [(* 0.55 r) (* 0.85 h)] [0.0 h]] 6
         {:band-mats [mat] :bottom-mat mat :jitter 0.45 :seed seed :phase seed}))

(defn mountain-deco []
  (merge-parts
    (translate (rock 0.32 0.62 11 :rock) [-0.06 0.02 0])
    (translate (lathe [[0.14 0.0] [0.0 0.14]] 6 {:band-mats [:snow] :jitter 0.4 :seed 4})
               [-0.06 0.02 0.5])
    (translate (rock 0.17 0.3 13 :rock-light) [0.24 -0.2 0])
    (translate (rock 0.12 0.2 17 :rock) [-0.27 -0.26 0])))

(defn tuft [seed]
  (lathe [[0.05 0] [0.0 0.13]] 4 {:band-mats [:grass-tuft] :jitter 0.6 :seed seed :phase seed}))

(defn field-deco []
  (merge-parts
    (for [[i [x y]] (map-indexed vector [[-0.28 -0.2] [0.25 0.28] [0.1 -0.3] [-0.2 0.26] [0.3 -0.05]])]
      (translate (tuft (+ 20 i)) [x y 0]))
    (translate (ball 0.035 5 3 :flower) [0.05 0.1 0.0])
    (translate (ball 0.03 5 3 :flower-blue) [-0.1 -0.05 0.0])))

(defn fog-tile []
  (merge-parts
    (lathe [[(* 0.99 slab-r) -0.55] [(* 1.0 slab-r) 0.02] [(* 0.88 slab-r) 0.08]]
           4 {:band-mats [:fog-side :fog] :top-mat :fog :bottom-mat :fog-side :phase (/ Math/PI 4)})
    (translate (scale (ball 0.22 7 4 :cloud {:jitter 0.2 :seed 2}) [1.2 1 0.55]) [-0.12 -0.08 0.0])
    (translate (scale (ball 0.16 7 4 :cloud {:jitter 0.2 :seed 3}) [1 1.2 0.6]) [0.2 0.16 0.0])))

(declare knight*)

(defn knight [team armed?]
  (scale (knight* team armed?) [1.45 1.45 1.45]))

(defn knight* [team armed?]
  (let [cloth (keyword (str (name team) "-cloth"))
        dark (keyword (str (name team) "-dark"))]
    (merge-parts
      (lathe [[0.2 0.0] [0.2 0.04] [0.0 0.045]] 10 {:band-mats [dark] :top-mat dark :bottom-mat dark})
      ;; tunic: a flared cone
      (lathe [[0.0 0.04] [0.17 0.045] [0.13 0.2] [0.07 0.3] [0.0 0.31]] 8
             {:band-mats [cloth]})
      (translate (ball 0.1 8 5 :skin) [0 0 0.27])
      ;; pointed cap
      (lathe [[0.0 0.33] [0.105 0.34] [0.0 0.5]] 8 {:band-mats [cloth]})
      ;; round shield
      (translate (rotate-y (lathe [[0.0 0.0] [0.1 0.0] [0.1 0.03] [0.0 0.03]] 8
                                  {:band-mats [dark :metal dark]})
                           (/ Math/PI 2))
                 [0.14 0.0 0.16])
      (when armed?
        [(translate (lathe [[0.015 0] [0.015 0.55]] 4 {:band-mats [:trunk]}) [-0.15 0.05 0.04])
         (translate (lathe [[0.04 0] [0.0 0.12]] 4 {:band-mats [:gold]}) [-0.15 0.05 0.58])]))))

(defn farm []
  (merge-parts
    (translate (box [0.4 0.3 0.24] :wood) [-0.05 0.1 0])
    (translate (gable-roof [0.48 0.38 0.2] :thatch :wood) [-0.05 0.1 0.24])
    (translate (box [0.09 0.02 0.14] :door) [-0.05 -0.051 0])
    (for [i (range 3)]
      (translate (box [0.5 0.06 0.07] :wheat) [0.0 (+ -0.28 (* 0.1 i)) 0]))))

(defn mine []
  (merge-parts
    (rock 0.36 0.42 31 :rock)
    (translate (box [0.2 0.06 0.2] :door) [0 -0.33 0])
    (translate (box [0.04 0.06 0.24] :wood) [-0.12 -0.36 0])
    (translate (box [0.04 0.06 0.24] :wood) [0.12 -0.36 0])
    (translate (box [0.28 0.07 0.05] :wood) [0 -0.36 0.22])
    (translate (box [0.14 0.1 0.08] :metal) [0.3 -0.3 0])
    (translate (ball 0.06 6 3 :gold) [0.3 -0.3 0.06])))

(defn lumber-mill []
  (let [log (fn [len] (rotate-y (lathe [[0.05 0] [0.05 len]] 6
                                       {:band-mats [:bark] :top-mat :log-end :bottom-mat :log-end})
                                (/ Math/PI 2)))]
    (merge-parts
      (translate (box [0.36 0.32 0.22] :bark) [0.06 0.08 0])
      (translate (gable-roof [0.46 0.42 0.16] :roof-green :bark) [0.06 0.08 0.22])
      (translate (box [0.09 0.02 0.13] :door) [0.06 -0.081 0])
      (translate (log 0.34) [-0.37 -0.25 0.05])
      (translate (log 0.34) [-0.37 -0.15 0.05])
      (translate (log 0.34) [-0.37 -0.2 0.13])
      ;; saw blade
      (translate (rotate-x (lathe [[0.0 0.0] [0.11 0.0] [0.11 0.02] [0.0 0.02]] 10
                                  {:band-mats [:metal]})
                           (/ Math/PI 2))
                 [0.34 -0.12 0.14]))))

(defn banner [mat]
  (merge-parts
    (lathe [[0.015 0] [0.015 0.62]] 4 {:band-mats [:trunk]})
    (translate (ball 0.03 5 3 :gold) [0 0 0.6])
    (translate (box [0.2 0.015 0.13] mat) [0.1 0 0.44])))

(defn ghost
  "A model recoloured entirely in translucent material `mat`, for the
  placement preview under the pointer."
  [part mat]
  (let [p (merge-parts part)]
    (assoc p :mats (vec (repeat (count (:mats p)) mat)))))

(defn claim-ring [mat]
  ;; flat square frame hugging the tile edge
  (let [o 0.47 i 0.39 z 0.012
        verts [[(- o) (- o) z] [o (- o) z] [o o z] [(- o) o z]
               [(- i) (- i) z] [i (- i) z] [i i z] [(- i) i z]]]
    {:verts verts
     :faces [[0 1 5 4] [1 2 6 5] [2 3 7 6] [3 0 4 7]]
     :mats (vec (repeat 4 mat))}))

(defn cursor [mat]
  (let [o 0.54 i 0.42 z 0.03
        verts [[(- o) (- o) z] [o (- o) z] [o o z] [(- o) o z]
               [(- i) (- i) z] [i (- i) z] [i i z] [(- i) i z]]]
    {:verts verts
     :faces [[0 1 5 4] [1 2 6 5] [2 3 7 6] [3 0 4 7]]
     :mats (vec (repeat 4 mat))}))

(def teams [:red :green :blue :yellow])

(defn castle
  "A small keep with four corner towers; `team` colours the roofs and the
  flag, nil makes a roofless ruin."
  [team]
  (let [roof (when team (keyword (str (name team) "-cloth")))
        tower (fn [x y]
                (translate
                  (merge-parts
                    (lathe [[0.11 0.0] [0.11 0.46] [0.13 0.47] [0.13 0.52] [0.0 0.52]] 8
                           {:band-mats [:castle-stone :castle-stone :castle-stone :castle-stone]})
                    (when roof
                      (lathe [[0.0 0.52] [0.15 0.52] [0.0 0.74]] 8 {:band-mats [roof]})))
                  [x y 0]))
        o 0.27]
    (merge-parts
      (translate (box [0.5 0.5 0.36] :castle-stone) [0 0 0])
      (translate (box [0.16 0.02 0.18] :door) [0 -0.251 0])
      (tower (- o) (- o)) (tower o (- o)) (tower (- o) o) (tower o o)
      (if roof
        [(translate (gable-roof [0.54 0.54 0.2] roof :castle-stone) [0 0 0.36])
         (translate (lathe [[0.012 0] [0.012 0.38]] 4 {:band-mats [:trunk]}) [0 0 0.5])
         (translate (box [0.16 0.012 0.1] roof) [0.08 0 0.76])]
        ;; rubble where the roof fell in
        [(translate (rock 0.12 0.1 7 :rock) [0.05 -0.05 0.36])
         (translate (rock 0.08 0.08 11 :rock-light) [-0.1 0.08 0.36])]))))

(defn wall-block
  "A neutral stone wall filling a tile, with merlons along the top."
  []
  (let [m (fn [x y] (translate (box [0.16 0.16 0.12] :wall-stone) [x y 0.34]))]
    (merge-parts
      (box [0.84 0.84 0.34] :wall-stone)
      (translate (box [0.86 0.86 0.03] :wall-cap) [0 0 0.31])
      (for [x [-0.3 0 0.3] y [-0.3 0.3]] (m x y))
      (for [y [0] x [-0.3 0.3]] (m x y)))))

(defn prefabs
  "prefab-name → part."
  []
  (merge
    {"P-tile-field" (tile :meadow :dirt)
     "P-tile-forest" (tile :forest-floor :dirt)
     "P-tile-mountain" (tile :stone :cliff)
     "P-fog" (fog-tile)
     "P-deco-field" (field-deco)
     "P-deco-forest" (forest-deco)
     "P-deco-mountain" (mountain-deco)
     "P-farm" (farm)
     "P-mine" (mine)
     "P-lumber-mill" (lumber-mill)
     "P-castle-ruin" (castle nil)
     "P-wall" (wall-block)
     "P-ghost-wall" (ghost (wall-block) :ghost-wall)
     "P-banner-none" (banner :cream)
     "P-cursor" (cursor :cursor)
     "P-cursor-build" (cursor :cursor-build)}
    (into {}
          (for [t teams
                :let [n (name t)
                      cloth (keyword (str n "-cloth"))
                      claim (keyword (str n "-claim"))
                      g (keyword (str "ghost-" n))]
                entry [[(str "P-unit-" n) (knight t false)]
                       [(str "P-unit-" n "-armed") (knight t true)]
                       [(str "P-castle-" n) (castle t)]
                       [(str "P-banner-" n) (banner cloth)]
                       [(str "P-claim-" n) (claim-ring claim)]
                       [(str "P-cursor-" n) (cursor claim)]
                       [(str "P-ghost-unit-" n) (ghost (knight t false) g)]
                       [(str "P-ghost-farm-" n) (ghost (farm) g)]
                       [(str "P-ghost-mine-" n) (ghost (mine) g)]
                       [(str "P-ghost-lumber-mill-" n) (ghost (lumber-mill) g)]]]
            entry))))

(def palette
  "Material colors, Tunic-like: saturated, warm sun, cool shadows."
  {:meadow [0.46 0.78 0.20] :forest-floor [0.18 0.52 0.20] :stone [0.50 0.47 0.58]
   :dirt [0.58 0.32 0.16] :cliff [0.42 0.38 0.55]
   :fog [0.11 0.13 0.27] :fog-side [0.07 0.08 0.18] :cloud [0.30 0.34 0.55]
   :grass-tuft [0.70 0.82 0.30] :flower [0.98 0.85 0.30] :flower-blue [0.55 0.70 1.0]
   :trunk [0.42 0.26 0.14] :leaf [0.20 0.55 0.30] :leaf-dark [0.11 0.38 0.25]
   :rock [0.46 0.44 0.54] :rock-light [0.60 0.58 0.66] :snow [0.96 0.97 1.0]
   :red-cloth [0.88 0.26 0.14] :red-dark [0.45 0.10 0.08]
   :blue-cloth [0.16 0.42 0.92] :blue-dark [0.07 0.16 0.42]
   :green-cloth [0.20 0.68 0.30] :green-dark [0.06 0.28 0.12]
   :yellow-cloth [0.98 0.76 0.12] :yellow-dark [0.50 0.34 0.04]
   :castle-stone [0.86 0.80 0.70] :wall-stone [0.66 0.62 0.58] :wall-cap [0.80 0.77 0.72]
   :skin [0.98 0.84 0.66] :metal [0.75 0.78 0.82] :gold [1.0 0.78 0.25]
   :wood [0.78 0.58 0.36] :thatch [0.92 0.74 0.32] :door [0.22 0.13 0.08]
   :wheat [0.95 0.82 0.38] :bark [0.50 0.33 0.20] :log-end [0.90 0.75 0.50]
   :roof-green [0.26 0.48 0.36] :cream [0.96 0.93 0.84]
   :red-claim [0.95 0.35 0.20] :blue-claim [0.25 0.55 1.0]
   :green-claim [0.30 0.90 0.35] :yellow-claim [1.0 0.82 0.20]
   :cursor [1.0 0.88 0.35] :cursor-build [0.45 1.0 0.55]
   :water [0.02 0.26 0.40] :island [0.40 0.27 0.18]
   :hud-text [1.6 1.55 1.45] :hud-panel [0.05 0.06 0.13] :hud-accent [1.0 0.80 0.30]
   :ghost-red [1.0 0.45 0.32] :ghost-blue [0.42 0.66 1.0]
   :ghost-green [0.45 1.0 0.5] :ghost-yellow [1.0 0.88 0.35] :ghost-wall [0.90 0.88 0.82]
   :hud-red-panel [0.55 0.10 0.05] :hud-blue-panel [0.06 0.18 0.55]
   :hud-green-panel [0.06 0.38 0.12] :hud-yellow-panel [0.55 0.40 0.03]
   :red-text [1.8 0.55 0.35] :blue-text [0.55 0.85 2.0] :hud-dim [0.55 0.55 0.6]
   :green-text [0.6 1.9 0.65] :yellow-text [2.0 1.6 0.4]
   :overlay [0.05 0.06 0.14]})
