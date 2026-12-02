(ns hegemony.events
  (:require [domino.core :as domino]
            [hegemony.rules.board :as board]
            [hegemony.rules.game :as game]
            [hegemony.rules.view :as view]))

(def ^:private required-state-keys
  [:config :seed :board :units :buildings :revealed :tokens :armed :turn :history :winner])

(defn- coordinate? [board coord]
  (and (vector? coord)
       (= 2 (count coord))
       (every? integer? coord)
       (board/in-bounds? board coord)))

(def ^:private player? (set board/seats))

(defn- valid-scenario? [state]
  (let [{:keys [board config units buildings revealed turn tokens armed]} state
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
           (every? (fn [[p c]] (and (player? p) (coordinate? board c))) (:starts board))
           (every? (fn [[c u]] (and (coordinate? board c) (player? (:owner u)))) units)
           (every? (fn [[c b]] (and (coordinate? board c)
                                    (not (contains? units c))
                                    (contains? #{:farm :mine :lumber-mill} (:kind b))))
                   buildings)
           (every? player? seats)
           (every? (fn [[c p]] (and (coordinate? board c) (player? p))) (:castles state))
           (every? #(coordinate? board %) (:walls state))
           (every? (fn [p] (and (set? (get revealed p))
                                (every? #(coordinate? board %) (get revealed p))))
                   seats)
           (every? #(nat-int? (get tokens %)) seats)
           (every? #(boolean? (get armed %)) seats)
           (player? (:player turn))
           (pos-int? (:round turn))
           (nat-int? (:placements-remaining turn))
           (vector? (:history state))
           (or (nil? (:winner state)) (player? (:winner state)) (= :draw (:winner state)))))))

(defn apply-command [game-state handoff? [command & args]]
  (if (and handoff? (contains? #{:place :build :wall :expand :end-turn} command))
    {:state game-state
     :result {:ok? false :reason :handoff}
     :handoff? true}
    (case command
      :place
      (let [result (game/place game-state (first args))]
        {:state (:state result)
         :result (dissoc result :state)
         :handoff? (if (and (:ok? result) (:turn-ended? result))
                     true
                     handoff?)})

      (:build :wall :expand)
      (let [result (game/apply-action game-state [command (first args)])]
        {:state (:state result)
         :result (dissoc result :state)
         :handoff? (if (and (:ok? result) (:turn-ended? result))
                     true
                     handoff?)})

      :end-turn
      (let [state' (game/end-turn game-state)]
        {:state state'
         :result {:ok? true :turn-ended? true}
         :handoff? true})

      :confirm-handoff
      {:state game-state
       :result {:ok? true}
       :handoff? false}

      :new-game
      (let [[config seed] args
            state' (game/new-game config seed)]
        {:state state'
         :result {:ok? true}
         :handoff? false})

      :load-state
      (let [state (first args)]
        (if (valid-scenario? state)
          {:state (game/settle state)
           :result {:ok? true}
           :handoff? false}
          {:state game-state
           :result {:ok? false :reason :invalid-scenario}
           :handoff? handoff?}))

      :refresh
      {:state game-state :result {:ok? true} :handoff? handoff?}

      {:state game-state
       :result {:ok? false :reason :unknown-command}
       :handoff? handoff?})))

(defn- schema []
  {:model [[:command {:id :command}]
           [:game-state {:id :game-state}]
           [:action {:id :action}]
           [:handoff? {:id :handoff?}]
           [:reveal-all? {:id :reveal-all?}]
           [:mode {:id :mode}]
           [:human-color {:id :human-color}]
           [:ai-color {:id :ai-color}]
           [:view {:id :view}]]
   :events [{:id :apply-command
             :inputs [:command]
             :outputs [:action :game-state :handoff?]
             :handler (fn [_ {:keys [command]} _]
                        (let [{:keys [state result handoff?]}
                              (apply-command (:game-state command)
                                             (:handoff? command)
                                             (:command command))]
                          {:action result
                           :game-state state
                           :handoff? handoff?}))}
            {:id :project-view
             :inputs [:game-state :action :handoff? :reveal-all? :mode :human-color]
             :outputs [:view]
             :handler (fn [_ {:keys [game-state action handoff? reveal-all? mode human-color]} _]
                        (let [player (if (= :ai mode)
                                       human-color
                                       (get-in game-state [:turn :player]))]
                          {:view (assoc (view/project game-state player reveal-all?)
                                        :handoff? handoff?
                                        :last-result action)}))}]})

(defn initialize
  ([state] (initialize state {}))
  ([state {:keys [mode human-color ai-color]
           :or {mode :ai human-color :red ai-color :blue}}]
   (domino/initialize (schema)
                      {:game-state state
                       :handoff? false
                       :reveal-all? false
                       :mode mode
                       :human-color human-color
                       :ai-color ai-color})))

(defn db [context]
  (:domino.core/db context))

(defn dispatch [context command]
  (let [{:keys [game-state handoff?]} (db context)]
    (domino/transact context [[[:command] {:command command
                                           :game-state game-state
                                           :handoff? handoff?}]])))

(defn set-reveal-all [context flag]
  (domino/transact context [[[:reveal-all?] (boolean flag)]]))
