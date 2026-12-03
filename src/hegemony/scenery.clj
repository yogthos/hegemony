(ns hegemony.scenery
  "Which tile and scatter prefabs dress each board tile. Plain land and
  woods pick one of a few variants per tile, stable for a coordinate, so the
  board doesn't look like one tile repeated. Every prefab comes in one
  colouring per season, named with the season as a suffix.")

(def seasons [:spring :summer :autumn :winter])

(def variants
  "Prefab family → how many numbered variants the models define."
  {"P-tile-plain" 3 "P-deco-plain" 5 "P-tile-woods" 2 "P-deco-woods" 4})

(defn hash01
  "A well-mixed value in [0, 1) for `coord` and `salt`."
  [[x y] salt]
  (let [h (-> (+ (* 374761393 x) (* 668265263 y) (* 2246822519 salt))
              (bit-and 0xffffffff))
        h (bit-and (* (bit-xor h (unsigned-bit-shift-right h 13)) 1274126177) 0xffffffff)
        h (bit-xor h (unsigned-bit-shift-right h 16))]
    (/ (double (mod h 100000)) 100000.0)))

(defn- pick [family coord salt]
  (str family "-" (long (* (variants family) (hash01 coord salt)))))

(defn- in-season [view look]
  (let [suffix (str "-" (name (or (:season view) :spring)))]
    (-> look
        (update :tile str suffix)
        (update :deco #(when % (str % suffix))))))

(defn tile-look
  "{:tile prefab :deco prefab-or-nil} for the ground at `coord`."
  [view coord]
  (let [terrain (get-in view [:terrain coord])]
    (in-season view (cond
      (contains? (:woods view) coord)
      {:tile (pick "P-tile-woods" coord 11) :deco (pick "P-deco-woods" coord 12)}

      (= :plain terrain)
      {:tile (pick "P-tile-plain" coord 13)
       ;; some meadow stays bare
       :deco (when (< (hash01 coord 15) 0.8) (pick "P-deco-plain" coord 14))}

      :else {:tile (str "P-tile-" (name terrain)) :deco nil}))))

(defn base-names
  "Scenery prefabs before the season suffix."
  []
  (concat (for [[family n] variants i (range n)] (str family "-" i))
          ["P-tile-field" "P-tile-forest" "P-tile-mountain"]))

(defn prefab-names
  "Every prefab name `tile-look` can return."
  []
  (for [b (base-names) season seasons] (str b "-" (name season))))
