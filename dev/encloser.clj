(ns encloser
  "A benchmark for the AI: a scripted opponent that walls small domains
  around buildings, using the board edge where it can, the way a human
  picks off buildings one pocket at a time. Each target is a diamond (all
  tiles within Manhattan distance r of the building, r 1 to 3) clipped by
  the board edge; its wall is the ring just outside, which diagonal steps
  close. It finishes the cheapest open ring first.
  One game: jolt -M:encloser SEED SEAT [PLAYOUTS], SEAT the bot's colour."
  (:require [hegemony.rules.game :as game] [hegemony.rules.board :as board]
            [hegemony.rules.regions :as regions]
            [hegemony.ai.search :as search]))

(defn- ring [b [bx by] r]
  (for [dx (range (- (inc r)) (+ r 2)) dy (range (- (inc r)) (+ r 2))
        :when (= (inc r) (+ (Math/abs dx) (Math/abs dy)))
        :let [c [(+ bx dx) (+ by dy)]]
        :when (board/in-bounds? b c)]
    c))

(defn- inside [b [bx by] r]
  (for [dx (range (- r) (inc r)) dy (range (- r) (inc r))
        :when (<= (+ (Math/abs dx) (Math/abs dy)) r)
        :let [c [(+ bx dx) (+ by dy)]]
        :when (board/in-bounds? b c)]
    c))

(defn target-move [s p]
  (let [b (:board s)
        units (:units s)
        mine? (fn [c] (or (= p (get-in units [c :owner])) (= p (get-in s [:castles c]))
                          (= p (get-in s [:analysis :buildings c :owner]))))
        free? (fn [c] (not (or (contains? units c) (contains? (:buildings s) c) (contains? (:castles s) c))))
        owned (into #{} (comp (filter #(= p (:owner %))) (mapcat :tiles))
                    (get-in s [:analysis :domains]))
        plans (for [t (keys (:buildings s))
                    :when (not (owned t))
                    r [1 2 3]
                    :let [wall (ring b t r) in (inside b t r)]
                    ;; nothing of a rival's inside, and the wall buildable
                    :when (not-any? #(let [o (get-in units [% :owner])] (and o (not= o p))) in)
                    :when (not-any? #(and (contains? (:castles s) %) (not= p (get-in s [:castles %]))) in)
                    :when (every? #(or (mine? %) (free? %)) wall)
                    :let [todo (filter free? wall)]
                    :when (seq todo)]
                {:todo todo :cost (count todo) :size (count in)})]
    (when (seq plans)
      (let [{:keys [todo]} (apply min-key (fn [{:keys [cost size]}] (- cost (* 0.1 size))) plans)]
        [:place (first (sort todo))]))))

(defn play [seed bot-seat iters]
  (loop [s (game/new-game (assoc board/default-config :players 2) seed) moves 0]
    (if (or (:winner s) (> moves 3000))
      {:seed seed :bot bot-seat :winner (:winner s) :victory (:victory s) :round (get-in s [:turn :round])
       :points (into {} (map (fn [p] [p (game/score-parts s p)])) (game/players s))}
      (let [p (get-in s [:turn :player])
            action (if (= p bot-seat)
                     (let [m (target-move s p)]
                       (if (and m (:ok? (game/apply-action s m))) m [:end-turn]))
                     (:action (search/run s {:seed (+ seed moves) :max-iterations iters})))
            r (game/apply-action s action)
            r (if (:ok? r) r (game/apply-action s [:end-turn]))]
        (recur (:state r) (inc moves))))))

(defn -main [& [seed seat iters]]
  (prn (play (parse-long seed) (keyword seat) (parse-long (or iters "30")))))
