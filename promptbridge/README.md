# PromptBridge

The production edition of [Test Bridge](../README.md): it lets an AI agent work inside a real
Minecraft game, on the client, the server, or both. The goal is to build, stage battles and
cinematic scenes, and assist while playing.

**Status: building, seeing, squads, scenes and commands work.** An agent can read the world, build
and decorate with undo, look at the result from any angle, stage battles, direct cinematic scenes
and record them as video, keep builds and snapshots, and run any command. The [roadmap](../docs/promptbridge-roadmap.md) has the plan.

## Two editions

| | Test Bridge | PromptBridge |
| --- | --- | --- |
| For | Developing mods | Playing and creating |
| Runs in | Development clients only | Real installations, client and dedicated server |
| Has | Everything | What is safe in a real game |
| Turned on by | `testbridge.port` on a run | `enabled=true` in its config file |
| Token | Optional | Mandatory |

Both contain `dev.testbridge.api`, so a mod's hook class works with either. Check for both ids:

```java
if (ModList.get().isLoaded("testbridge") || ModList.get().isLoaded("promptbridge"))
    MyBridgeHooks.register();
```

They share classes, so only one can be installed at a time.

## Using it

1. Put the jar in the `mods` folder and start the game once.
2. In `config/promptbridge.properties`, set `enabled=true` and restart. The `token` in that file was
   generated on the first start.
3. Connect Claude Code while the game runs, with the token from that file:

```powershell
claude mcp add --transport http minecraft http://127.0.0.1:9880/mcp --header "Authorization: Bearer <token>"
```

Then ask Claude about the game. It gets these tools:

| Tool | What it does | Where |
| --- | --- | --- |
| `get_capabilities` | Whether there is a client, and which server | Client, server |
| `get_state` | World, player and server, plus what mods report | Client, server |
| `list_extensions` | The tools, vehicles, state sources and actions mods add | Client |
| `run_action` | Runs an action a mod provides | Client |
| `take_picture` | Shows what the player sees, or the world from any point near them | Client |
| `read_blocks` | The blocks and decorations of a box, or only how many of each | World |
| `read_surface` | Ground height and top block of an area | World |
| `place_blocks` | Patterns drawn block by block, simple shapes, turned or mirrored copies, and entities such as paintings, as one edit | World |
| `get_edits`, `cancel_edit` | Progress of the edits, and stopping one | World |
| `undo_edit` | Takes back the newest edit; again for the one before | World |
| `save_build` | Keeps a building as a file, to be placed in any world with `place_blocks` | World |
| `get_builds`, `delete_build` | The saved builds, and deleting one | World |
| `save_snapshot`, `restore_snapshot` | Remembers a place as it is, and puts it back | World |
| `get_snapshots`, `delete_snapshot` | The snapshots of this world, and deleting one | World |
| `spawn_squad` | Spawns up to 256 mobs in formation, equipped as wanted | World |
| `command_squads` | Orders: move, advance, hold, attack, follow or free | World |
| `get_squads`, `remove_squads` | How the squads are doing, and taking them away | World |
| `save_scene` | Writes down a scene: camera shots, actors and cues on a timeline | World |
| `preview_scene` | Moments of a scene as one picture, to check the framing | Single-player world |
| `play_scene`, `stop_scene` | Plays a scene, from any second, and breaks it off | World |
| `record_scene` | Plays a scene and saves it as a video file | Single-player world |
| `get_scenes`, `delete_scene` | The saved scenes and how the last one went, and deleting one | World |
| `run_commands` | Runs any commands and returns their output | World; elsewhere see below |

*World* means a dedicated server or a single-player world. On someone else's server, connect to the
bridge there.

### Building and undo

- There are no templates. Ask for a house, a ruin or a harbour, and the agent designs it, draws it
  layer by layer with any block in any state, furnishes it, and checks it in pictures from outside and
  inside.
- One `place_blocks` call covers up to 1,000,000 blocks and is one step of undo. Large edits run in
  the background while the game keeps going, also while a single-player game is paused.
- Undo restores blocks and what was in them, such as a chest's contents, as well as paintings, item
  frames, armor stands and displays removed with `remove_decorations`. It takes back the entities the
  edit placed. It overwrites whatever
  changed in those places since. It does not cover what the game does by itself afterwards, such as
  water spreading, sand falling or leaves decaying, nor anything done by commands.
- Overwriting the wall behind a painting does not remove the painting at once; the game drops it a
  little later, and undo does not bring that one back. Use `remove_decorations` first.
- Decorations in an area nobody is near load only while the game is running, so copying or removing
  them there does not work while it is paused.
- Building where the world was never generated makes the game generate it first, which can stall it for
  a few seconds.
- The last 50 edits, or 3,000,000 changed blocks, are remembered until the world is closed.

### Builds and snapshots

- A **build** is a building to use again, in any world of this game. It keeps the blocks, what is in
  them, and decorations such as paintings, but no creatures. It can be placed turned or mirrored, and
  undone like any other edit. Up to 500,000 blocks.
- Builds are in `promptbridge/builds/<name>.nbt` in the game's folder, in the format of Minecraft's
  structure blocks. Structure files from elsewhere can be put there too. A build from 1.20.1 can be
  placed in 1.21.1, but not the other way round. Blocks of a mod that is missing are left out and
  named in the answer.
- A **snapshot** puts a place back as it was, whatever changed it: a battle, commands, an explosion or
  the player. That is what undo does not cover, so take one first. Up to 4,000,000 blocks and 256 wide.
- With `entities` set to `all`, creatures in the area return as well, alive and where they were, and
  those that came since are gone. Players are never touched. By default only decorations are.
- Restoring is an edit, so undo takes it back. Restore after a battle is over, or its fighters go on.
- Snapshots are kept with the world, in `promptbridge/snapshots/`, and work only in the version of
  Minecraft they were taken in.

### Squads and battles

- A squad is a group of any mobs, also from other mods. Squads on the same side are allies; every
  other side is an enemy. Players are attacked only if an order names them.
- The mod carries out an order by itself, so an agent gives one and looks in now and then. While
  under orders, mobs fight only whom the order allows, with their own way of fighting: archers shoot,
  creepers explode. A mob without an attack, such as a cow, only stands there.
- `move` ignores enemies, `advance` fights on the way, `hold` defends a place and returns to it,
  `attack` hunts the enemy down, `follow` accompanies a player or squad, `free` gives the mobs back
  their own mind.
- Up to 600 squad members can be alive at once. They drop nothing unless asked to.
- Squads move only where the game ticks: near a player, and not while a single-player game is paused.
  `get_squads` says when that is the case. By default Minecraft pauses as soon as another window is in
  front, such as the one with the agent; F3+P in the game turns that off.
- After the world was closed, the members are found again by their tag once an agent uses a squad
  tool, but they have no order any more and until then behave as usual for their kind.
- Undo does not cover squads or what they destroy, such as a creeper's crater.
- Commands reach them as `@e[tag=squad.<name>]`.

### Scenes

- A scene has **shots** (a fixed camera or a smooth path, looking at a point or keeping someone in
  view, moving along with them, zooming, tilting, shaking), **actors** (mobs that walk, look, speak in
  subtitles, swing, ride, fall, change what they hold), and **cues**: any command, and squads for
  battles. Subtitles, titles, fades and black bars belong to it as well.
- Scenes are kept with the world, in `promptbridge/scenes/<name>.json`, and can be played again at any
  time. Actors do exactly the same each time; squads fight for themselves, so a battle may end
  differently.
- While a scene plays, the player sees only the scene and cannot act. **Escape** ends it at once. It
  also ends if the player is hurt, since they could not defend themselves. Then the actors and the
  squads the scene raised vanish, the scene's `after` commands run, and the player has their own view
  back.
- The screen stays black for a few seconds first, while the game prepares the terrain of all shots.
- The camera has to stay within the player's render distance; the agent asks before moving the player.
- Actors walk straight from point to point, up and down steps but not around obstacles, and cannot be
  hurt. What cues do to the world stays, unless `after` puts it back; undo does not cover it.
- On a dedicated server, a scene plays its actors and cues for everyone there. The camera, subtitles
  and fades exist only in a single-player world for now.

### Videos

- `record_scene` films a scene frame by frame, at 24 to 60 pictures a second and up to 2160 lines high.
  The game waits for every picture, so the video is smooth even if the computer is not fast enough to
  play the scene that way. Recording may take longer than the scene, or less.
- Meanwhile the game runs at the speed of the recording, without sound, and the window may show only a
  part of the picture. In a world opened to LAN, that goes for the guests too. **Escape** ends it and
  keeps the video up to there.
- Videos are in `promptbridge/videos/` in the game's folder. They have **no sound**.
- With [ffmpeg](https://ffmpeg.org) installed and in the `PATH`, they are mp4 files. Without it they are
  avi files, which are many times larger and end at 2 GB.

### Other mods

- Mobs of any mod can join a squad or act in a scene without further ado.
- A mod can add **tools of its own**, which an agent sees next to the ones above, and **vehicles**. A
  squad member with a `vehicle` and a `crew` spawns as one unit: the first mob drives, the others man
  the guns, and one of the crew takes over when the driver dies. In a scene a vehicle is an actor
  that follows its track exactly, while its riders aim and fire.
- How a vehicle drives and shoots is up to its mod. Guns aim at the vehicle an enemy sits in, not at the
  enemy, whom its armour may protect. The bridge only fires with a clear line that no ally stands in.
- For mod authors: [the extension API](../README.md#the-extension-api).

### Pictures

`take_picture` moves only the camera, not the player, whose own view changes for about a second. The
camera has to be within the player's render distance. The default of 800 pixels costs an agent about
500 tokens, which is less than reading a small house back as blocks. On a dedicated server there is
nothing to draw a picture with; connect to a client as well.

### Commands

They run as the server, with full rights, and operators see them in chat like any other operator's.
On a server without PromptBridge they are sent as the player instead: with that player's rights, and
the output only appears in the game's chat.

`/mcp` speaks protocol version 2026-07-28 and the older 2025-11-25 and 2025-06-18. Any agent that
supports MCP over HTTP with a custom header can use it.

Scripts can use the plain endpoints instead, at `http://127.0.0.1:9880` with the same header.

A client and a dedicated server on the same machine need different `port` values.

| Endpoint | What it does |
| --- | --- |
| `GET /health` | Mod and Minecraft version, and the endpoints |
| `GET /capabilities` | `client`: whether there is a client. `server`: `none`, `integrated` or `dedicated`. |
| `GET /state` | Client, world and player as in Test Bridge, plus `server`. A missing side is `null`. |
| `POST /mcp` | The tools above, for agents |
| `GET /sources`, `POST /action` | As in Test Bridge. Sources and actions run on the client thread, so a dedicated server has neither, only the tools and vehicles of mods. |

## Safety

- **Off by default**, and a config file that cannot be understood keeps it off.
- **The token is mandatory.** Anyone who has it can run any command, including `/stop` and `/op`, so
  keep the file private.
- **Commands cannot be undone.** Make a backup before letting an agent loose on a world you care
  about, and keep Claude Code's question before each `run_commands` call.
- **Web pages are kept out**: a request with a foreign `Host` or `Origin` is refused.
- **Loopback only.** For a server on another machine, use an SSH tunnel to its loopback port.

## Development

`./gradlew build` puts the jars in `promptbridge/<version>/build/libs`. Each version has these runs:

| Run | What it is | Port on 1.21.1 | Port on 1.20.1 |
| --- | --- | --- | --- |
| `runPromptClientOff` | A client as a player gets it, bridge off | - | - |
| `runPromptClient` | A client with the bridge on | 9880 | 9890 |
| `runPromptServer` | A dedicated server with the bridge on | 9881 | 9891 |

```powershell
./gradlew :promptbridge:neoforge-1.21.1:runPromptClient
```

```powershell
./scripts/smoke-test-promptbridge.ps1 -Module neoforge-1.21.1 -Side client
```

`-PquickPlayWorld=<folder>` starts the client inside a world from its `run/client/saves`; add
`-InWorld` to the smoke test to expect that. On the very first 1.21.1 start, Minecraft's
accessibility screen is in the way; dismiss it once.

The Forge 1.20.1 server stops until Mojang's EULA is accepted in
`promptbridge/forge-1.20.1/run/server/eula.txt`. NeoForge skips that check in development.
