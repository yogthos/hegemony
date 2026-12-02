(ns hegemony.ai.belief
  "Determinization: sample a complete hidden state consistent with what the
  AI has observed (information-set MCTS, as in KataGo's search over a single
  known board but repeated over sampled worlds)."
  (:require [hegemony.ai.observation :as observation]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.placement :as placement]
            [hegemony.rules.random :as random]
            [hegemony.rules.regions :as regions]))

(defn- sample-terrain [observation seed]
  (let [known (observation/inferred-terrain observation)
        cells (vec (board/coords observation))
        rolls (random/uniform-floats seed (count cells))
        {:keys [mountain forest]} (get-in observation [:config :terrain-share])
        pick (fn [r] (cond (< r mountain) :mountain (< r (+ mountain forest)) :forest :else :field))]
    ;; assign hidden pairs once so the sample stays symmetric
    (reduce (fn [terrain [i c]]
              (if (contains? terrain c)
                terrain
                (let [k (pick (nth rolls i))]
                  (into terrain (map (fn [r] [r k])) (board/rotations observation c)))))
            known
            (map-indexed vector cells))))

(defn- hidden-cells [observation]
  (remove #(or (contains? (:revealed observation) %)
               (contains? (:units observation) %)
               (contains? (:buildings observation) %)
               (contains? (:castles observation) %))
          (board/coords observation)))

(defn- near-first [seed start cells]
  (let [close? #(<= (board/manhattan start %) 5)]
    (concat (random/shuffled seed (filter close? cells))
            (random/shuffled (inc seed) (remove close? cells)))))

(defn- sample-opponent-units
  "Hidden units of one opponent, gathered around its castle; `taken` are
  cells already used by other opponents' samples."
  [observation seed opponent taken]
  (let [visible (count (filter #(= opponent (:owner (val %))) (:units observation)))
        round (get-in observation [:turn :round])
        hidden (max 0 (- (+ round (quot round 4)) visible))
        start (get-in observation [:starts opponent])
        cells (remove taken (hidden-cells observation))]
    (into {}
          (map (fn [c] [c {:owner opponent}]))
          (take hidden (near-first seed start cells)))))

(defn- sample-buildings [observation seed opponents units terrain]
  (let [total (get-in observation [:config :building-tokens])
        placed (- (* (count (:tokens observation)) total) (reduce + (vals (:tokens observation))))
        hidden (max 0 (- placed (count (:buildings observation))))
        cells (remove #(contains? units %) (hidden-cells observation))]
    ;; spread the unseen buildings over the opponents, near their castles
    (loop [buildings (:buildings observation)
           left hidden
           i 0]
      (if (or (zero? left) (empty? opponents))
        buildings
        (let [opponent (nth opponents (mod i (count opponents)))
              c (first (remove #(contains? buildings %)
                               (near-first (+ 3 seed i) (get-in observation [:starts opponent]) cells)))]
          (if c
            (recur (assoc buildings c {:kind (board/building-for (terrain c)) :builder opponent})
                   (dec left) (inc i))
            buildings))))))

(defn- without-dead [b units buildings castles walls opponents]
  (let [strength (fn [_] 1)
        control (regions/building-control b units buildings strength)
        supply? (regions/supply-fn buildings control castles walls)]
    (apply dissoc units (mapcat #(placement/dead-units b units supply? % nil) opponents))))

(defn sample-state [observation seed]
  (let [ai-color (:ai-color observation)
        seats (or (:players observation) [:red :blue])
        out (or (:out observation) #{})
        opponents (vec (remove #(or (= ai-color %) (contains? out %)) seats))
        castles (or (:castles observation) {})
        walls (or (:walls observation) #{})
        terrain (sample-terrain observation seed)
        b {:width (:width observation) :height (:height observation)
           :starts (:starts observation)
           :initial-player (:initial-player observation)
           :terrain terrain}
        units (reduce (fn [us [i opponent]]
                        (merge us (sample-opponent-units observation (+ seed (* 101 i)) opponent
                                                         (set (keys us)))))
                      (:units observation)
                      (map-indexed vector opponents))
        units (merge units (:units observation))
        buildings (sample-buildings observation seed opponents units terrain)
        units (without-dead b units buildings castles walls opponents)
        radius (get-in observation [:config :reveal-radius])
        revealed-by (fn [p] (reduce (fn [cells [c u]]
                                      (if (= p (:owner u))
                                        (placement/reveal-around b cells c radius)
                                        cells))
                                    #{} units))
        state {:config (:config observation)
               :seed 0
               :board b
               :players seats
               :out out
               :castles castles
               :walls walls
               :wall-tokens (or (:wall-tokens observation) {})
               :units units
               :buildings buildings
               :revealed (into {ai-color (:revealed observation)}
                               (map (fn [p] [p (revealed-by p)]))
                               opponents)
               :tokens (:tokens observation)
               :armed (assoc (zipmap seats (repeat false)) ai-color (:armed observation))
               :analysis {}
               :turn (:turn observation)
               :history []
               :winner (:winner observation)
               :victory nil}
        settled (game/settle state)]
    ;; the AI's own armament is known exactly
    (game/recompute (assoc-in settled [:armed ai-color] (:armed observation)))))
