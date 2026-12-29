# Test Bridge

A client-side development mod for NeoForge **1.21.1** and Forge **1.20.1** that lets a script or an
agent drive a running development client: run commands, load a world, take screenshots, read game
and mod state, quit.

It is a tool, not content. It adds nothing to the game, it refuses to start outside a development
environment, and a run that does not explicitly ask for it gets a mod that does nothing at all.

There is also a production edition, **PromptBridge**, for letting an AI agent work inside a real
game. It is built from the same code and lives in [promptbridge/](promptbridge/README.md).

## Two Minecraft versions

One branch, one Gradle build, one module per Minecraft version:

| Module | Loader | Java | Published as | `runClientBridge` port |
| --- | --- | --- | --- | --- |
| `neoforge-1.21.1` | NeoForge 1.21.1 | 21 | `dev.testbridge:testbridge` | 9876 |
| `forge-1.20.1` | Forge 1.20.1 | 17 | `dev.testbridge:testbridge-1.20.1` | 9877 |

They are the same tool: the same endpoints, the same `dev.testbridge.api`, the same JSON shapes.
Nearly all of it is one set of sources in `common/`, compiled into both. A driving script does not
need to know which version it is talking to, and a consuming mod's hook class compiles unchanged
against either. See `docs/version-parity.md` for the little that differs, and `AGENTS.md` for the
rule that keeps it little.

## Why it exists

Mod changes that are visible — water, fog, a HUD, a model — could not be checked without a person
sitting in front of the client. The existing option, a third-party development mod driven over
HTTP, was measured and found wanting: its command path reflects a method that exists on
`LocalPlayer` on neither 1.20.1 nor 1.21.1, and synthetic typing and key presses do not reach the
game. Neither loader ships anything client-side for this; the ready-made alternatives are either
for Fabric or are headless bots with no rendering at all.

So this exists, as its own project rather than buried in one mod, because several mods need it:
`Subnautica-Mod` first, then `Flans-Mod-Ultimate-2.0-1.21.1` and `Minecraft-Star-Wars-Project` on
1.21.1, and `Flans-Mod-Ultimate-2.0` on 1.20.1 — which is why the tool exists for both versions.

**The extension API is the product.** The HTTP server is the delivery mechanism. A consuming mod
contributes its own values to the state response — the air a diving mechanic thinks the player has,
the fog start and end the water renderer actually applied this frame — and a check that used to be
"does this look right?" becomes a comparison of numbers.

## Quick start

```powershell
./gradlew install
```

```powershell
./gradlew :neoforge-1.21.1:runClientBridge
```

```powershell
./scripts/smoke-test.ps1
```

For 1.20.1, the same with the other module and its port:

```powershell
./gradlew :forge-1.20.1:runClientBridge
```

```powershell
./scripts/smoke-test.ps1 -Port 9877
```

A task named without a module runs in both, so a bare `./gradlew runClientBridge` starts two
clients. That works, and is the quick way to check a change on both, because the modules listen on
different ports. Do not combine it with `-PbridgePort`, which would give both the same one.

`install` publishes both versions of the mod to the local Maven repository, which consuming projects consult before
the published copy — that is how an unreleased change reaches them. See "Publishing" for the
released route.
`runClientBridge` starts a client with the bridge listening on 127.0.0.1. The smoke test
drives that client end to end and asserts every step: it creates a flat world, runs a command and
proves the world changed, writes a screenshot, reads a state source and calls an action registered
through the public API, then quits the client.

Drive it by hand with the wrapper script, which takes `-Port` too:

```powershell
./scripts/bridge.ps1 world preset=flat gamemode=creative recreate=true
```

```powershell
./scripts/bridge.ps1 command "time set noon"
```

```powershell
./scripts/bridge.ps1 screenshot name=noon.png
```

```powershell
./scripts/bridge.ps1 state sources=demo
```

Or with any HTTP client at all; `curl` needs nothing special.

## Using it from another mod

Three steps, and `examples/consumer-1.21.1` and `examples/consumer-1.20.1` are working copies of all of
them.

**1.** Copy [scripts/test-bridge.gradle](scripts/test-bridge.gradle) into the consuming project's
`scripts/` folder and apply it at the end of its `build.gradle`. The file is the same for both
Minecraft versions; it picks the artifact by the ModDevGradle plugin the project applies:

```groovy
apply from: 'scripts/test-bridge.gradle'
```

**2.** Add the version to its `gradle.properties`:

```properties
test_bridge_version=0.3.0
```

**3.** Register what that mod should report, behind a presence check:

```java
// Client setup of the consuming mod:
if (ModList.get().isLoaded("testbridge"))
    MyBridgeHooks.register();

// MyBridgeHooks - the only class that mentions the bridge:
static void register()
{
    TestBridge.registerStateSource("subnautica", state ->
    {
        LocalPlayer player = Minecraft.getInstance().player;
        state.put("oxygen", player == null ? -1 : OxygenState.of(player).breath());
        state.object("fog", fog ->
        {
            fog.put("start", WaterFog.lastAppliedStart());
            fog.put("end", WaterFog.lastAppliedEnd());
        });
    });
}
```

Then, in the consuming project:

```powershell
./gradlew runClientBridge
```

The literal string `"testbridge"` in the check is deliberate: naming a constant from the bridge
would load a bridge class before the check, which is the one thing the check is there to prevent.

### What that arrangement guarantees

- The bridge is a `compileOnly` dependency, so it **cannot** end up in the consuming project's own
  jar, and it is never on a server or datagen classpath.
- At runtime it is added to **one** run, by laying the resolved module out under that project's
  `build/testbridge-maven`, pointing FML at that directory with `--fml.mavenRoots` and naming the
  artifact with `--fml.mods`. It is not copied into any mods folder, so no other run — not the
  normal client, not a server — can pick it up by accident.
- Only that run sets `testbridge.port`, and without that property the mod opens no socket.

### Why a static Maven repository, and not the alternatives

| Option | Why not |
| --- | --- |
| **A static Maven repository, with mavenLocal first** | Chosen. The `maven` branch of this repository is served by GitHub Pages, so a consuming project resolves the bridge with one repository and one `compileOnly` line — a fresh clone and a CI runner included, which a local install alone cannot serve. `./gradlew install` here still wins locally, so iterating on the bridge needs no publish. |
| Composite build (`includeBuild`) | Would pull a second ModDevGradle build into every consuming project's configuration, slowing every build for a tool used in one run. It also ties the two checkouts together on disk. |
| Hash-checked jar download | The pattern this project's `minecraft-mcp.gradle` uses for a *third-party* mod, and right for one: a pinned release with a known hash. Wrong here, because this is the user's own code under active change — every edit would mean a release and a new hash in three projects. |
| A checked-in jar | Would put a binary of this project into three repositories, each needing a manual refresh on every API change. |

## Publishing

The bridge is published to the static Maven repository that this repository's `maven` branch serves
through GitHub Pages at <https://antonit99.github.io/Minecraft-Test-Bridge/>. The `Publish`
workflow ([.github/workflows/publish.yml](.github/workflows/publish.yml)) runs only when started by
hand, on `master`, and publishes both Minecraft versions. Never start it without the user asking.

One-time setup, done by the user:

1. Create an empty `maven` branch in this repository holding a `README.md` and an empty
   `.nojekyll`, and enable GitHub Pages for `maven`, root folder.
2. Nothing else: the workflow pushes with the repository's own `GITHUB_TOKEN`.

Each release:

1. Decide whether `mod_version` in `gradle.properties` needs a bump. Overwriting a published
   version works, but consuming builds cache a resolved version, so a bump is the honest way to
   hand out a changed API — and the consuming projects then bump `test_bridge_version` with it.
   Both Minecraft versions share the number, so equal versions mean an equal API.
2. Make sure `./gradlew build` passes.
3. Run `Publish` on `master`, from the Actions tab.

The two versions go into the same repository under different artifact ids, so neither overwrites
the other.

## HTTP endpoints

All answers are JSON. A failure answers `{"ok": false, "error": "..."}` with a status that
distinguishes a bad request (400), a wrong state such as no world loaded (409) and a broken bridge
(500).

| Endpoint | Method | What it does |
| --- | --- | --- |
| `/health` | GET | Answers while the client is still loading. `clientReady` turns true once the game loop has ticked — poll this rather than guessing a start-up time. `minecraft` and `pid` tell which client answers. |
| `/capabilities` | GET | What can be reached right now: `client`, and `server` as `none` or `integrated`. |
| `/state` | GET | The whole state: client, world, player, integrated server, loaded mods, and every registered state source. `?sources=a,b` narrows to named sources, `?vanilla=false` drops everything but them. |
| `/sources` | GET | The names a consuming mod has registered, state sources and actions. |
| `/command` | POST | Runs a chat command. `?command=time+set+noon`, or the command as the request body. A leading `/` is optional. |
| `/screenshot` | POST | Writes a PNG into the run's `screenshots` folder and answers with its absolute path, size and pixel dimensions. `?name=` sets the file name. |
| `/action` | POST | Runs an action a consuming mod registered. `?name=...`, plus whatever parameters that action reads. |
| `/mcp` | POST | The Model Context Protocol, for AI agents: state, sources, actions, pictures, building with undo, squads, scenes and commands as typed tools, and [tools that play and work screens](#playing-and-working-screens). `claude mcp add --transport http minecraft http://127.0.0.1:9876/mcp` connects Claude Code. |
| `/input` | POST | `?action=use_block` uses the targeted block with the main hand. `?action=click&screen=...&x=...&y=...` clicks a container in GUI coordinates. Use the `client.screen` class from `/state` and divide screenshot coordinates by `client.window.guiScale`. The optional `button` defaults to 0 (left). A block use may open a menu asynchronously. |
| `/wait` | POST | Waits for client ticks: `?ticks=40`. This is how a script waits for a world to settle before a screenshot, instead of sleeping and hoping. |
| `/world` | POST | Creates or opens a single-player world and enters it. `?preset=flat&gamemode=creative&difficulty=peaceful&seed=1&cheats=true&recreate=true`. `preset` takes any registered world preset, a mod's own included. |
| `/leave` | POST | Leaves the world back to the title screen. |
| `/quit` | POST | Ends the client. Leaves the world first so it is saved, unless `?save=false`. |

The answer to `/command` means the command was sent, not that it did anything: the server replies
asynchronously. Check the effect with `/state` — which is what state sources are for.

## Playing and working screens

Test Bridge has tools of its own at `/mcp` that do what a player does with mouse and keyboard. PromptBridge has none of
them. A script calls them with `./scripts/bridge.ps1 tool ui_state`, or with a `tools/call` request that carries the header
`MCP-Protocol-Version: 2025-11-25`.

| Tools | What they do |
| --- | --- |
| `ui_state` | The open screen, its size and its widgets with ids, labels, positions and values. |
| `ui_click`, `ui_scroll`, `ui_type`, `ui_close` | Click or drag a widget or a position, turn the wheel, fill in the focused field, close the screen as Escape does. |
| `ui_hover`, `ui_capture` | Show a tooltip and save a picture, on request as with Shift held. |
| `press_key`, `hold_key`, `mouse_button`, `turn_view` | Play: one or more key presses, a held key binding or mouse button, and the view. |
| `interact_entity` | Use an entity as a right-click does, wherever the crosshair is. |
| `open_world`, `leave_world`, `wait_ticks` | The same as `/world`, `/leave`, `/quit` and `/wait`. |

- **Snapshots.** `ui_state` numbers what it saw, and an input names that number. If the screen has changed since, the
  input is refused, so a click never lands on what took a button's place. Every input answers with the new state.
- **Only this client.** Input goes to the screen, the key bindings or the client's own window. The pointer and focus of
  the desktop stay where they are, and the client may be in the background or on another computer.
- **Windows only** are `mouse_button`, Shift, and hovering a position: Minecraft reads those from the window system, so
  the bridge sends the window a message. Elsewhere they are refused with that reason.
- **Fields a mod draws itself** are not in `ui_state`. Click them by position, and empty them with `press_key` `end`, then
  `backspace` with `times`.
- **Release what you hold.** A held key or button stays down until it is released or a screen opens.

## The extension API

The types in `dev.testbridge.api` do not mention Minecraft, so the code a consuming
mod writes against them can be unit-tested without a game.

- **`TestBridge`** — the facade. `registerStateSource(name, source)`, `registerAction(name, action)`
  and their removals. Registration always succeeds whether or not the HTTP server is running, so a
  consuming mod registers unconditionally and never branches on the bridge being active.
- **`StateSource`** — `void writeState(StateBuilder state)`. Appears as `sources.<name>` in
  `/state`.
- **`StateBuilder`** / **`ArrayBuilder`** — write values, nested objects and arrays. `NaN` and the
  infinities are written as `null`, so a broken fog value stays visible instead of producing
  unparseable JSON.
- **`BridgeAction`** — `void run(ActionRequest request, StateBuilder result)`, reachable as
  `POST /action?name=...`. For the things a chat command cannot express. If a `/`-command can do
  it, use the command.
- **`BridgeTool`** — a tool an agent sees next to the built-in ones, registered with
  `registerTool(tool)`. It has a name, a description and typed parameters; the bridge checks the
  arguments before the handler runs. `BridgeTool.onServer(...)` runs on the server thread, also on a
  dedicated server, `BridgeTool.onClient(...)` on the client thread. A tool cannot replace a built-in
  one: on the same name the built-in one stays and the log says so.
- **`VehicleProvider`** — makes a mod's vehicles usable in squads and scenes, registered with
  `registerVehicles(modId, provider)`. The bridge says where to drive, what to aim at and when to
  fire; seats, steering and guns stay the mod's business. Creatures need no provider: any mob works.

```java
TestBridge.registerTool(BridgeTool.onServer("mymod_storm", "Starts a sandstorm.")
    .position("center", "Where it is strongest.").required()
    .integer("minutes", "Default: 5.", 1, 60)
    .run((request, result) -> result.put("started", Storms.start(request.position("center"), request.integer("minutes", 5)))));
```

Register tools and vehicles in common setup, so that they exist on a dedicated server too, and state
sources and actions in client setup. Test Bridge and PromptBridge carry the same API under two mod
ids: check for `testbridge` and for `promptbridge` before touching a class that mentions it. The
example projects under `examples/` show all of this in `ExampleAgentHooks`.

### Two rules

**State sources and actions run on the client thread.** The bridge hands the call to
`Minecraft.getInstance().submit(...)` and waits, so reading `Minecraft`, the level and the player
directly is safe and needs no synchronisation of your own. Tools for the server and vehicle
providers run on the server thread instead. For the same reason the body must be
quick and must never block: it runs between two frames or ticks.

**Report what the game did, not what it was asked to do.** A renderer that remembers the fog
density it last applied is what makes a rendering change checkable. A source that recomputes the
value it thinks it should have applied proves nothing.

Names are lower case from `a-z 0-9 . _ -`, at most 64 characters. Use the mod id as the name of the
main source, so two consuming mods in one run cannot collide.

## Safety

The bridge can run commands as the player, so the question is who can reach it.

- **Client side only.** On 1.21.1 `@Mod(dist = Dist.CLIENT)` keeps the class from being constructed
  on a dedicated server. Forge 1.20.1's `@Mod` has no such attribute, so there the constructor
  checks `FMLEnvironment.dist` and registers nothing. Same gate, the only place that loader offers.
- **`FMLLoader.isProduction()`**, and there is no property that overrides it: a jar that reached a
  real installation by accident opens no socket and says so in the log.
- **`testbridge.port` must be set.** No property, no server. This is what keeps the bridge inert in
  every run of a consuming project except the one that asks for it.
- **Loopback only**, spelled out as the IPv4 address `127.0.0.1` rather than taken from
  `InetAddress.getLoopbackAddress()` — on this platform that returns `::1`, and the result is a
  bridge that answers `http://[::1]:9876` while refusing `http://127.0.0.1:9876`, which looks
  exactly like a bridge that failed to start.
- **An optional token.** Set `testbridge.token` (`-PbridgeToken=...` in a consuming project) and
  every request must carry it as the `X-TestBridge-Token` header or a `token` query parameter. It
  is compared in constant time. Worth setting on a machine other people can reach, because anything
  that can open that socket can play the game.
- A foreign `Host` or `Origin` header is refused. One or the other is what a web page driving a
  developer's open browser at the loopback address would send.

## Things worth knowing

**Pause on lost focus.** A single-player game pauses when its window loses focus, and a driven
client never has focus. The client keeps answering requests while paused — it drains its task queue
every frame — but the world stops advancing, so a command lands and nothing happens, which reads
exactly like a broken mod. A bridged run therefore turns `pauseOnLostFocus` off in memory at
start-up. It is not written to `options.txt`, because a consuming project may point its driven run
at the same game directory as its normal client. `-Dtestbridge.keepPauseOnLostFocus` keeps the
vanilla behaviour.

**Why world loading is on its own path.** `/world` and `/leave` run from inside
`Minecraft.tick()`, not from the client's task queue like every other endpoint.
`Minecraft.doWorldLoad` does not return until the integrated server is ready, and while it waits it
drives its own render loop. Called from a submitted task that was measured to never finish: the
integrated server's first tick stopped making progress and the client span in the wait loop until
it was killed. Vanilla reaches the same code from a screen's button handler, which runs inside
`Minecraft.tick()`, and from there it completes in a few seconds. So the bridge calls it from the
same place vanilla does. Tick events stop firing while a world loads, so a request queued behind
one waits for it — which is why only world operations use that path.

**Do not rebuild while a driven client is running.** A development client reads your
mod's classes out of the build output directory for its whole session, so a second Gradle
build that recompiles meanwhile deletes and rewrites files the running JVM has not loaded
yet. The failure looks like a class the project plainly contains going missing mid-run —
a `NoClassDefFoundError` from somewhere unrelated to what you changed — and it is neither
a bug in the mod nor in the bridge. It cost an afternoon's confusion once; quit the client
with `POST /quit` before compiling, which is one of the things that endpoint is for.

**Timeouts.** A client-thread call gives up after 10 seconds by default
(`-Dtestbridge.timeoutMillis`); world loading gets 180. A timeout answers 504 rather than hanging.

**Screenshots** are written asynchronously by Minecraft, on an IO thread. The bridge waits for that
write before answering, so a 200 means the PNG is on disk, not that one was requested.

## Project layout

| Path | What is there |
| --- | --- |
| `common/src/main/java/dev/testbridge/api` | The public API. The part that matters, and the part to keep stable. |
| `common/src/main/java/dev/testbridge/internal` | What both editions share: the HTTP server, the JSON writer, the thread plumbing, the state. |
| `common/src/dev/java`, `common/src/devTest/java` | What only Test Bridge has: its gates, endpoints such as `/world`, `/input` and `/quit`, and the tools that play. |
| `common/src/prod/java`, `promptbridge/` | PromptBridge, the production edition. |
| `common/src/test/java` | Unit tests for the JSON writer and the registry, which need no game. Both modules run them. |
| `neoforge-1.21.1`, `forge-1.20.1` | One module per Minecraft version: the entry point, `GameVersion`, `ServerVersion`, the mod metadata, the version numbers. |
| `gradle/version-module.gradle` | The build both modules share, and why `common` is not a project of its own. |
| `scripts/bridge.ps1` | A thin wrapper around the endpoints. |
| `scripts/smoke-test.ps1` | The end-to-end check. |
| `scripts/test-bridge.gradle` | The drop-in for consuming projects, on either version. |
| `examples/consumer-*` | Separate Gradle builds that use the drop-in, as a real consuming project would, one per version. |
| `docs/version-parity.md` | What differs between 1.21.1 and 1.20.1, and why. |

Run an example consumer, which registers a state source and an action of its own:

```powershell
./gradlew -p examples/consumer-1.21.1 runClientBridge
```

```powershell
./gradlew -p examples/consumer-1.20.1 runClientBridge
```

## Development

```powershell
./gradlew build
```

```powershell
./gradlew spotlessApply
```

Allman braces, as the Spotless Eclipse config enforces. Comments say **why**, not what. Everything
in `common/` has to compile with Java 17, because the 1.20.1 module compiles it with that; `build`
fails otherwise.

Each module compiles against one loader build but declares a wide runtime range, because a consuming
project may sit a few builds either side of it. The mod touches a handful of long-lived client
methods, all of them named in this README where the choice was not obvious.

An IDE that insists on a source folder belonging to one module will show `common/` under only one of
the two. That affects navigation there, not the Gradle build.
