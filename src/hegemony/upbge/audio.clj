(ns hegemony.upbge.audio
  "Plays hegemony.sound cues from the sounds/ folder beside the .blend."
  (:require [hegemony.sound :as sound]
            [upbge-jolt.audio :as audio]
            [upbge-jolt.bridge :as b]))

;; path -> loaded sound, kept across game runs
(defonce ^:private loaded (atom {}))
;; cue -> its playing handle: one voice per cue, so a repeat cuts the last
;; one short and handles never pile up
(defonce ^:private voices (atom {}))
(defonce muted? (atom false))
(defonce ^:private failed (atom #{}))

(defn- dir? [path] (and path (.isDirectory (java.io.File. ^String path))))

(defn sound-dir
  "sounds/ next to the open .blend (the project, or the app's Resources),
  else under the working directory."
  []
  (let [blend (try (b/get (b/data) "filepath") (catch Exception _ nil))]
    (first (filter dir? [(when (seq blend)
                           (str (.getParent (java.io.File. ^String blend)) "/sounds"))
                         (str (System/getProperty "user.dir") "/sounds")]))))

(defn- sound-at [path]
  (or (get @loaded path)
      (let [s (audio/file path)]
        (swap! loaded assoc path s)
        s)))

(defn play!
  "Play `cue` from hegemony.sound/library. Problems are reported once per
  cue and otherwise ignored: a missing sound must not stop the game."
  [cue]
  (when-not @muted?
    (when-let [{:keys [files volume]} (get sound/library cue)]
      (try
        (when-let [dir (sound-dir)]
          (let [s (sound-at (str dir "/" (rand-nth files)))]
            (when-let [old (get @voices cue)] (audio/stop! old))
            (swap! voices assoc cue (audio/play s {:volume volume}))))
        (catch Exception e
          (when-not (contains? @failed cue)
            (swap! failed conj cue)
            (println "hegemony: sound" cue "failed:" (ex-message e))))))))

(defn silence!
  "Stop everything playing."
  []
  (doseq [[_ h] @voices] (try (audio/stop! h) (catch Exception _ nil)))
  (reset! voices {}))

(defn toggle-mute! []
  (when (swap! muted? not) (silence!))
  @muted?)

(defn start! []
  (reset! failed #{})
  (sound/set-player! play!))

(defn stop! []
  (sound/set-player! nil)
  (silence!))
