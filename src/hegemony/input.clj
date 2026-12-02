(ns hegemony.input
  (:require [hegemony.hud :as hud]
            [hegemony.state :as state]
            [hegemony.upbge.scene :as scene]
            [upbge-jolt.bge :as bge]
            [upbge-jolt.game :as game]))

(defn- transform [matrix [x y z]]
  (let [[a b c d e f g h i] matrix]
    [(+ (* a x) (* b y) (* c z))
     (+ (* d x) (* e y) (* f z))
     (+ (* g x) (* h y) (* i z))]))

(defn pointer-ray [{:keys [position orientation ortho-scale]} [width height] [nx ny]]
  (let [aspect (/ (double width) (double height))
        local [(* (- (double nx) 0.5) ortho-scale)
               (* (- 0.5 (double ny)) (/ ortho-scale aspect))
               0.0]
        offset (transform orientation local)
        direction (transform orientation [0 0 -1])]
    [(mapv + position offset) direction]))

(defn- board-point [[origin direction]]
  (when-not (zero? (nth direction 2))
    (let [distance (/ (- (nth origin 2)) (nth direction 2))]
      (when (pos? distance)
        (mapv + origin (mapv #(* distance %) direction))))))

(defn- coordinate [point]
  (when point
    (let [coord [(int (Math/floor (+ (first point) 0.5)))
                 (int (Math/floor (+ (second point) 0.5)))]
          board (:board (state/current))]
      (when (and (<= 0 (first coord)) (< (first coord) (:width board))
                 (<= 0 (second coord)) (< (second coord) (:height board)))
        coord))))

(defn- button-at
  "Name of the HUD button under normalized screen point `[nx ny]`, using the
  camera-local rectangles in scene/hud-layout (raycasts miss objects
  parented to the camera)."
  [ortho-scale [width height] [nx ny]]
  (let [aspect (/ (double width) (double height))
        x (* (- (double nx) 0.5) ortho-scale)
        y (* (- 0.5 (double ny)) (/ ortho-scale aspect))
        ;; the layout is authored for the default ortho scale
        k (/ ortho-scale scene/camera-ortho)]
    (some (fn [[name [kind [bx by] size]]]
            (when (and (= :panel kind) (re-find #"Button$" name))
              (let [[w h] size]
                (when (and (<= (Math/abs (- x (* k bx))) (* k (/ w 2.0)))
                           (<= (Math/abs (- y (* k by))) (* k (/ h 2.0))))
                  name))))
          scene/hud-layout)))

(defonce ^{:doc "ground target and zoom level of the camera rig"}
  camera (atom {:target scene/board-center :zoom hud/default-zoom}))

(defn- ortho [] (nth hud/zoom-levels (:zoom @camera)))

(defn pick-at [normalized]
  (let [camera (bge/object scene/camera-name)
        ortho (ortho)
        ray (pointer-ray {:position (bge/position camera)
                          :orientation (bge/orientation camera)
                          :ortho-scale ortho}
                         (bge/canvas-size)
                         normalized)
        button (button-at ortho (bge/canvas-size) normalized)]
    {:button button
     :coord (when-not button (coordinate (board-point ray)))}))

(defn pick []
  (pick-at (bge/mouse)))

(defn- hover! [coord]
  (when (not= coord (:hover @state/ui))
    (swap! state/ui assoc :hover coord)))

(defn toggle-mode!
  "Switch clicks to `mode` (:build, :wall or :expand), or back to placing
  units when it is already on."
  [mode]
  (swap! state/ui update :mode #(if (= % mode) nil mode)))

(defn toggle-build! [] (toggle-mode! :build))

(def ^:private button-mode {"BuildButton" :build "WallButton" :wall "ExpandButton" :expand})

(defn activate! [{:keys [button coord]}]
  (let [view (state/view)
        mode (:mode @state/ui)]
    (cond
      (:winner view) nil
      (:handoff? view) (state/dispatch! [:confirm-handoff])
      (= "EndTurnButton" button) (state/dispatch! [:end-turn])
      (button-mode button) (toggle-mode! (button-mode button))
      (and coord mode)
      (let [response (state/dispatch! [mode coord])]
        (when (get-in response [:last-result :ok?])
          (swap! state/ui assoc :mode nil))
        response)
      coord (state/dispatch! [:place coord])
      :else nil)))

(defn click-at! [normalized]
  (activate! (pick-at normalized)))

(defn click! []
  (click-at! (bge/mouse)))

;; --- camera ------------------------------------------------------------------

(defn- sync-camera! []
  (let [{:keys [target zoom]} @camera]
    (scene/apply-camera! target zoom)))

(defn- home-target
  "Halfway between the board centre and the local player's start, so the
  opening view shows your units and the board ahead of them."
  []
  (let [{:keys [mode human-color]} (:options @state/app)
        state (state/current)
        player (if (= :ai mode) human-color (get-in state [:turn :player]))
        [sx sy] (get-in state [:board :starts player])
        [cx cy] scene/board-center]
    [(/ (+ sx cx) 2.0) (/ (+ sy cy) 2.0)]))

(defn reset-view! []
  (reset! camera {:target (home-target) :zoom hud/default-zoom})
  (sync-camera!))

(defn- bounds []
  (select-keys (:board (state/current)) [:width :height]))

(defn pan!
  "Move the camera target by `dx` screen-right and `dy` screen-up, in
  world units, clamped to the board."
  [dx dy]
  (let [[_ _ rz] scene/camera-rotation
        ;; screen-right and screen-up projected onto the ground plane
        right [(Math/cos rz) (Math/sin rz)]
        up [(- (Math/sin rz)) (Math/cos rz)]
        ;; screen-up spans more ground than screen-right on a tilted view
        dy (/ dy (Math/cos (first scene/camera-rotation)))]
    (swap! camera update :target
           (fn [[x y]]
             (hud/clamp-target (bounds)
                               [(+ x (* dx (first right)) (* dy (first up)))
                                (+ y (* dx (second right)) (* dy (second up)))])))
    (sync-camera!)))

(defn zoom! [delta]
  (let [z (hud/step-zoom (:zoom @camera) delta)]
    (when (not= z (:zoom @camera))
      (swap! camera assoc :zoom z)
      (sync-camera!))))

(defonce ^:private drag (atom nil))
(defonce ^:private pinch (atom 0.0))

(def ^:private trackpad-fn
  ;; bge/trackpad needs an engine built with the trackpad hook; older
  ;; engines simply get no touchpad gestures
  (delay (resolve 'upbge-jolt.bge/trackpad)))

(defn- trackpad!
  "Two-finger scroll pans the map the way the fingers move; pinch zooms."
  []
  (when-let [f @trackpad-fn]
    (let [{[dx dy] :pan m :magnify} (try (f) (catch Exception _ nil))
          [w _] (bge/canvas-size)
          k (/ (ortho) (double w))]
      (when (and dx (or (not (zero? dx)) (not (zero? dy))))
        (pan! (- (* k dx)) (* k dy)))
      (when (and m (not (zero? m)))
        (let [[total delta] (hud/pinch-step @pinch m)]
          (reset! pinch total)
          (when-not (zero? delta) (zoom! delta)))))))

(defn- drag! []
  (let [[nx ny :as m] (bge/mouse)
        [w h] (bge/canvas-size)
        o (ortho)]
    (if (bge/key-down? "RIGHTMOUSE")
      (do (when-let [[px py] @drag]
            (let [dx (* (- nx px) o)
                  dy (* (- ny py) (/ o (/ (double w) h)))]
              (when (or (not (zero? dx)) (not (zero? dy)))
                (pan! (- dx) dy))))
          (reset! drag m))
      (reset! drag nil))))

(defn- new-game!
  "Next map; `players` changes the seat count (the human keeps red and the
  AI takes the rest)."
  ([] (new-game! nil))
  ([players]
   (let [{:keys [config seed]} (state/current)
         config (cond-> config players (assoc :players players))]
     (swap! state/ui assoc :mode nil)
     (state/start! config (inc seed) (select-keys (:options @state/app) [:search]))
     (reset-view!)
     (state/refresh-view!))))

(defn- new-hotseat-game! []
  (let [{:keys [config seed]} (state/current)]
    (swap! state/ui assoc :mode nil)
    (state/start-hotseat! config (inc seed))
    (reset-view!)
    (state/refresh-view!)))

(defonce ^:private down-keys (atom #{}))

(defn- edge-pressed? [key]
  (let [down? (bge/key-down? key)
        was-down? (contains? @down-keys key)]
    (swap! down-keys (if down? conj disj) key)
    (and down? (not was-down?))))

(defn poll! []
  (let [{:keys [coord]} (pick)]
    (hover! coord))
  (when (edge-pressed? "LEFTMOUSE")
    (click!))
  (when (edge-pressed? "BKEY") (toggle-mode! :build))
  (when (edge-pressed? "VKEY") (toggle-mode! :wall))
  (when (edge-pressed? "XKEY") (toggle-mode! :expand))
  (when (edge-pressed? "ESCKEY")
    (swap! state/ui assoc :mode nil))
  ;; keys, screen edges and right-drag scroll; the wheel zooms
  (let [speed (* 0.012 (ortho))
        key (fn [& ks] (if (some bge/key-down? ks) 1 0))
        [ex ey] (if @drag [0 0] (hud/edge-direction (bge/mouse)))
        dx (+ ex (- (key "DKEY" "RIGHTARROWKEY") (key "AKEY" "LEFTARROWKEY")))
        dy (+ ey (- (key "WKEY" "UPARROWKEY") (key "SKEY" "DOWNARROWKEY")))]
    (when (or (not (zero? dx)) (not (zero? dy)))
      (pan! (* speed (compare dx 0)) (* speed (compare dy 0)))))
  (drag!)
  (trackpad!)
  (when (bge/key-pressed? "WHEELUPMOUSE") (zoom! -1))
  (when (bge/key-pressed? "WHEELDOWNMOUSE") (zoom! 1))
  (when (edge-pressed? "EKEY")
    (when-not (:handoff? (state/view))
      (state/dispatch! [:end-turn])))
  (when (edge-pressed? "SPACEKEY")
    (when (:handoff? (state/view))
      (state/dispatch! [:confirm-handoff])))
  (when (edge-pressed? "CKEY")
    (reset-view!))
  (when (edge-pressed? "NKEY")
    (new-game!))
  (doseq [[k n] [["TWOKEY" 2] ["THREEKEY" 3] ["FOURKEY" 4]]]
    (when (edge-pressed? k)
      (new-game! n)))
  (when (edge-pressed? "HKEY")
    (new-hotseat-game!))
  (when (edge-pressed? "RKEY")
    (state/refresh-view!))
  (state/ai-tick!)
  nil)

(defn start! []
  (when (game/running?)
    (bge/show-mouse! true))
  (reset! down-keys #{})
  (reset! drag nil)
  (game/on-frame! :hegemony-input
    (fn [_]
      (poll!)))
  true)

(defn stop! []
  (game/off-frame! :hegemony-input)
  (reset! down-keys #{})
  (when (game/running?)
    (bge/show-mouse! true))
  true)
