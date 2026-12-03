(ns hegemony.ai.search
  (:require [hegemony.ai.policy :as policy]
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

(defn- candidates-at [state root?]
  (policy/candidate-actions state root?))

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
          ;; a stable sort keeps the policy's order between equals, which is
          ;; the same for every seat (unlike ordering by tile)
          (- (explore-selection-value scaling (:prior candidate) weight utility perspective))))
      candidates))))

(defn- playout [root root-state ai-color params rng-state]
  (loop [node root
         state root-state
         path [root]
         depth 0]
    (if (:winner state)
      [path (policy/evaluate state ai-color) rng-state]
      (let [root? (identical? node root)
            candidates (or (:candidates @node)
                           (let [cs (candidates-at state false)]
                             (swap! node assoc :candidates cs)
                             cs))]
        (if (or (empty? candidates) (>= depth (:tree-depth params)))
          [path (policy/evaluate state ai-color) rng-state]
          (let [candidate (select-action node state ai-color params root? candidates)
                action (:action candidate)
                child (get-in @node [:children action])
                next-state (apply-action state action)]
            (if (= next-state state)
              ;; the rules refused it (suicide, a held domain): never try it again
              (do (swap! node update :candidates
                         (fn [cs] (vec (remove #(= action (:action %)) cs))))
                  (recur node state path depth))
              (if child
                (recur child next-state (conj path child) (inc depth))
                (let [child (new-node action (policy/evaluate next-state ai-color))
                      path' (conj path child)]
                  (swap! node assoc-in [:children action] child)
                  (let [rollout (policy/rollout next-state ai-color params rng-state)]
                    [path' (:evaluation rollout) (:rng-state rollout)]))))))))))

(defn choose-root-action [root candidates]
  (let [legal-actions (set (map :action candidates))
        order (zipmap (map :action candidates) (range))
        children (vals (:children @root))
        eligible (filter #(and (contains? legal-actions (:action @%))
                               (pos? (visits %)))
                         children)]
    (if (seq eligible)
      (let [child (first (sort-by (fn [child]
                                    [(- (visits child)) (- (node-value child)) (order (:action @child))])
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

(defn run
  "Search from `state` for the player to move."
  [state options]
  (let [params (merge default-params options)
        ai-color (get-in state [:turn :player])
        started (System/nanoTime)
        seed (if (or (nil? (:seed options)) (zero? (:seed options))) 1 (:seed options))
        root-candidates (candidates-at state true)]
    (if (empty? root-candidates)
      {:action [:end-turn]
       :visits 0
       :value 0.0
       :elapsed-ms 0.0
       :children []}
      (let [root (doto (new-node nil (policy/evaluate state ai-color))
                   (swap! assoc :candidates (vec root-candidates)))
            stop? (:stop? options)
            max-iterations (:max-iterations options)
            max-time-ms (:max-time-ms params)]
        (loop [iteration 0
               rng-state seed]
          (let [elapsed-ms (/ (- (System/nanoTime) started) 1000000.0)
                time-stop? (and (>= iteration 2) (>= elapsed-ms max-time-ms))
                iteration-stop? (and max-iterations (>= iteration max-iterations))]
            (if (or time-stop? iteration-stop? (stopped? stop?))
              (let [chosen (choose-root-action root (:candidates @root))]
                {:action (:action chosen)
                 :visits (:visits @root)
                 :value (if-let [node (:node chosen)] (node-value node) 0.0)
                 :elapsed-ms elapsed-ms
                 :children (child-statistics root)})
              (let [playout-seed (random/next-random rng-state)
                    [path evaluation next-rng] (playout root state ai-color params playout-seed)]
                (doseq [node path]
                  (add-leaf-value! node evaluation))
                (recur (inc iteration) next-rng)))))))))
