(ns cornerer
  "A benchmark for the AI: a scripted opponent that walls off the board's
  corners with diagonal lines, the cheapest enclosure there is (n units
  wall about n²/2 tiles). It takes the corner its castle is nearest,
  through the castle, then the next line out, and so on; a line is the
  cheapest 8-connected chain from one edge to the other inside a band
  around the diagonal. One game: jolt -M:cornerer SEED SEAT [PLAYOUTS],
  SEAT the bot's colour."
  (:require [hegemony.rules.game :as game] [hegemony.rules.board :as board]
            [hegemony.ai.search :as search]))

(defn- line [s p [cx cy] c]
  (let [b (:board s)
        mine? (fn [t] (or (= p (get-in s [:units t :owner])) (= p (get-in s [:castles t]))
                          (= p (get-in s [:analysis :buildings t :owner]))))
        free? (fn [t] (not (or (contains? (:units s) t) (contains? (:buildings s) t) (contains? (:castles s) t))))
        m (fn [[x y]] (+ (Math/abs (- x cx)) (Math/abs (- y cy))))
        cost (fn [t] (cond (> (Math/abs (- (m t) c)) 1) nil (mine? t) 0 (free? t) 1 :else nil))
        start (filter cost (for [y (range (:height b))] [cx y]))
        dist (atom (into {} (map (fn [t] [t (cost t)]) start)))
        prev (atom {})]
    (loop [frontier (into (sorted-set) (map (fn [t] [(cost t) t]) start))]
      (when-let [[d t :as e] (first frontier)]
        (let [[x y] t
              nb (for [dx [-1 0 1] dy [-1 0 1] :when (not= 0 dx dy)
                       :let [n [(+ x dx) (+ y dy)]] :when (board/in-bounds? b n) :when (cost n)] n)]
          (recur (reduce (fn [fr n]
                           (let [nd (+ d (cost n))]
                             (if (< nd (get @dist n 1e9))
                               (do (swap! dist assoc n nd) (swap! prev assoc n t) (conj fr [nd n]))
                               fr)))
                         (disj frontier e) nb)))))
    (let [ends (filter #(= cy (second %)) (keys @dist))
          end (when (seq ends) (apply min-key @dist ends))]
      (when end (filter free? (take-while some? (iterate @prev end)))))))

(defn corner-move [s p]
  (let [b (:board s)
        [hx hy :as home] (game/home s p)
        corners (for [cx [0 (dec (:width b))] cy [0 (dec (:height b))]] [cx cy])
        corner (apply min-key #(board/manhattan home %) corners)
        c0 (board/manhattan home corner)]
    (some (fn [c] (when-let [todo (seq (line s p corner c))]
                    [:place (apply min-key #(board/manhattan home %) todo)]))
          (range c0 (+ (:width b) (:height b)) 3))))

(defn play [seed bot-seat iters]
  (loop [s (game/new-game (assoc board/default-config :players 2) seed) moves 0]
    (if (or (:winner s) (> moves 3000))
      {:seed seed :bot bot-seat :winner (:winner s) :victory (:victory s) :round (get-in s [:turn :round])
       :points (into {} (map (fn [p] [p (game/score-parts s p)])) (game/players s))}
      (let [p (get-in s [:turn :player])
            action (if (= p bot-seat)
                     (let [m (corner-move s p)]
                       (if (and m (:ok? (game/apply-action s m))) m [:end-turn]))
                     (:action (search/run s {:seed (+ seed moves) :max-iterations iters})))
            r (game/apply-action s action)
            r (if (:ok? r) r (game/apply-action s [:end-turn]))]
        (recur (:state r) (inc moves))))))

(defn -main [& [seed seat iters]]
  (prn (play (parse-long seed) (keyword seat) (parse-long (or iters "30")))))
