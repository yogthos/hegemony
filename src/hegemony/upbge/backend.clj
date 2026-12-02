(ns hegemony.upbge.backend
  (:require [glimmer.backend :as glimmer-backend]
            [glimmer.core :as glimmer]
            [hegemony.upbge.scene :as scene]
            [upbge-jolt.core :as upbge-core]
            [upbge-jolt.game :as game]))

(defonce object-registry (atom {}))
(defonce mounted (atom nil))
(defonce next-id (atom 0))

(defn- assert-host-thread []
  (when-not (upbge-core/on-host-thread?)
    (throw (ex-info "UPBGE widget operation must run on the host thread" {}))))

(defn- register! [widget]
  (swap! object-registry assoc (:id @widget) widget)
  widget)

(defn- destroy-widget! [widget]
  (doseq [child (:children @widget)]
    (destroy-widget! child))
  (when (and (= :piece (:tag @widget)) (:object @widget))
    (scene/remove! (:object @widget) (get-in @widget [:props :prefab])))
  (swap! object-registry dissoc (:id @widget))
  nil)

(defn- patch-hud! [props]
  (let [name (:name props)]
    (when (contains? props :text)
      (scene/set-text! name (:text props)))
    (when (contains? props :visible?)
      (scene/set-visible! name (:visible? props)))))

(defn- spawn-piece [props]
  (when (and (:prefab props) (game/running?))
    (scene/place! (scene/spawn! (:prefab props)) props)))

(defn create! [tag props]
  (assert-host-thread)
  (let [id (or (:name props) (str "HegemonyWidget-" (swap! next-id inc)))
        object (case tag
                 :piece (spawn-piece props)
                 :hud (do (patch-hud! props) nil)
                 nil)
        widget (atom {:id id :tag tag :props props :object object :children []})]
    (register! widget)))

(defn apply-props! [tag widget props]
  (assert-host-thread)
  (let [old (:props @widget)]
    (when-not (= old props)
      (case tag
        :piece (if (not= (:prefab old) (:prefab props))
                 (do (scene/remove! (:object @widget) (:prefab old))
                     (swap! widget assoc :object (spawn-piece props)))
                 (when-let [obj (:object @widget)]
                   (scene/place! obj props)))
        :hud (patch-hud! (into {:name (:name props)}
                               (filter (fn [[k v]] (not= v (get old k))))
                               (dissoc props :name)))
        nil)
      (swap! widget assoc :props props)))
  nil)

(defn append-child! [_ parent child]
  (assert-host-thread)
  (swap! parent update :children conj child)
  nil)

(defn remove-child! [_ parent child]
  (assert-host-thread)
  (swap! parent update :children
         (fn [children] (vec (remove #(identical? child %) children))))
  (destroy-widget! child))

(defn replace-child! [_ parent old-child new-child]
  (assert-host-thread)
  (swap! parent update :children
         (fn [children]
           (mapv #(if (identical? old-child %) new-child %) children)))
  (destroy-widget! old-child)
  nil)

(defn reorder-child! [_ parent child sibling]
  (assert-host-thread)
  (let [children (vec (remove #(identical? child %) (:children @parent)))
        index (if sibling
                (inc (first (keep-indexed #(when (identical? sibling %2) %1) children)))
                0)]
    (swap! parent assoc :children
           (vec (concat (subvec children 0 index)
                        [child]
                        (subvec children index)))))
  nil)

(def backend
  {:name :upbge
   :create! create!
   :apply-props! apply-props!
   :append-child! append-child!
   :remove-child! remove-child!
   :replace-child! replace-child!
   :reorder-child! reorder-child!
   :dispose! destroy-widget!
   :schedule (fn [work] (upbge-core/marshal work))
   :text->element (fn [_] [:board {}])})

(defn install! []
  (glimmer-backend/register! backend)
  (reset! glimmer-backend/loop-running? true)
  backend)

(defn unmount! []
  (upbge-core/marshal
    (fn []
      (when-let [{:keys [root container]} @mounted]
        (if (game/running?)
          (glimmer/abandon! root)
          (glimmer/unmount! root container :board))
        (reset! mounted nil)
        (reset! object-registry {}))
      nil)))

(defn mount! [component]
  (upbge-core/marshal
    (fn []
      (install!)
      (when @mounted
        (unmount!))
      (let [container (create! :board {:name "HegemonyRoot"})
            root (glimmer/mount container :board [component])]
        (reset! mounted {:root root :container container :component component})
        root))))

(defn reload!
  ([] (reload! (:component @mounted)))
  ([component]
   (when component
     (unmount!)
     (mount! component))))

(defn widget [name]
  (get @object-registry name))


(defn refresh! []
  (upbge-core/marshal
    (fn []
      (doseq [widget (vals @object-registry)
              :let [{:keys [tag props]} @widget]]
        (case tag
          :piece (if-let [obj (:object @widget)]
                   (scene/place! obj props)
                   (swap! widget assoc :object (spawn-piece props)))
          :hud (patch-hud! props)
          nil))
      true)))

(defn abandon!
  "Forget the mounted tree. While the game runs its pieces are parked for
  reuse first; after a game stop they are already gone, so the pool is
  cleared instead."
  []
  (upbge-core/marshal
    (fn []
      (when-let [{:keys [root]} @mounted]
        (glimmer/abandon! root))
      (if (game/running?)
        (doseq [widget (vals @object-registry)
                :let [{:keys [tag object props]} @widget]
                :when (and (= :piece tag) object)]
          (scene/remove! object (:prefab props)))
        (scene/reset-pool!))
      (reset! mounted nil)
      (reset! object-registry {})
      true)))
