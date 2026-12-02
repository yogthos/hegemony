(ns hegemony.ai.search
  (:require [hegemony.ai.belief :as belief]
            [hegemony.ai.policy :as policy]
            [hegemony.rules.game :as game]
            [hegemony.rules.random :as random]))

(def default-params
  {:cpuct-exploration 1.0
   :cpuct-exploration-log 0.45
   :cpuct-exploration-base 500
   :root-fpu-reduction 0.1
   :fpu-reduction 0.2
   :rollout-depth 0
   :tree-depth 5
   :belief-samples 12
   :max-time-ms 1200})

(defn explore-selection-value [explore-scaling prior child-weight child-utility perspective]
  (+ (* perspective child-utility)
     (/ (* explore-scaling prior) (inc child-weight))))

(defn fpu-value [parent-utility reduction policy-mass-visited perspective]
  (let [reduction (* reduction (Math/sqrt policy-mass-visited))]
    (if (pos? perspective)
      (- parent-utility reduction)
      (+ parent-utility reduction))))

(defn- average [total weight]
  (if (pos? weight) (/ total weight) 0.0))

(defn- visits [node]
  (if node (:visits @node) 0))

(defn- node-value [node]
  (average (:utility-sum @node) (:weight-sum @node)))

(defn- new-node [action evaluation]
  (atom {:action action
         :evaluation evaluation
         :visits 0
         :weight-sum 0.0
         :utility-sum 0.0
         :utility-sq-sum 0.0
         :win-loss-sum 0.0
         :score-sum 0.0
         :score-sq-sum 0.0
         :lead-sum 0.0
         :children {}}))

(defn- add-leaf-value! [node evaluation]
  (swap! node
         (fn [stats]
           (-> stats
               (update :visits inc)
               (update :weight-sum + 1.0)
               (update :utility-sum + (:utility evaluation))
               (update :utility-sq-sum + (* (:utility evaluation) (:utility evaluation)))
               (update :win-loss-sum + (:win-loss evaluation))
               (update :score-sum + (:score-mean evaluation))
               (update :score-sq-sum + (:score-mean-sq evaluation))
               (update :lead-sum + (:lead evaluation))))))

(defn- explore-scaling [params total-child-weight]
  (let [base (:cpuct-exploration-base params)]
    (* (+ (:cpuct-exploration params)
          (* (:cpuct-exploration-log params)
             (Math/log (/ (+ total-child-weight base) base))))
       (Math/sqrt (+ total-child-weight 0.01)))))

(defn- apply-action [state action]
  (:state (game/apply-action state action)))

(defn- candidates-at [state root? observation]
  (if root?
    (policy/candidate-actions state (:revealed observation) (:rejected observation))
    (policy/candidate-actions state)))

(defn- select-action [node state ai-color params root? candidates]
  (let [player (get-in state [:turn :player])
        perspective (if (= player ai-color) 1 -1)
        children (:children @node)
        total-child-weight (reduce + 0.0 (map visits (vals children)))
        scaling (explore-scaling params total-child-weight)
        policy-mass-visited (reduce + 0.0
                                    (map :prior
                                         (filter #(pos? (visits (get children (:action %))))
                                                 candidates)))
        parent-utility (if (pos? (:visits @node))
                         (node-value node)
                         (get-in @node [:evaluation :utility]))
        reduction (if root? (:root-fpu-reduction params) (:fpu-reduction params))]
    (first
      (sort-by
        (fn [candidate]
          (let [action (:action candidate)
                child (get children action)
                visited? (pos? (visits child))
                weight (visits child)
                utility (if visited?
                          (node-value child)
                          (fpu-value parent-utility reduction policy-mass-visited perspective))]
            [(- (explore-selection-value scaling (:prior candidate) weight utility perspective))
             action]))
        candidates))))

(defn- playout [root sampled-state root-candidates ai-color params rng-state]
  (loop [node root
         state sampled-state
         path [root]
         depth 0]
    (if (:winner state)
      [path (policy/evaluate state ai-color) rng-state]
      (let [root? (identical? node root)
            ;; a node keeps the candidates of the first world that reached
            ;; it; actions illegal in another sampled world end that playout
            candidates (cond
                         root? root-candidates
                         (:candidates @node) (:candidates @node)
                         :else (let [cs (candidates-at state false nil)]
                                 (swap! node assoc :candidates cs)
                                 cs))]
        (if (or (empty? candidates) (>= depth (:tree-depth params)))
          [path (policy/evaluate state ai-color) rng-state]
          (let [candidate (select-action node state ai-color params root? candidates)
                action (:action candidate)
                child (get-in @node [:children action])
                next-state (apply-action state action)]
            (if (= next-state state)
              [path (policy/evaluate state ai-color) rng-state]
              (if child
                (recur child next-state (conj path child) (inc depth))
                (let [child (new-node action (policy/evaluate next-state ai-color))
                      path' (conj path child)]
                  (swap! node assoc-in [:children action] child)
                  (let [rollout (policy/rollout next-state ai-color params rng-state)]
                    [path' (:evaluation rollout) (:rng-state rollout)]))))))))))

(defn choose-root-action [root candidates]
  (let [
        legal-actions (set (map :action candidates))
        children (vals (:children @root))
        eligible (filter #(and (contains? legal-actions (:action @%))
                               (pos? (visits %)))
                         children)]
    (if (seq eligible)
      (let [child (first (sort-by (fn [child]
                                    [(- (visits child)) (- (node-value child)) (:action @child)])
                                  eligible))]
        {:action (:action @child) :node child})
      (first (sort-by :prior > candidates)))))

(defn- child-statistics [root]
  (mapv (fn [child]
          {:action (:action @child)
           :visits (visits child)
           :value (node-value child)
           :prior (get-in @child [:evaluation :utility])})
        (sort-by visits > (vals (:children @root)))))

(defn- stopped? [stop?]
  (cond
    (nil? stop?) false
    (fn? stop?) (boolean (stop?))
    :else (boolean @stop?)))

(defn run [observation options]
  (let [params (merge default-params options)
        ai-color (:ai-color observation)
        started (System/nanoTime)]
    (let [seed (if (or (nil? (:seed options)) (zero? (:seed options))) 1 (:seed options))
          ;; a fixed pool of determinizations, reused round-robin
          samples (vec (for [i (range (:belief-samples params))]
                         (belief/sample-state observation (+ seed (* 7919 i)))))
          initial-state (first samples)
          ;; root candidates come from the first sampled world (the deep
          ;; ranking is too costly to repeat for every sample); an action
          ;; illegal in another world just ends that playout
          root-candidates (candidates-at initial-state true observation)
          sample-candidates (vec (repeat (count samples) (delay root-candidates)))]
    (if (empty? root-candidates)
      {:action [:end-turn]
       :visits 0
       :value 0.0
       :elapsed-ms 0.0
       :children []}
      (let [root (new-node nil (policy/evaluate initial-state ai-color))
            stop? (:stop? options)
            max-iterations (:max-iterations options)
            max-time-ms (:max-time-ms params)]
        (loop [iteration 0
               rng-state seed]
          (let [elapsed-ms (/ (- (System/nanoTime) started) 1000000.0)
                time-stop? (and (>= iteration 2) (>= elapsed-ms max-time-ms))
                iteration-stop? (and max-iterations (>= iteration max-iterations))]
            (if (or time-stop? iteration-stop? (stopped? stop?))
              (let [chosen (choose-root-action root root-candidates)]
                {:action (:action chosen)
                 :visits (:visits @root)
                 :value (if-let [node (:node chosen)] (node-value node) 0.0)
                 :elapsed-ms elapsed-ms
                 :children (child-statistics root)})
              (let [sample-seed (random/next-random rng-state)
                    i (mod iteration (count samples))
                    [path evaluation next-rng] (playout root (nth samples i) @(nth sample-candidates i)
                                                        ai-color params sample-seed)]
                (doseq [node path]
                  (add-leaf-value! node evaluation))
                (recur (inc iteration) next-rng))))))))))
