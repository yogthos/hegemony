(ns hegemony.ai.observation
  "What the AI is allowed to know: its own fog-filtered view plus public
  counters (turn, tokens, castles). Terrain repeats every quarter turn by
  the fairness rule, so a revealed tile also tells it the rotated tiles'
  terrain — the same inference a human player can make."
  (:require [hegemony.rules.board :as board]
            [hegemony.rules.view :as view]))

(defn observe [state ai-color rejected-coords]
  (let [projected (view/project state ai-color false)]
    {:width (:width projected)
     :height (:height projected)
     :config (:config state)
     :starts (get-in state [:board :starts])
     :initial-player (get-in state [:board :initial-player])
     :ai-color ai-color
     :turn (:turn projected)
     :players (:seats projected)
     :out (or (:out state) #{})
     :castles (into {} (map (fn [[c k]] [c (:owner k)])) (:castles projected))
     :walls (:walls projected)
     :wall-tokens (:wall-tokens projected)
     :tokens (:tokens projected)
     :armed (get-in projected [:bonuses :armed?])
     :revealed (:revealed projected)
     :terrain (:terrain projected)
     :units (into {} (map (fn [[c u]] [c (select-keys u [:owner])])) (:units projected))
     :buildings (into {} (map (fn [[c b]] [c (select-keys b [:kind :builder])]))
                      (:buildings projected))
     :winner (:winner state)
     :rejected (set rejected-coords)}))

(defn inferred-terrain [observation]
  (reduce (fn [terrain [coord kind]]
            (into terrain (map (fn [c] [c kind])) (board/rotations observation coord)))
          (:terrain observation)
          (:terrain observation)))
