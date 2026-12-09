(ns waller
  "A benchmark for the AI: a scripted opponent that only builds the
  cheapest wall across the board between the castles, edge to edge
  (diagonal steps close it too), the way a human cuts the board in half.
  One game: jolt -M:waller SEED SEAT [PLAYOUTS], SEAT the bot's colour.
  Before the wall race terms the AI lost 8 of 8; after, it won 7 of 8."
  (:require [hegemony.rules.game :as game] [hegemony.rules.board :as board]
            [hegemony.ai.search :as search]))

(defn wall-move [s p]
  (let [b (:board s) w (:width b) h (:height b)
        mine? (fn [c] (or (= p (get-in s [:units c :owner])) (= p (get-in s [:castles c]))
                          (= p (get-in s [:analysis :buildings c :owner]))))
        free? (fn [c] (not (or (contains? (:units s) c) (contains? (:buildings s) c) (contains? (:castles s) c))))
        ;; the band of rows between the castles
        ys (sort (map second (keys (:castles s))))
        lo (+ (first ys) 4) hi (- (last ys) 4)
        cost (fn [[x y :as c]] (cond (or (< y lo) (> y hi)) nil (mine? c) 0 (free? c) 1 :else nil))
        start (for [y (range lo (inc hi)) :let [c [0 y]] :when (cost c)] c)
        dist (atom (into {} (map (fn [c] [c (cost c)]) start)))
        prev (atom {})]
    ;; Dijkstra over 8 neighbours
    (loop [frontier (into (sorted-set) (map (fn [c] [(cost c) c]) start))]
      (when-let [[d c :as e] (first frontier)]
        (let [frontier (disj frontier e)
              [x y] c
              nb (for [dx [-1 0 1] dy [-1 0 1] :when (not= 0 dx dy)
                       :let [n [(+ x dx) (+ y dy)]] :when (board/in-bounds? b n) :when (cost n)] n)
              f (reduce (fn [fr n]
                          (let [nd (+ d (cost n))]
                            (if (< nd (get @dist n 1e9))
                              (do (swap! dist assoc n nd) (swap! prev assoc n c) (conj fr [nd n]))
                              fr)))
                        frontier nb)]
          (recur f))))
    (let [ends (filter #(= (dec w) (first %)) (keys @dist))
          end (when (seq ends) (apply min-key @dist ends))
          path (when end (take-while some? (iterate @prev end)))
          todo (filter free? path)]
      (if (seq todo)
        ;; build out from the castle's column first
        (let [cx (first (some (fn [[c o]] (when (= o p) c)) (:castles s)))]
          [:place (apply min-key #(Math/abs (- (first %) cx)) todo)])
        nil))))

(defn play [seed bot-seat iters]
  (loop [s (game/new-game (assoc board/default-config :players 2) seed) moves 0]
    (if (or (:winner s) (> moves 3000))
      {:seed seed :bot bot-seat :winner (:winner s) :victory (:victory s) :round (get-in s [:turn :round])
       :points (into {} (map (fn [p] [p (game/score-parts s p)])) (game/players s))}
      (let [p (get-in s [:turn :player])
            action (if (= p bot-seat)
                     (or (some #(when (:ok? (game/apply-action s %)) %) [(wall-move s p)]) [:end-turn])
                     (:action (search/run s {:seed (+ seed moves) :max-iterations iters})))
            r (game/apply-action s action)
            r (if (:ok? r) r (game/apply-action s [:end-turn]))]
        (recur (:state r) (inc moves))))))

(defn -main [& [seed seat iters]]
  (prn (play (parse-long seed) (keyword seat) (parse-long (or iters "30")))))
