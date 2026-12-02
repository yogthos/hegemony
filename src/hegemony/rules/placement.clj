(ns hegemony.rules.placement
  "Connected groups, liberties, Go-style capture and enclosure.

  `supply?` is `(fn [coord owner])` deciding whether a non-unit tile is a
  liberty for `owner`: plain ground always is, a building only for the
  player that controls it."
  (:require [hegemony.rules.board :as board]))

(defn unit-group [units coord]
  (if-let [owner (get-in units [coord :owner])]
    (loop [pending [coord]
           visited #{}]
      (if-let [current (peek pending)]
        (if (contains? visited current)
          (recur (pop pending) visited)
          (recur (into (pop pending)
                       (filter #(= owner (get-in units [% :owner])))
                       (board/adjacent current))
                 (conj visited current)))
        visited))
    #{}))

(defn liberties [board units supply? group]
  (let [owner (get-in units [(first group) :owner])]
    (into #{}
          (comp (mapcat #(board/neighbors board %))
                (remove #(contains? units %))
                (filter #(supply? % owner)))
          group)))

(defn all-groups [units]
  (loop [coords (seq (keys units))
         visited #{}
         groups []]
    (if-let [coord (first coords)]
      (if (contains? visited coord)
        (recur (next coords) visited groups)
        (let [group (unit-group units coord)]
          (recur (next coords) (into visited group) (conj groups group))))
      groups)))

(defn- enclosure
  "Tiles `owner` can reach from `group` without crossing enemy units or
  buildings that give it no supply, or nil once more than `limit` are
  reachable (the group is not enclosed)."
  [board units supply? owner group limit]
  (loop [pending (vec group)
         seen (set group)]
    (cond
      (> (count seen) limit) nil
      (empty? pending) seen
      :else
      (let [current (peek pending)
            next (remove (fn [c]
                           (or (contains? seen c)
                               (if-let [u (get units c)]
                                 (not= owner (:owner u))
                                 (not (supply? c owner)))))
                         (board/neighbors board current))]
        (recur (into (pop pending) next) (into seen next))))))

(defn dead-units
  "Coordinates of `player`'s units that must be removed: every group with
  no liberties, and every group enclosed by the enemy, i.e. one that can
  reach at most `limit` tiles without crossing enemy units. A nil `limit`
  checks liberties only."
  [board units supply? player limit]
  (loop [groups (filter #(= player (get-in units [(first %) :owner])) (all-groups units))
         settled #{}
         dead #{}]
    (if-let [g (first groups)]
      (if (contains? settled (first g))
        (recur (rest groups) settled dead)
        (if (empty? (liberties board units supply? g))
          (recur (rest groups) (into settled g) (into dead g))
          (if-let [area (and limit (enclosure board units supply? player g limit))]
            ;; every one of the player's units in the pocket shares its fate
            (let [inside (filter #(= player (get-in units [% :owner])) area)]
              (recur (rest groups) (into settled inside) (into dead inside)))
            (recur (rest groups) (into settled g) dead))))
      dead)))

(defn reveal-around [board revealed [x y] radius]
  (into revealed
        (for [dy (range (- radius) (inc radius))
              dx (range (- radius) (inc radius))
              :let [coord [(+ x dx) (+ y dy)]]
              :when (board/in-bounds? board coord)]
          coord)))
