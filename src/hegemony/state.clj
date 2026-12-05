(ns hegemony.state
  (:require [glimmer.ratom :as r]
            [hegemony.hud :as hud]
            [hegemony.rules.board :as board]
            [hegemony.ai.runtime :as ai.runtime]
            [hegemony.events :as events]
            [hegemony.rules.game :as game]
            [hegemony.rules.view :as view]
            [hegemony.sound :as sound]))

(defonce app (r/atom nil))
;; the tile under the pointer
(defonce ui (r/atom {:hover nil}))
;; result of the last real action, kept across refreshes so the HUD can
;; still report captures and refusals
(defonce last-result (r/atom nil))
(def ^:dynamic *ai-command?* false)

(defn- require-app []
  (or @app
      (throw (ex-info "Hegemony has not been started" {}))))

(defn current []
  (:game-state (events/db (:context (require-app)))))

(defn active-view []
  (let [v (:view (events/db (:context (require-app))))]
    (if-let [r @last-result] (assoc v :last-result r) v)))

(def actions #{:place :end-turn})

(defn start!
  "New game. In :ai mode the human plays :human-color and the AI every
  other seat."
  ([config seed] (start! config seed {}))
  ([config seed options]
   (let [seats (board/seats-for (:players config 2))
         human (get options :human-color :red)
         options (merge {:mode :ai
                         :human-color human
                         :ai-colors (set (remove #{human} seats))
                         :search {}}
                        options)
         ;; events still names one AI seat for the viewer; any will do
         options (assoc options :ai-color (first (sort (:ai-colors options))))]
     (ai.runtime/stop!)
     (ai.runtime/reset-memory!)
     (reset! last-result nil)
     (reset! app {:context (events/initialize (game/new-game config seed) options)
                  :options options})
     (current))))

(defn start-hotseat! [config seed]
  (start! config seed {:mode :hotseat}))

(defn- human-turn? []
  (let [{:keys [mode human-color]} (:options (require-app))]
    (or (not= :ai mode)
        (= human-color (get-in (current) [:turn :player])))))

(defn dispatch! [command]
  (if (and (contains? actions (first command))
           (not (human-turn?))
           (not *ai-command?*))
    (assoc (active-view) :last-result {:ok? false :reason :not-human-turn})
    (do
      (when (contains? (conj actions :new-game :load-state) (first command))
        (ai.runtime/stop!))
      (let [before (current)
            _ (swap! app (fn [application]
                           (if application
                             (update application :context events/dispatch command)
                             (throw (ex-info "Hegemony has not been started" {:command command})))))
            {:keys [action]} (events/db (:context @app))]
        (when (and (contains? #{:new-game :load-state} (first command)) (:ok? action))
          (ai.runtime/reset-memory!))
        (when-not (= :refresh (first command))
          (reset! last-result action))
        (when (contains? actions (first command))
          (let [{:keys [mode human-color]} (:options @app)]
            (apply sound/cue! (sound/cues before (current) command action
                                          (if (= :ai mode) human-color :any)))))
        (active-view)))))

(defn view
  ([] (active-view))
  ([player]
   (let [{:keys [game-state action]} (events/db (:context (require-app)))]
     (assoc (view/project game-state player) :last-result action))))

(defn load-scenario! [state]
  (dispatch! [:load-state state]))

(defn explain-region [coord]
  (or (when-let [b (get-in (current) [:analysis :buildings coord])]
        (assoc b :building (get-in (current) [:buildings coord])))
      (first (filter #(contains? (:tiles %) coord)
                     (get-in (current) [:analysis :regions])))))


(defn refresh-view! []
  (when-let [refresh (requiring-resolve 'hegemony.upbge.backend/refresh!)]
    (refresh))
  (dispatch! [:refresh]))

(defn reset-camera! []
  ((requiring-resolve 'upbge-jolt.core/marshal)
   (requiring-resolve 'hegemony.input/reset-view!)))

(defn remount-ui! []
  ((requiring-resolve 'hegemony.upbge.backend/reload!)
   @(requiring-resolve 'hegemony.ui/root)))


(defn ai-stats []
  (let [{:keys [generation worker stats last-error]} @ai.runtime/runtime]
    {:generation generation
     :thinking (some? worker)
     :stats stats
     :last-error last-error}))

(defn ai-tick! []
  (binding [*ai-command?* true]
    (let [{:keys [options]} (require-app)
          {:keys [mode search]} options
          state (current)
          player (get-in state [:turn :player])
          winner (:winner state)
          generation (:generation @ai.runtime/runtime)]
      (when (and (= :ai mode) (contains? (hud/ai-colors options) player) (not winner)
                 (nil? (:last-error @ai.runtime/runtime)))
        (cond
          (ai.runtime/ready? generation)
          (if (not= state (:game-state @ai.runtime/runtime))
            (ai.runtime/stop!)
            (when-let [result (ai.runtime/take-result! generation)]
              (when-not (:error result)
                (let [action (or (:action result) [:end-turn])
                      response (dispatch! action)]
                  ;; a refused move would be searched again: give up the turn
                  (when-not (get-in response [:last-result :ok?])
                    (dispatch! [:end-turn]))))))

          (some? (:worker @ai.runtime/runtime))
          nil

          :else
          (do
            (swap! ai.runtime/runtime assoc :game-state state)
            (ai.runtime/start-search! state search)))))))

(defn ai-retry! []
  (swap! ai.runtime/runtime assoc :last-error nil)
  (ai-tick!))

