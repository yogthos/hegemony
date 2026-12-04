(ns hegemony.rules.view
  "What a player sees: the whole board, plus their own building details."
  (:require [clojure.string :as str]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]))

(defn project [state player]
  (let [b (:board state)
        building-ctl (get-in state [:analysis :buildings])
        out (or (:out state) #{})
        ;; units winter would take: shown through the winter
        cold (if (= :winter (game/season state)) (game/cold-units state) #{})]
    {:player player
     :width (:width b)
     :height (:height b)
     :seed (:seed state)
     :starts (:starts b)
     :seats (game/players state)
     :terrain (:terrain b)
     :woods (:woods b #{})
     :season (game/season state)
     :season-rules (game/season-rules state)
     :season-left (game/season-left state)
     :yields (game/season-yields state)
     :winter-supply? (boolean (game/rounds-to-thaw state))
     :woods-shelter (game/woods-shelter state)
     :units (into {}
                  (map (fn [[c u]]
                         [c (cond-> (assoc u :armed? (boolean (get-in state [:armed (:owner u)])))
                              (contains? cold c) (assoc :cold? true))]))
                  (:units state))
     :buildings (into {}
                      (map (fn [[c bld]] [c (assoc bld :owner (get-in building-ctl [c :owner])
                                                  :forces (get-in building-ctl [c :forces] {}))]))
                      (:buildings state))
     ;; castles are landmarks: everyone knows where every seat started
     :castles (into {} (map (fn [[c p]] [c {:owner p :ruin? (contains? out p)}]))
                    (:castles state))
     :control (get-in state [:analysis :control])
     ;; domain facts by tile (tile info, previews)
     :domains (into {}
                    (for [d (get-in state [:analysis :domains])
                          :let [info {:owner (:owner d) :size (count (:tiles d))
                                      :garrison (count (:garrison d))}]
                          c (:tiles d)]
                      [c info]))
     :turn (select-keys (:turn state) [:player :round :placements-remaining])
     ;; public standing for every seat; building details only for the viewer
     :players (into {}
                    (map (fn [p]
                           [p (cond-> {:armed? (boolean (get-in state [:armed p]))
                                       :income (game/income state p)
                                       :points (game/score state p)
                                       :parts (game/score-parts state p)
                                       :monopolies (game/monopolies state p)
                                       :stores (game/stores state p)
                                       :cold (count (filter #(= p (get-in state [:units % :owner])) cold))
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
     :victory-points (game/victory-points state)
     :scoring (merge (:scoring board/default-config) (get-in state [:config :scoring]))
     :winner (:winner state)
     :victory (:victory state)}))

(def reason-text
  {:occupied "That tile is taken"
   :suicide "Those units would have no liberties"
   :garrisoned "That domain's garrison is too strong to enter"
   :no-placements "You have placed your unit this turn"
   :game-over "The game is over"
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
