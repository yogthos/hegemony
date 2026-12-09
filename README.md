# Hegemony

Hegemony is a territory-control tactics game for two to four players, written in Jolt/Clojure and rendered with UPBGE in a bright, low-poly miniature style. Players place units, surround enemy groups like in Go, and close off domains around castles, farms, mines and lumber mills, after Klaus Teuber's *Domaine*.

![Hegemony screenshot](img/hegemony.png)

## Rules

- **Seats.** Red, green, blue and yellow each start on one side of the board, with a castle and one unit beside it. Two players use red and blue (opposite sides); three add green. Turns go round in that order from a first player picked by the seed.
- **Map.** 20×20 tiles of plain land with a few resource sites, generated from the seed: fields with a farm, forests with a lumber mill, mountains with a mine. The buildings are there from the start and belong to nobody. Every lumber mill stands in a grove of woods, and more clumps of woods lie about the map; woods give shelter in winter (see Seasons), and the varied grass is scenery only. Sites and woods repeat every quarter turn, so every seat looks out on the same land. Each castle has one site of each kind within five steps; the other sites lie at least five steps from every castle, for the seats to fight over. No two sites touch. The whole board is always visible.
- **Turns.** Each turn you place one unit, plus any seasonal bonus (see Seasons). The turn ends after your last unit; you can also end it early. Moving first gives no measurable edge (in 32 self-play games the first player won 12), so there is no komi; `:second-player-bonus` in the config adds extra units to later seats' first turn if ever needed.
- **Units.** Place a unit on any empty tile. Units of one colour that touch, side or corner, form a group, so a diagonal line is one group and one wall. A group's liberties are the empty tiles beside its units' four sides; a group with none left is captured, as in Go. A placement that leaves your own group with no liberties is refused, unless it captures first.
- **Cut off.** A group also dies, even with empty tiles around it, when one rival's units and the board edge wall it away from its own castle. The size of the area doesn't matter: the rival who closed the wall holds that land. A wall of two colours cuts nothing off. You can't place a unit in an area cut off from your castle. Captures are checked across the whole board after every action.
- **Castles.** A castle counts as one of its owner's units: it joins the units beside it and shares their liberties. A castle whose group has no liberties left falls, and its seat is out at once, with all its units. Don't let it be surrounded. You can't take your own castle's last liberty.
- **Buildings.** A building belongs to the player with the most unit strength touching it. A unit on one of the eight tiles around it, corners included, brings its whole group: every unit connected to it counts, each once, so three linked units touching a farm beat two separate ones. A tie means nobody holds it. Holding a building gives its seasonal buff (see Seasons) but no points; a building you control is also a liberty for your units.
- **Seasons.** The year turns every 3 rounds: spring, summer, autumn, winter. Each building's buff works in its own season. A mine arms its holder's units (2 strength each) in spring and summer. Farms bring in the harvest in autumn: +1 unit per turn for each farm held, up to 2. A lumber mill gives +1 unit per turn in winter. When winter ends, any group of units that neither touches its castle nor has a unit standing in woods freezes and is removed, so outlying buildings are free again each spring; during winter, units at risk wear a blue frost ring and ice crystal, and the HUD counts yours. Woods were tested three ways in 48 self-play games each: no shelter, shelter for the unit in them only, and shelter for its whole group. All three stayed balanced (first player 24, 23, 21 wins); only the group form changed play, with twice as many units in woods and a fifth fewer frozen. The player behind on points then opens the new year. The board changes with the seasons: blossom in spring, gold and rust in autumn, snow in winter.
- **Bonuses.** A building works for whoever holds it, inside a domain or not; one with no group touching it works for nobody.
- **Domains.** Land is scored only through domains. Take the areas cut off by one player's units and the board edge; groups that join close off one bigger area. Such an area is that player's domain when it holds a structure (a building or their own castle), no other player's units and no other active player's castle. A domain belongs to its owner whole, at any size, together with the units bordering it. Open land, areas shared between colours, and enclosures without a structure score nothing.
- **Scoring.** Points come from three places, shown on each player's panel as Land · Buildings · Kills. Land: a domain is worth what it holds. With a farm in it, every grass tile is farmland, 1 point; with a lumber mill, every woods tile is lumber, 2 points; your castle inside one adds 5. A domain around only a mine, or around nothing, gives no land points. Buildings: each building inside your domains is worth 3; holding one from outside scores nothing. Kills: each enemy unit you eliminate, by capture, cut-off or a fallen castle, is worth 1.
- **Garrison.** Your units inside a domain that touch only the domain or your own units are its garrison. Another player may place units in your domain only when the strength of their units pressing on its border exceeds the garrison's. An invader that survives spoils the domain until it is captured.
- **Victory.** Checked after every full round: 100 points with two players, 80 with three, 60 with four (domination); or be the last seat standing. A fallen castle becomes a ruin anyone may enclose. At round 100 the most points wins.

The default mode is you as red against AI seats; hot-seat is available. Placements, captures, buildings changing hands, the turn coming back to you, each new season, the winter freeze and the end of the game have sound cues; **M** mutes them. The sounds are CC0 files from OpenGameArt, listed with their sources in `sounds/SOUNDS.md`. The AI uses MCTS based on KataGo's search. It runs PUCT with first-play urgency and picks its move by visit count. A hand-written policy stands in for KataGo's policy network. It looks for captures, saving groups in atari, tiles that seal a domain (articulation points of the open area), gaps in unit lines, garrisons for domains under siege, invasions of weak domains, units that win or shore up control of buildings, tiles that cut a rival group off from its castle (or stop a rival doing that to its own), and a castle down to its last liberty, its own or a rival's. It finds the cuts with one articulation-point pass per rival, rooted at each castle; the same pass says how much land each cut would wall off, so it also plays for tiles that take land from a rival and blocks rivals doing that to it. Before trying its best placements it checks whether the new group could then be cut off. Moves the rules refuse are dropped from the search. It values a building by what it will pay over the next six rounds, so it moves on farms before the harvest, and it counts tying a rival's building as a gain because the rival loses it. In winter it links cut-off groups to its castle or woods and counts units that would freeze as a loss (in self-play it won 19 of 20 games against the same AI without this). It also races to wall the board: for itself and each rival it finds the cheapest wall across the land between the castles (0-1 breadth-first search, diagonal steps allowed), builds along its own and gets in the way of the rival's, more urgently the fewer units either wall still needs; against a bot that does nothing but build such a wall it went from 0 wins in 8 to 7. For every building not yet walled in it runs a small vertex max-flow from each side's units to the building: the flow is the number of units a player still needs to wall it in, the saturated tiles are where they go, and the tiles past them the pocket it would score. It blocks a rival's pocket with the tile that raises that count most (under corner walls, sitting in a one-tile gap does nothing: the wall closes one tile further in), as soon as the rival has started its wall and could close it within a couple of turns, and builds its own pockets the same way. On top of that it plans whole domains (`hegemony.ai.plan`): a minimum cut over the board, each tile split into an in and an out node joined by the cost of a unit there, the source feeding rival pieces and land a rival reaches first (only pieces linked back to their castle count), the sink paid what each tile would score inside a domain. Cuts along the frontier of that trade-off, plus corners walled off by a diagonal (n units wall about n²/2 tiles), are weighed by the points they win, up to what is still needed to win, over the turns the wall takes at the player's income. It builds its plan, sticks with it unless another is clearly better, stays out of land a rival is about to close (a unit there dies), and blocks a rival's plan where a unit cuts its worth most, three times as hard when that plan would win the game first. Against the wall bot it wins 7 of 8, against the small-domain bot 8 of 8, and against a bot that walls the corner beside its castle with a diagonal 2 of 8, scoring 70 to 95 points in most games it loses (it scored none before the planner). In self-play the first player now wins 13 of 16: both sides race for corners and the first to move closes first. At the root it re-ranks placements by how much land they nearly enclose. The value function scores points and nearly enclosed land against the strongest rival, plus income, armament, units, liberties, how many of each side's units one rival move could cut off, each side's living space (land its castle reaches past rival walls) and the empty land nearer its units than anyone else's. Red and blue facing the same position turned half round make the same choices; in 32 self-play games under the current scoring red won 20 and the first player 18, with about 36 units captured a game.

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
- `jolt -M:waller SEED SEAT` plays the AI against a scripted bot that only walls the board in half, as a benchmark for AI changes (`SEAT` is the bot's colour). `jolt -M:encloser SEED SEAT` does the same with a bot that walls small domains around buildings, and `jolt -M:cornerer SEED SEAT` with one that walls off the corner beside its castle with diagonal lines.

## Run for development

`jolt editor` opens the scene. Press **P** in the 3D viewport or evaluate `(upbge-jolt.game/start!)` to start the game from the editor.

The embedded nREPL port is written to `.nrepl-port`. Connect any nREPL client to that port. Game state and scene operations remain available while the game runs; do not restart UPBGE for ordinary changes.

Useful REPL commands:

```clojure
(hegemony.state/current)                         ; complete authoritative state
(hegemony.state/view)                            ; what the active player sees
(hegemony.state/dispatch! [:place [0 0]])
(hegemony.state/dispatch! [:end-turn])
(hegemony.state/start! hegemony.rules.board/default-config 43)
(hegemony.state/load-scenario! scenario)         ; validated scenario data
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

The HUD is a fixed overlay on a camera-parented root, so the map scrolls and zooms underneath it. Three framed blocks sit on a common margin: at the top left, whose turn it is, the round, season and units left, what the season pays, and the End turn button; at the top right, one row per seat with points towards the target, where they come from and any buffs; along the bottom left, the AI status and controls. A stripe in the player's colour marks the turn block and the active seat's row. The cursor takes the colour of the player to move. Zoom sets the running camera's orthographic scale (`bge/ortho!`), so wheel and pinch zoom smoothly, and rescales the HUD root to match.

## Controls

- **Left click:** place a unit on any empty tile.
- **E** or **End Turn:** end the turn early; it ends by itself after your last unit.
- **WASD**, arrow keys, screen edges, **right-drag** or a **two-finger touchpad swipe:** scroll the map. **Mouse wheel** or **pinch:** zoom. **C:** recentre on your start.
- **Pointer:** shows a translucent unit where you can place one; a plain frame means you can't. Hovering a tile fades in a tooltip beside it: who holds a building, each side's force on it (e.g. "red 3 · blue 2"), its points and what it gives in each season, a unit and whether winter will take it, a castle, or a domain's owner, size and garrison. It fades out over bare land, draws over the HUD and moves clear of its panels.
- **N:** start a new game with the next seed.
- **2**, **3**, **4:** start a new game with that many seats; you play red and the AI plays the rest.
- **H:** start a new hot-seat game with the next seed.
- **R:** force-refresh the scene.

## AI opponent

New games default to you as red and the AI on every other seat, including when the AI moves first. The HUD shows the current mode and whether the AI is thinking. The AI spends at most about 2 seconds per action by default.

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
