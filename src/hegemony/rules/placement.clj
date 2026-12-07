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
  buildings that give it no supply, when the group is enclosed: it reaches
  at most `limit` tiles, or `home` (the owner's castle) is given and out of
  reach. Nil when the group is free."
  [board units supply? owner group limit home]
  (loop [pending (vec group)
         seen (set group)]
    (cond
      (and (> (count seen) limit) (or (nil? home) (contains? seen home))) nil
      (empty? pending) (when (or (<= (count seen) limit) (not (contains? seen home))) seen)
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
  reach at most `limit` tiles, or not its castle `home`, without crossing
  enemy units. A nil `limit` checks liberties only; a nil `home` (no
  castle) checks the size limit only."
  ([board units supply? player limit] (dead-units board units supply? player limit nil))
  ([board units supply? player limit home]
   (loop [groups (filter #(= player (get-in units [(first %) :owner])) (all-groups units))
          settled #{}
          dead #{}]
     (if-let [g (first groups)]
       (if (contains? settled (first g))
         (recur (rest groups) settled dead)
         (if (empty? (liberties board units supply? g))
           (recur (rest groups) (into settled g) (into dead g))
           (if-let [area (and limit (enclosure board units supply? player g limit home))]
             ;; every one of the player's units in the pocket shares its fate
             (let [inside (filter #(= player (get-in units [% :owner])) area)]
               (recur (rest groups) (into settled inside) (into dead inside)))
             (recur (rest groups) (into settled g) dead))))
       dead))))
