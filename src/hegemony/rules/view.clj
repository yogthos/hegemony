(ns hegemony.rules.view
  "Per-player projection of the authoritative state under fog of war."
  (:require [clojure.string :as str]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]))

(defn- known-territory [state player revealed]
  (let [controlled (count (filter #(= player (get-in state [:analysis :control %])) revealed))]
    {:controlled controlled
     :revealed (count revealed)
     :percentage (if (seq revealed) (/ (* 100.0 controlled) (count revealed)) 0.0)}))

(defn project [state player reveal-all?]
  (let [b (:board state)
        revealed (if reveal-all? (set (board/coords b)) (get-in state [:revealed player]))
        visible (fn [m] (into {} (filter (fn [[c _]] (contains? revealed c))) m))
        building-ctl (get-in state [:analysis :buildings])
        out (or (:out state) #{})]
    {:player player
     :width (:width b)
     :height (:height b)
     :seed (:seed state)
     :starts (:starts b)
     :seats (game/players state)
     :revealed revealed
     :terrain (visible (:terrain b))
     :units (into {}
                  (map (fn [[c u]]
                         [c (assoc u :armed? (boolean (get-in state [:armed (:owner u)])))]))
                  (visible (:units state)))
     :buildings (into {}
                      (map (fn [[c bld]] [c (assoc bld :owner (get-in building-ctl [c :owner]))]))
                      (visible (:buildings state)))
     ;; castles are landmarks: everyone knows where every seat started
     :castles (into {} (map (fn [[c p]] [c {:owner p :ruin? (contains? out p)}]))
                    (:castles state))
     :walls (into #{} (filter #(contains? revealed %)) (:walls state))
     :control (visible (get-in state [:analysis :control]))
     ;; domain facts for the tiles in view (tile info, previews)
     :domains (into {}
                    (for [d (get-in state [:analysis :domains])
                          :let [info {:owner (:owner d) :size (count (:tiles d))
                                      :garrison (count (:garrison d))}]
                          c (:tiles d)
                          :when (contains? revealed c)]
                      [c info]))
     :turn (select-keys (:turn state) [:player :round :placements-remaining :structures-remaining])
     :tokens (:tokens state)
     :wall-tokens (:wall-tokens state)
     ;; public standing for every seat; building details only for the viewer
     :players (into {}
                    (map (fn [p]
                           [p (cond-> {:armed? (boolean (get-in state [:armed p]))
                                       :income (game/income state p)
                                       :tokens (get-in state [:tokens p])
                                       :walls (get-in state [:wall-tokens p] 0)
                                       :points (game/score state p)
                                       :monopolies (game/monopolies state p)
                                       :out? (contains? out p)}
                                (= p player)
                                (assoc :farms (game/controlled-buildings state p :farm)
                                       :mines (game/controlled-buildings state p :mine)
                                       :mills (game/controlled-buildings state p :lumber-mill)))]))
                    (game/players state))
     :bonuses {:farms (game/controlled-buildings state player :farm)
               :mines (game/controlled-buildings state player :mine)
               :mills (game/controlled-buildings state player :lumber-mill)
               :armed? (boolean (get-in state [:armed player]))
               :income (game/income state player)}
     :known-territory (if reveal-all?
                        (game/territory state player)
                        (known-territory state player revealed))
     :victory-points (game/victory-points state)
     :winner (:winner state)
     :victory (:victory state)
     :all-visible? (boolean reveal-all?)}))

(def reason-text
  {:occupied "That tile is taken"
   :suicide "Those units would have no liberties"
   :garrisoned "That domain's garrison is too strong to enter"
   :in-domain "Walls cannot go inside a domain"
   :no-walls "No walls left"
   :no-growth "No domain of yours can grow onto that tile"
   :hidden "Reveal a tile before building there"
   :no-tokens "No building tokens left"
   :no-placements "You have placed your unit this turn"
   :no-structure-action "You have already built, walled or expanded this turn"
   :game-over "The game is over"
   :handoff "Pass the device first"
   :not-human-turn "Wait for the AI"})

(defn status-message [view]
  (cond
    (:winner view) (if (= :draw (:winner view))
                     "Stalemate"
                     (str (str/capitalize (name (:winner view))) " wins by " (name (:victory view))))
    (false? (get-in view [:last-result :ok?]))
    (get reason-text (get-in view [:last-result :reason]) "Not allowed")
    (seq (get-in view [:last-result :captured]))
    (str (count (get-in view [:last-result :captured])) " units captured")
    :else ""))
