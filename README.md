# Hegemony

Hegemony is a territory-control tactics game for two to four players, written in Jolt/Clojure and rendered with UPBGE in a bright, low-poly miniature style. Players place units, surround enemy groups like in Go, and wall off domains around castles, farms, mines and lumber mills, after Klaus Teuber's *Domaine*.

## Rules

- **Seats.** Red, green, blue and yellow each start on one side of the board, with a castle and one unit beside it. Two players use red and blue (opposite sides); three add green. Turns go round in that order from a first player picked by the seed.
- **Map.** 20×20 tiles of fields, forests and mountains, generated from the seed. Terrain repeats every quarter turn, so every seat looks out on the same land, and every castle has at least four of each terrain within five steps. The whole board is visible; `:fog? true` in the config brings back fog of war, where units reveal the 3×3 area around them.
- **Turns.** Each turn you place one unit (two while a farm works for you) and take one structure action: a building, a wall or an expansion, in either order. The turn ends once both are used, or after your units when you have no buildings or walls left (expand before your last unit then); you can also end it early. Every seat after the first gets one extra unit on its first turn, like komi in Go.
- **Units.** Place a unit on any empty tile. A group with no free neighbouring tiles (liberties) is captured, as in Go. A placement that leaves your own group with no liberties is refused, unless it captures first.
- **Enclosure.** A group also dies when everything it can reach without crossing enemy units fits within 30 tiles, even if it still has empty tiles inside. The board edge and walls count as walls. Captures are checked across the whole board after every action.
- **Buildings.** Each player has 6 building tokens. The terrain sets the type: field → farm, forest → lumber mill, mountain → mine. Outside a domain, a building belongs to the player with the most unit strength on the four tiles next to it (a tie means nobody); inside a domain it belongs to the domain's owner. A building you control is a liberty for your units; your castle always is.
- **Bonuses.** Buildings work only inside one of your domains; one held by force outside a domain scores its tile but gives no bonus. A working farm gives +1 unit per turn (farms do not stack). A working mine *and* lumber mill arm your units, so each counts as 2 strength.
- **Domains.** Land is scored only through domains. Take the areas cut off by one player's units, walls and the board edge. Such an area is that player's domain when it holds a structure (a building or their own castle), no other player's units and no other active player's castle. A domain belongs to its owner whole, at any size, together with the units bordering it. Open land, areas shared between colours, and enclosures without a structure score nothing.
- **Scoring.** Every tile you score is 1 point, a forest 2. Each building inside your domains adds 3, your castle inside one adds 5, and holding two or more buildings of the same kind inside your domains is a monopoly worth 5 per kind. A building outside any domain scores only its own tile for whoever holds it.
- **Walls.** Each player has 6 neutral walls. A wall goes on an empty tile outside every domain. It blocks like a unit but belongs to nobody, so it can complete anyone's domain, including a rival's; plan where it helps you more than them. Walls give no liberties.
- **Garrison.** Your units inside a domain that touch only the domain, your own units or walls are its garrison. Another player may place, build or expand into your domain only when the strength of their units pressing on its walls exceeds the garrison's. An invader that survives spoils the domain until it is captured.
- **Expand.** Click a tile just outside one of your domain's walls: the wall unit next to it steps out onto it, and the tile it leaves joins the domain. The move is refused if it would open the domain or not gain you points.
- **Victory.** Checked after every full round: 120 points with two players, 96 with three, 72 with four (domination); or be the last seat with units. A seat with no units at the end of a round is out, and its castle becomes a ruin anyone may enclose. At round 100 the most points wins.

The default mode is you as red against AI seats; hot-seat is available. The AI uses information-set MCTS based on KataGo's search. It runs PUCT with first-play urgency and picks its move by visit count. With fog of war on, each playout samples hidden terrain, units and buildings that fit what the AI has seen, and the AI never reads hidden state. A hand-written policy stands in for KataGo's policy network. It looks for captures, saving groups in atari, tiles that seal a domain (articulation points of the open area), gaps in wall lines, garrisons for domains under siege, invasions of weak domains, buildings for empty pockets, walls and expansions. At the root it re-ranks placements by how much land they nearly enclose. The value function scores points and nearly enclosed land against the strongest rival, plus income, armament, units and liberties.

## Setup

Needs macOS, [Jolt](https://github.com/jolt-lang/jolt) 0.8.31 or newer on `PATH`, Xcode command line tools, CMake, git-lfs and Python 3. Dependencies (upbge-jolt, Glimmer, Domino) are git deps in `deps.edn` and resolve on first use.

```sh
jolt upbge    # clone UPBGE at the pinned commit into native/upbge, fetch its libraries, build it (about an hour, ~10 GB)
jolt lib      # build native/libhegemony.dylib, the runtime the game loads
jolt editor   # open hegemony.blend in the editor with the nREPL
```

`jolt upbge` is skipped once Blender is built; `jolt upbge --force` reruns the build (needed after changing the upbge-jolt version). To reuse an UPBGE tree built elsewhere, set `UPBGE_JOLT_UPBGE` to its path for every task.

Other tasks:

- `jolt test` runs the tests.
- `jolt play` starts the saved game in the player.
- `jolt lib` again after changing source code that the saved game must pick up; in the editor, reload namespaces over the nREPL instead.
- `jolt dist` packages `release/Hegemony.app` and `release/Hegemony.zip`.

## Run for development

`jolt editor` opens the scene. Press **P** in the 3D viewport or evaluate `(upbge-jolt.game/start!)` to start the game from the editor.

The embedded nREPL port is written to `.nrepl-port`. Connect any nREPL client to that port. Game state and scene operations remain available while the game runs; do not restart UPBGE for ordinary changes.

Useful REPL commands:

```clojure
(hegemony.state/current)                         ; complete authoritative state
(hegemony.state/view)                            ; active player's filtered view
(hegemony.state/dispatch! [:place [0 0]])
(hegemony.state/dispatch! [:build [3 4]])            ; terrain decides the building
(hegemony.state/dispatch! [:end-turn])
(hegemony.state/dispatch! [:confirm-handoff])
(hegemony.state/start! hegemony.rules.board/default-config 43)
(hegemony.state/load-scenario! scenario)         ; validated scenario data
(hegemony.state/set-reveal-all! true)            ; development-only visibility
(hegemony.state/set-reveal-all! false)
(hegemony.state/explain-region [1 0])
(hegemony.state/reset-camera!)
(hegemony.state/refresh-view!)
(hegemony.state/remount-ui!)
(upbge-jolt.game/errors)
```

Reload a changed namespace from disk (paths are relative to the project directory `jolt editor` started in), then refresh or remount as needed:

```clojure
(load-file "src/hegemony/rules/game.clj")
(hegemony.state/refresh-view!)
```

UPBGE scene calls must execute on the host thread. The public camera, build, backend, and input entry points already marshal correctly. If adding a new scene entry point, wrap it with `upbge-jolt.core/marshal`.

## HUD

The HUD is a fixed overlay on a camera-parented root, so the map scrolls and zooms underneath it. The banner at the top shows whose turn it is in that player's colour, with the round and what is left of the turn (units, and the build or wall). Each player has a panel listing their buffs (armament, farm income) and building tokens; the active player's panel has a coloured bar. The cursor takes the colour of the player to move, and turns green in build mode. Zoom switches between rig cameras (UPBGE ignores `ortho_scale` changes at runtime) and rescales the HUD root to match.

## Controls

- **Left click:** place a unit on any empty tile.
- **B** or **Build:** toggle build mode; then click a tile to build the matching building.
- **V** or **Wall:** toggle wall mode; then click an empty tile outside every domain.
- **X** or **Expand:** toggle expand mode; then click a tile just outside your domain's wall.
- **Esc** returns clicks to placing units.
- **E** or **End Turn:** end the turn early; it ends by itself once the unit and the structure action are used.
- **WASD**, arrow keys, screen edges, **right-drag** or a **two-finger touchpad swipe:** scroll the map. **Mouse wheel** or **pinch:** zoom. **C:** recentre on your start.
- **Pointer:** shows a translucent copy of what you would place there: your unit, the building the terrain allows, a wall, or the unit an expansion moves. A plain frame means nothing can be placed. Hovering a domain tile shows its owner, size and garrison.
- **Space** or click during handoff: reveal the next player's view.
- **N:** start a new game with the next seed.
- **2**, **3**, **4:** start a new game with that many seats; you play red and the AI plays the rest.
- **H:** start a new hot-seat game with the next seed.
- **R:** force-refresh the scene.

## AI opponent

New games default to you as red and the AI on every other seat, including when the AI moves first. The HUD shows the current mode and whether the AI is thinking. The AI spends at most about 1.2 seconds per action by default. With fog of war on, it samples hidden boards from its own observations and never uses the public game seed to reconstruct hidden resources.

Start or inspect AI games through the REPL:

```clojure
; Default: you as red, the AI as blue:
(hegemony.state/start! hegemony.rules.board/default-config 42)

; Four seats, the AI playing green, blue and yellow:
(hegemony.state/start! (assoc hegemony.rules.board/default-config :players 4) 42)

; Fixed seed/iteration budget for reproducible AI development:
(hegemony.state/start!
  hegemony.rules.board/default-config
  42
  {:search {:seed 17 :max-iterations 100}})

; Reverse the colors:
(hegemony.state/start!
  hegemony.rules.board/default-config
  42
  {:human-color :blue :ai-color :red})

; Hot-seat:
(hegemony.state/start-hotseat! hegemony.rules.board/default-config 42)

; Drive the scheduler manually and inspect it:
(hegemony.state/ai-move!)
(hegemony.state/ai-tick!)
(hegemony.state/ai-stats)
@hegemony.ai.runtime/runtime

; Stop the current worker and invalidate its result:
(hegemony.ai.runtime/stop!)

; After an AI error, inspect it and explicitly retry:
(:last-error (hegemony.state/ai-stats))
(hegemony.state/ai-retry!)
```

`state/ai-tick!` performs one nonblocking scheduler step. Repeated calls or the normal frame handler apply AI actions and end-turn. Results from obsolete generations are discarded after a new game, scenario load, or stop.

## Save the scene

Stop the game and wait for UPBGE to restore the editor before saving, because game-time Blender edits are rolled back:

```clojure
(upbge-jolt.game/stop!)
(upbge-jolt.game/running?) ; wait until this returns false
(load-file "build.clj")      ; paths are relative to the directory jolt editor ran in
(hegemony.build/save!)
```

This saves `hegemony.blend` and embeds the root `main.clj` bootstrap. Rebuild `native/libhegemony.dylib` as well when source has changed.

## Package a standalone macOS app

Save the scene first, then run:

```sh
jolt dist
```

It builds UPBGE and the runtime if needed and creates:

- `release/Hegemony.app`
- `release/Hegemony.zip`

Open the app with:

```sh
open release/Hegemony.app
```

Or run it directly with fullscreen enabled:

```sh
release/Hegemony.app/Contents/MacOS/game -f
```

The app is ad-hoc signed for local use. For distribution, sign it with a Developer ID and notarize it with Apple's `notarytool`. Packaging currently targets macOS only.

### Debug the packaged app

Releases do not expose nREPL by default. Enable it explicitly:

```sh
UPBGE_JOLT_REPL=1 \
UPBGE_JOLT_PORT_FILE=/tmp/hegemony-release.port \
release/Hegemony.app/Contents/MacOS/game
```

Connect to the port written in `/tmp/hegemony-release.port`, then inspect `(upbge-jolt.game/errors)` and the usual Hegemony state functions.
