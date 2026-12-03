(ns hegemony.events
  (:require [domino.core :as domino]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.view :as view]))

(def ^:private required-state-keys
  [:config :seed :board :units :buildings :armed :turn :history :winner])

(defn- coordinate? [board coord]
  (and (vector? coord)
       (= 2 (count coord))
       (every? integer? coord)
       (board/in-bounds? board coord)))

(def ^:private player? (set board/seats))

(defn- valid-scenario? [state]
  (let [{:keys [board config units buildings turn armed]} state
        seats (or (:players state) [:red :blue])]
    (boolean
      (and (map? state)
           (every? #(contains? state %) required-state-keys)
           (map? config) (map? board)
           (pos-int? (:width board)) (pos-int? (:height board))
           (= (:width board) (:width config))
           (= (:height board) (:height config))
           (map? (:victory-points config))
           (integer? (:seed state))
           (player? (:initial-player board))
           (map? (:terrain board))
           (every? (fn [[c k]] (and (coordinate? board c) (contains? (set board/terrains) k)))
                   (:terrain board))
           (= (count (:terrain board)) (* (:width board) (:height board)))
           (every? #(and (coordinate? board %) (= :plain (get-in board [:terrain %])))
                   (:woods board))
           (every? (fn [[p c]] (and (player? p) (coordinate? board c))) (:starts board))
           (every? (fn [[c u]] (and (coordinate? board c) (player? (:owner u)))) units)
           (every? (fn [[c b]] (and (coordinate? board c)
                                    (not (contains? units c))
                                    (contains? #{:farm :mine :lumber-mill} (:kind b))))
                   buildings)
           (every? player? seats)
           (every? (fn [[c p]] (and (coordinate? board c) (player? p))) (:castles state))
           (every? #(boolean? (get armed %)) seats)
           (player? (:player turn))
           (pos-int? (:round turn))
           (nat-int? (:placements-remaining turn))
           (vector? (:history state))
           (or (nil? (:winner state)) (player? (:winner state)) (= :draw (:winner state)))))))

(defn apply-command [game-state [command & args]]
  (case command
    :place
    (let [result (game/place game-state (first args))]
      {:state (:state result) :result (dissoc result :state)})

    :end-turn
    {:state (game/end-turn game-state) :result {:ok? true :turn-ended? true}}

    :new-game
    (let [[config seed] args]
      {:state (game/new-game config seed) :result {:ok? true}})

    :load-state
    (let [state (first args)]
      (if (valid-scenario? state)
        {:state (game/settle state) :result {:ok? true}}
        {:state game-state :result {:ok? false :reason :invalid-scenario}}))

    :refresh
    {:state game-state :result {:ok? true}}

    {:state game-state :result {:ok? false :reason :unknown-command}}))

(defn- schema []
  {:model [[:command {:id :command}]
           [:game-state {:id :game-state}]
           [:action {:id :action}]
           [:mode {:id :mode}]
           [:human-color {:id :human-color}]
           [:ai-color {:id :ai-color}]
           [:view {:id :view}]]
   :events [{:id :apply-command
             :inputs [:command]
             :outputs [:action :game-state]
             :handler (fn [_ {:keys [command]} _]
                        (let [{:keys [state result]}
                              (apply-command (:game-state command) (:command command))]
                          {:action result
                           :game-state state}))}
            {:id :project-view
             :inputs [:game-state :action :mode :human-color]
             :outputs [:view]
             :handler (fn [_ {:keys [game-state action mode human-color]} _]
                        (let [player (if (= :ai mode)
                                       human-color
                                       (get-in game-state [:turn :player]))]
                          {:view (assoc (view/project game-state player)
                                        :last-result action)}))}]})

(defn initialize
  ([state] (initialize state {}))
  ([state {:keys [mode human-color ai-color]
           :or {mode :ai human-color :red ai-color :blue}}]
   (domino/initialize (schema)
                      {:game-state state
                       :mode mode
                       :human-color human-color
                       :ai-color ai-color})))

(defn db [context]
  (:domino.core/db context))

(defn dispatch [context command]
  (let [{:keys [game-state]} (db context)]
    (domino/transact context [[[:command] {:command command
                                           :game-state game-state}]])))
