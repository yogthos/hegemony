(ns hegemony.main
  (:require [hegemony.ai.runtime :as ai.runtime]
            [hegemony.input :as input]
            [hegemony.rules.board :as board]
            [hegemony.state :as state]
            [hegemony.ui :as ui]
            [hegemony.upbge.audio :as audio]
            [hegemony.upbge.backend :as backend]
            [hegemony.upbge.scene :as scene]
            [hegemony.upbge.tooltip :as tooltip]
            [upbge-jolt.bge :as bge]
            [upbge-jolt.game :as game]))

(def tilt-shift
  "Tunic-style miniature look: blur toward the top and bottom of the frame,
  a touch of warmth and a soft vignette."
  "uniform float strength;
   uniform float tipX0;
   uniform float tipY0;
   uniform float tipX1;
   uniform float tipY1;
   void main() {
     vec2 uv = bgl_TexCoord.xy;
     float depth = texture(bgl_DepthTexture, uv).r;
     // HUD text writes no depth, so keep the top and bottom HUD strips sharp
     float hud = step(0.83, uv.y) + step(uv.y, 0.1);
     // the hover tooltip is blended (no depth): keep its rectangle sharp too
     hud += step(tipX0, uv.x) * step(uv.x, tipX1) * step(tipY0, uv.y) * step(uv.y, tipY1);
     float band = smoothstep(0.2, 0.5, abs(uv.y - 0.45)) * strength
                  * step(0.09, depth) * (1.0 - min(hud, 1.0));
     vec2 px = vec2(1.0 / bgl_RenderedTextureWidth, 1.0 / bgl_RenderedTextureHeight) * band * 5.0;
     vec4 c = texture(bgl_RenderedTexture, uv) * 0.2;
     c += texture(bgl_RenderedTexture, uv + vec2(px.x, 0.0)) * 0.1;
     c += texture(bgl_RenderedTexture, uv - vec2(px.x, 0.0)) * 0.1;
     c += texture(bgl_RenderedTexture, uv + vec2(0.0, px.y)) * 0.1;
     c += texture(bgl_RenderedTexture, uv - vec2(0.0, px.y)) * 0.1;
     c += texture(bgl_RenderedTexture, uv + px) * 0.1;
     c += texture(bgl_RenderedTexture, uv - px) * 0.1;
     c += texture(bgl_RenderedTexture, uv + vec2(px.x, -px.y)) * 0.1;
     c += texture(bgl_RenderedTexture, uv + vec2(-px.x, px.y)) * 0.1;
     float v = smoothstep(1.05, 0.35, length((uv - 0.5) * vec2(1.2, 1.0)));
     vec3 warm = c.rgb * vec3(1.03, 1.0, 0.96);
     fragColor = vec4(warm * mix(0.8, 1.0, v), c.a);
   }")

(defn- add-filters! []
  (bge/add-filter! 0 :custom tilt-shift)
  (bge/filter-uniform! 0 "strength" 0.7)
  (doseq [u ["tipX0" "tipY0" "tipX1" "tipY1"]] (bge/filter-uniform! 0 u -1.0)))

(defn start!
  "Editor: build the scene. Game: mount the board and HUD, start input."
  []
  (when (nil? @state/app)
    (state/start! board/default-config 42))
  (if-not (game/running?)
    (scene/bootstrap!)
    (do
      (input/reset-view!)
      (add-filters!)
      (backend/abandon!)
      (backend/mount! ui/root)
      (input/start!)
      (audio/start!)
      (tooltip/start!)))
  true)

(defn stop! []
  (backend/abandon!)
  (ai.runtime/stop!)
  (input/stop!)
  (audio/stop!)
  (tooltip/stop!)
  (game/stop!))

(game/on-stop! :hegemony-lifecycle
  (fn []
    (backend/abandon!)
    (scene/reset-pool!)
    (ai.runtime/stop!)
    (input/stop!)
    (audio/stop!)
    (tooltip/stop!)))
