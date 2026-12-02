(ns hegemony.ai.runtime
  (:require [glimmer.ratom :as r]
            [hegemony.ai.search :as search]))

(defonce runtime
  (r/atom {:generation 0
         :worker nil
         :stop? nil
         :observations []
         :rejected {}
         :stats nil
         :last-error nil}))

(defn start-search! [observation options]
  (let [stop? (atom false)
        id (inc (:generation @runtime))
        worker (future
                 (try
                   (search/run observation (assoc options :stop? stop?))
                   (catch Throwable error
                     {:error (ex-message error) :error-data (ex-data error)})))]
    (when-let [previous-stop (:stop? @runtime)]
      (reset! previous-stop true))
    (swap! runtime assoc
           :generation id
           :worker worker
           :worker-id id
           :stop? stop?
           :stats nil
           :last-error nil)
    id))

(defn ready? [id]
  (and (= id (:generation @runtime))
       (= id (:worker-id @runtime))
       (some? (:worker @runtime))
       (realized? (:worker @runtime))))

(defn take-result! [id]
  (when (ready? id)
    (let [result @(:worker @runtime)]
      (if (= id (:generation @runtime))
        (do
          (swap! runtime assoc
                 :worker nil
                 :stats (if (:error result) nil result)
                 :last-error (or (:error result) (:error-data result)))
          result)
        nil))))

(defn stop! []
  (when-let [stop? (:stop? @runtime)]
    (reset! stop? true))
  (:generation (swap! runtime
                      (fn [state]
                        (-> state
                            (update :generation inc)
                            (assoc :worker nil :worker-id nil :stop? nil))))))

(defn record-observation! [observation]
  (swap! runtime update :observations conj observation)
  observation)

(defn record-rejection!
  "Remember a tile the AI seat `player` was refused (hidden occupant)."
  [player coord]
  (swap! runtime update-in [:rejected player] (fnil conj #{}) coord)
  coord)

(defn reset-memory! []
  (swap! runtime assoc :observations [] :rejected {} :stats nil :last-error nil)
  true)
