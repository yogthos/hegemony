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
                       ;; corners join units too
                       (board/touching current))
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

(defn- reach
  "Tiles reachable from `start` without entering a `blocked?` tile, as a
  boolean array indexed x + w*y."
  ^booleans [board start blocked?]
  (let [w (long (:width board))
        h (long (:height board))
        seen (boolean-array (* w h))
        [sx sy] start]
    (aset seen (+ sx (* w sy)) true)
    (loop [stack [(+ sx (* w sy))]]
      (if-let [j (peek stack)]
        (let [j (long j)
              x (rem j w)
              y (quot j w)
              nexts (cond-> []
                      (> x 0) (conj (dec j))
                      (< x (dec w)) (conj (inc j))
                      (> y 0) (conj (- j w))
                      (< y (dec h)) (conj (+ j w)))
              fresh (filterv (fn [i] (and (not (aget seen i))
                                          (not (blocked? [(rem i w) (quot i w)]))))
                             nexts)]
          (doseq [i fresh] (aset seen i true))
          (recur (into (pop stack) fresh)))
        seen))))

(defn with-castle
  "`units` with `player`'s castle at `home` standing in as one of their
  units, so it joins the groups beside it and shares their liberties."
  [units player home]
  (if home (assoc units home {:owner player :castle? true}) units))

(defn- walled-by
  "The rivals walling `group` in: owners of the enemy units beside it, and
  of the structures beside it that only they draw supply from
  (`structure-owner` gives a castle's owner or a building's holder)."
  [board units structure-owner group]
  (let [owner (get-in units [(first group) :owner])]
    (into #{}
          (comp (mapcat #(board/neighbors board %))
                (remove group)
                (keep (fn [c] (if-let [u (get units c)] (:owner u) (structure-owner c))))
                (remove #{owner}))
          group)))

(defn- captured?
  "No liberties left, and every wall around it one rival's (two colours
  sharing a ring capture nothing)."
  [board units supply? structure-owner group]
  (and (empty? (liberties board units supply? group))
       (<= (count (walled-by board units structure-owner group)) 1)))

(defn castle-fallen?
  "Whether `player`'s castle at `home` and the units joined to it have no
  liberties left, all taken by one rival."
  [board units supply? structure-owner player home]
  (boolean
    (and home
         (let [us (with-castle units player home)]
           (captured? board us supply? structure-owner (unit-group us home))))))

(defn cut-off
  "`player`'s units that one rival walls away from their castle at `home`:
  for each rival, the tiles reachable from the castle without crossing that
  rival's units or the structures supplying only them (its castle, the
  buildings it holds); every unit of `player` outside them. Walls of mixed
  colours do not cut anything off. Nil `home` cuts nothing."
  [board units supply? player home]
  (if-not home
    #{}
    (let [w (long (:width board))
          own (into [] (keep (fn [[c u]] (when (= player (:owner u)) c))) units)
          rivals (into #{} (comp (map :owner) (remove #{player})) (vals units))]
      (into #{}
            (mapcat (fn [rival]
                      (let [wall? (fn [c]
                                    (if-let [u (get units c)]
                                      (= rival (:owner u))
                                      (and (not= c home)
                                           (supply? c rival)
                                           (not (supply? c player)))))
                            seen (reach board home wall?)]
                        (remove (fn [[x y]] (aget seen (+ x (* w y)))) own))))
            rivals))))

(defn dead-units
  "Coordinates of `player`'s units that must be removed: every group one
  rival has taken the last liberty of (the castle at `home` counting as one
  of their units), and every unit one rival has cut off from the castle. A
  nil `home` checks liberties only."
  ([board units supply? structure-owner player] (dead-units board units supply? structure-owner player nil))
  ([board units supply? structure-owner player home]
   (let [us (with-castle units player home)
         breathless (into #{}
                          (comp (filter #(= player (get-in us [(first %) :owner])))
                                (remove #(contains? % home))
                                (filter #(captured? board us supply? structure-owner %))
                                cat)
                          (all-groups us))]
     (into breathless (cut-off board units supply? player home)))))
