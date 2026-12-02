(ns hegemony.build
  (:require [hegemony.rules.board :as board]
            [hegemony.state :as state]
            [hegemony.upbge.scene :as scene]
            [upbge-jolt.bpy :as bpy]
            [upbge-jolt.core :as core]
            [upbge-jolt.game :as game]))

;; paths next to this file: load it with load-file
(def root (.getParent (java.io.File. ^String *file*)))
(def scene-path (str root "/hegemony.blend"))
(def main-path (str root "/main.clj"))

(defn save! []
  (core/marshal
    (fn []
      (when (nil? @state/app)
        (state/start! board/default-config 42))
      (scene/bootstrap!)
      (game/set-main-file! main-path)
      (bpy/save! scene-path)
      scene-path)))
