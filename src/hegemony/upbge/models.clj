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

(defn tuft [seed]
  (lathe [[0.05 0] [0.0 0.13]] 4 {:band-mats [:grass-tuft] :jitter 0.6 :seed seed :phase seed}))

(defn broadleaf
  "A round-crowned tree, `h` tall. A `:leaf-bloom` crown blossoms in spring;
  the default stays green."
  [h seed & [crown]]
  (merge-parts
    (lathe [[0.05 0] [0.035 (* 0.45 h)]] 5 {:band-mats [:trunk]})
    (translate (ball (* 0.3 h) 7 4 (or crown :leaf-light) {:jitter 0.3 :seed seed :phase seed})
               [0 0 (* 0.38 h)])))

(defn bush [r seed]
  (ball r 6 3 :leaf {:jitter 0.35 :seed seed :phase seed}))

(defn woods-deco
  "Tree clumps for woods tiles, one per variant."
  [variant]
  (case variant
    0 (merge-parts
        (translate (pine 0.62 3) [-0.17 -0.12 0])
        (translate (pine 0.48 5) [0.2 0.05 0])
        (translate (pine 0.38 7) [-0.05 0.24 0])
        (translate (pine 0.3 9) [0.22 -0.27 0]))
    1 (merge-parts
        (translate (pine 0.7 21) [0.08 0.1 0])
        (translate (pine 0.42 23) [-0.24 -0.18 0])
        (translate (bush 0.09 25) [0.26 -0.22 0]))
    2 (merge-parts
        (translate (broadleaf 0.6 31) [-0.12 0.1 0])
        (translate (broadleaf 0.45 33 :leaf-bloom) [0.2 -0.15 0])
        (translate (tuft 35) [-0.25 -0.25 0]))
    3 (merge-parts
        (translate (broadleaf 0.66 41 :leaf-bloom) [0.1 0.12 0])
        (translate (pine 0.44 43) [-0.22 -0.1 0])
        (translate (pine 0.32 45) [0.2 -0.25 0])
        (translate (bush 0.08 47) [-0.18 0.27 0]))))

(defn rock [r h seed mat]
  (lathe [[(* 1.0 r) 0] [(* 0.92 r) (* 0.45 h)] [(* 0.55 r) (* 0.85 h)] [0.0 h]] 6
         {:band-mats [mat] :bottom-mat mat :jitter 0.45 :seed seed :phase seed}))

(defn- tufts [seed spots]
  (for [[i [x y]] (map-indexed vector spots)]
    (translate (tuft (+ seed i)) [x y 0])))

(defn- flowers [spots]
  (for [[x y mat] spots]
    (translate (ball 0.032 5 3 mat) [x y 0.0])))

(defn meadow-deco
  "Scatter for plain land, one per variant."
  [variant]
  (case variant
    0 (merge-parts
        (tufts 20 [[-0.28 -0.2] [0.25 0.28] [0.1 -0.3] [-0.2 0.26] [0.3 -0.05]])
        (flowers [[0.05 0.1 :flower] [-0.1 -0.05 :flower-blue]]))
    1 (merge-parts (tufts 50 [[0.2 0.15] [-0.25 -0.1] [0.05 -0.3]]))
    2 (merge-parts
        (tufts 60 [[0.28 0.25]])
        (flowers [[-0.15 0.1 :flower] [-0.05 0.2 :flower] [0.1 -0.12 :flower-pink]
                  [-0.22 -0.08 :flower-blue] [0.2 -0.25 :flower]]))
    3 (merge-parts
        (translate (rock 0.08 0.08 71 :rock-light) [0.18 -0.12 0])
        (translate (rock 0.05 0.05 73 :rock) [0.27 -0.02 0])
        (tufts 75 [[-0.2 0.2] [-0.28 -0.22]]))
    4 (merge-parts
        (translate (bush 0.1 81) [-0.15 0.12 0])
        (translate (bush 0.07 83) [0.0 0.22 0])
        (tufts 85 [[0.25 -0.2]]))))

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

(defn frost
  "Marks a unit winter will take: an icy ring on the ground and an ice
  crystal over its head."
  []
  (merge-parts
    (lathe [[0.44 0.02] [0.3 0.02]] 16 {:band-mats [:frost]})
    (translate (lathe [[0.0 0.0] [0.13 0.17] [0.0 0.4]] 4 {:band-mats [:frost :frost]})
               [0 0 1.0])))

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

(def seasonal-mats
  "Per season, the materials that take another colour. Shapes stay the same."
  {:spring {:leaf-bloom :blossom}
   :summer {:meadow :meadow-summer :meadow-light :meadow-summer-light :meadow-deep :meadow-summer-deep
            :flower-blue :flower :flower-pink :flower :grass-tuft :tuft-summer}
   :autumn {:meadow :meadow-autumn :meadow-light :meadow-autumn-light :meadow-deep :meadow-autumn-deep
            :forest-floor :floor-autumn :forest-floor-light :floor-autumn-light
            :wheat-soil :wheat :grass-tuft :tuft-autumn
            :flower :leaf-orange :flower-blue :leaf-red :flower-pink :leaf-orange
            :leaf-light :leaf-orange :leaf-bloom :leaf-red :leaf :leaf-rust}
   :winter {:meadow :snow :meadow-light :snow-warm :meadow-deep :snow-blue
            :forest-floor :snow-blue :forest-floor-light :snow
            :wheat-soil :snow-warm :stone :snow-blue
            :grass-tuft :snow :flower :snow :flower-blue :snow :flower-pink :snow
            :leaf-light :bare-crown :leaf-bloom :bare-crown :leaf :snow}})

(defn in-season
  "`part` recoloured for `season`."
  [part season]
  (let [m (seasonal-mats season)]
    (update part :mats (fn [mats] (mapv #(get m % %) mats)))))

(defn- scenery
  "Scenery prefabs before the season suffix."
  []
  (merge
    {"P-tile-plain-0" (tile :meadow :dirt)
     "P-tile-plain-1" (tile :meadow-light :dirt)
     "P-tile-plain-2" (tile :meadow-deep :dirt)
     "P-tile-woods-0" (tile :forest-floor :dirt)
     "P-tile-woods-1" (tile :forest-floor-light :dirt)
     "P-tile-field" (tile :wheat-soil :dirt)
     "P-tile-forest" (tile :forest-floor :dirt)
     "P-tile-mountain" (tile :stone :cliff)}
    (into {} (for [i (range 5)] [(str "P-deco-plain-" i) (meadow-deco i)]))
    (into {} (for [i (range 4)] [(str "P-deco-woods-" i) (woods-deco i)]))))

(defn prefabs
  "prefab-name → part."
  []
  (merge
    (into {} (for [[n part] (scenery) season [:spring :summer :autumn :winter]]
               [(str n "-" (name season)) (in-season part season)]))
    {
     "P-farm" (farm)
     "P-mine" (mine)
     "P-lumber-mill" (lumber-mill)
     "P-castle-ruin" (castle nil)
     "P-banner-none" (banner :cream)
     "P-cursor" (cursor :cursor)
     "P-frost" (frost)}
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
                       [(str "P-ghost-unit-" n) (ghost (knight t false) g)]]]
            entry))))

(def palette
  "Material colors, Tunic-like: saturated, warm sun, cool shadows."
  {:meadow [0.46 0.78 0.20] :meadow-light [0.53 0.81 0.25] :meadow-deep [0.40 0.72 0.19]
   :wheat-soil [0.80 0.62 0.24]
   :forest-floor [0.18 0.52 0.20] :forest-floor-light [0.23 0.57 0.21] :stone [0.50 0.47 0.58]
   :dirt [0.58 0.32 0.16] :cliff [0.42 0.38 0.55]
  
   :grass-tuft [0.70 0.82 0.30] :flower [0.98 0.85 0.30] :flower-blue [0.55 0.70 1.0]
   :flower-pink [0.98 0.55 0.70] :leaf-light [0.36 0.66 0.26] :leaf-bloom [0.36 0.66 0.26]
   ;; seasons
   :blossom [0.98 0.62 0.78]
   :meadow-summer [0.40 0.70 0.16] :meadow-summer-light [0.48 0.74 0.18] :meadow-summer-deep [0.34 0.64 0.15]
   :tuft-summer [0.62 0.76 0.22]
   :meadow-autumn [0.70 0.66 0.24] :meadow-autumn-light [0.78 0.68 0.28] :meadow-autumn-deep [0.62 0.58 0.22]
   :floor-autumn [0.52 0.36 0.16] :floor-autumn-light [0.60 0.42 0.18] :tuft-autumn [0.86 0.66 0.26]
   :leaf-orange [0.95 0.52 0.12] :leaf-red [0.84 0.24 0.12] :leaf-rust [0.70 0.34 0.12]
   :snow-warm [0.97 0.95 0.92] :snow-blue [0.84 0.90 0.98] :bare-crown [0.52 0.44 0.40]
   :trunk [0.42 0.26 0.14] :leaf [0.20 0.55 0.30] :leaf-dark [0.11 0.38 0.25]
   :rock [0.46 0.44 0.54] :rock-light [0.60 0.58 0.66] :snow [0.96 0.97 1.0]
   :red-cloth [0.88 0.26 0.14] :red-dark [0.45 0.10 0.08]
   :blue-cloth [0.16 0.42 0.92] :blue-dark [0.07 0.16 0.42]
   :green-cloth [0.20 0.68 0.30] :green-dark [0.06 0.28 0.12]
   :yellow-cloth [0.98 0.76 0.12] :yellow-dark [0.50 0.34 0.04]
   :castle-stone [0.86 0.80 0.70]
   :skin [0.98 0.84 0.66] :metal [0.75 0.78 0.82] :gold [1.0 0.78 0.25]
   :wood [0.78 0.58 0.36] :thatch [0.92 0.74 0.32] :door [0.22 0.13 0.08]
   :wheat [0.95 0.82 0.38] :bark [0.50 0.33 0.20] :log-end [0.90 0.75 0.50]
   :roof-green [0.26 0.48 0.36] :cream [0.96 0.93 0.84]
   :red-claim [0.95 0.35 0.20] :blue-claim [0.25 0.55 1.0]
   :green-claim [0.30 0.90 0.35] :yellow-claim [1.0 0.82 0.20]
   :cursor [1.0 0.88 0.35] :frost [0.1 0.45 1.0]
   :water [0.02 0.26 0.40] :island [0.40 0.27 0.18]
   :hud-text [1.6 1.55 1.45] :hud-panel [0.05 0.06 0.13]
   ;; panel frames and header bands, after Into the Breach's steel trim
   :hud-frame [0.32 0.42 0.62] :hud-header [0.10 0.12 0.24] :hud-button [0.09 0.14 0.27]
   :tip-text [1.6 1.55 1.45] :tip-panel [0.05 0.06 0.13] :hud-accent [1.0 0.80 0.30]
   :ghost-red [1.0 0.45 0.32] :ghost-blue [0.42 0.66 1.0]
   :ghost-green [0.45 1.0 0.5] :ghost-yellow [1.0 0.88 0.35]
   :hud-red-panel [0.55 0.10 0.05] :hud-blue-panel [0.06 0.18 0.55]
   :hud-green-panel [0.06 0.38 0.12] :hud-yellow-panel [0.55 0.40 0.03]
   :red-text [1.8 0.55 0.35] :blue-text [0.55 0.85 2.0] :hud-dim [0.55 0.55 0.6]
   :green-text [0.6 1.9 0.65] :yellow-text [2.0 1.6 0.4]
   :overlay [0.05 0.06 0.14]})
