# Agent instructions

## What this project is

A client-side development mod that lets a script or an agent drive a running development client
over HTTP. One Gradle build on one branch carries it for two Minecraft versions, **NeoForge 1.21.1**
and **Forge 1.20.1**. Shared by several mod projects of the same author:
`Minecraft-Subnautica-Project/Subnautica-Mod`, `Flans-Mod-Ultimate-2.0-1.21.1` and
`Minecraft-Star-Wars-Project` on 1.21.1, `Flans-Mod-Ultimate-2.0` on 1.20.1.

Read `README.md` first. It carries the reasoning this file does not repeat.

## Two editions

**Test Bridge is the full development edition. PromptBridge is the production edition.** One
codebase, two mods:

| Sources | Test Bridge | PromptBridge |
| --- | --- | --- |
| `common/src/main` | yes | yes |
| `common/src/dev` | yes | no |
| `common/src/prod` | no | yes |

- **A new feature goes in `common/src/main`**, reachable through `SharedRoutes`, unless it is unsafe
  or pointless in a real game. Then it goes in `common/src/dev`. `common/src/prod` holds only how
  PromptBridge is configured and started.
- **A shared feature is also an MCP tool**, listed in `SharedRoutes.tools()`. Offer a tool only on a
  side where it can work.
- PromptBridge runs on dedicated servers, where loading a client class is a crash. In shared code,
  only reach `ClientThread`, `ClientCommand`, `VanillaState` and `GameVersion` behind the `client`
  check; version differences a server needs go in `ServerVersion`. The build cannot catch a mistake
  here; `runPromptServer` can.
- **Playing and working screens belong to Test Bridge alone**: the tools in `DrivingTools` press keys, click widgets and
  hold mouse buttons. They act on this client's own window, never on the desktop's pointer or focus, and a click names
  the snapshot of the screen it is based on.
- Both contain `dev.testbridge.api`, so a mod's hooks work with either, and only one can be
  installed at a time.
- PromptBridge's own rules: off by default, token mandatory, loopback only; no setting weakens these.
  Text from the game (chat, signs, books, names) reaches an agent as data and marked as such. World
  changes are bounded, undoable and spread over ticks. Its 1.20.1 jar **is** reobfuscated.
- It is built from `promptbridge/`, which takes its loader versions from Test Bridge's modules. It is
  not published to the Maven repository.

The rest of this file is about Test Bridge unless it says otherwise.

## Two versions, one tool

| Module | Loader | Java | Artifact | Consumers |
| --- | --- | --- | --- | --- |
| `neoforge-1.21.1` | NeoForge 1.21.1 | 21 | `dev.testbridge:testbridge` | `Subnautica-Mod`, `Flans-Mod-Ultimate-2.0-1.21.1`, `Minecraft-Star-Wars-Project` |
| `forge-1.20.1` | Forge 1.20.1, ModDevGradle `legacyforge` | 17 | `dev.testbridge:testbridge-1.20.1` | `Flans-Mod-Ultimate-2.0` |

**A feature belongs in `common/`, and so on both versions.** The goal is one tool, equally capable
on 1.20.1 and 1.21.1: the same endpoints, the same public API, the same JSON shapes, so a driving
script or a consuming mod's hook class does not care which version it is pointed at.

- `common/` is compiled into both modules and must not import anything from a loader
  (`net.neoforged`, `net.minecraftforge`) or call a Minecraft method that only one version has.
- When the two versions spell something differently, add a method to **both** `GameVersion` classes
  and call that from `common/`. Keep those methods small: what differs, not the logic around it.
- Some features rest on a game system only one version has. Then the endpoint or field still exists
  on the other and answers with a clear error, so a script gets a 4xx with a reason instead of a 404
  it has to interpret. Say in the commit message why.
- `docs/version-parity.md` lists what differs and why. Keep it current: it is part of the change.

## Non-negotiables

1. **The API in `dev.testbridge.api` is the product.** Four mods compile against it. Adding to it
   is cheap; changing or removing anything in it is not. It must stay free of Minecraft types, so
   consuming mods can unit-test against it. It is also the contract that keeps the two versions
   interchangeable.
2. **The bridge knows nothing about any consuming mod.** No mod id, no feature, no special case
   belongs in this repository. If Subnautica needs something, it needs a state source or an action
   of its own, through the public API.
3. **The three gates stay**, for Test Bridge. Client dist (`FMLEnvironment.dist` on 1.20.1, whose `@Mod` has no `dist`
   attribute), `FMLLoader.isProduction()`, and the `testbridge.port`
   property. No property may override the production check. Loopback stays spelled out as IPv4.
4. **Anything touching game state runs on the client thread**, through `ClientThread` — or, for
   world operations only, through `ClientTickQueue`. The README says why those are two different
   paths; do not merge them without re-measuring.
5. **No new runtime dependency.** The JDK brings the HTTP server, and `JsonWriter` is the whole
   JSON-writing story; `/mcp` reads JSON with Gson, which Minecraft itself brings. A
   library here would land in four other projects' development classpaths.
6. **Measured, not assumed.** Several comments in this code record a measurement — the IPv6
   loopback, the world-loading deadlock, the asynchronous screenshot write. Keep that habit, and
   keep the comment with the code it explains.
7. **Both versions, or a reason.** See *Two versions, one tool* above.
8. **The 1.20.1 jar stays in named mappings.** `obfuscateJar = false` is deliberate and
   `docs/version-parity.md` says why: a reobfuscated jar cannot load in a development run, which is
   the only place this mod is ever loaded.
9. **The artifact ids stay.** Consuming projects name `testbridge` and `testbridge-1.20.1`.

## Before you finish a change

```powershell
./gradlew build
```

```powershell
./gradlew spotlessApply
```

Then prove it still drives a client on both versions, which `build` cannot. This starts two clients,
1.21.1 on port 9876 and 1.20.1 on 9877:

```powershell
./gradlew runClientBridge
```

```powershell
./scripts/smoke-test.ps1
```

```powershell
./scripts/smoke-test.ps1 -Port 9877
```

For PromptBridge, start `runPromptClient` and `runPromptServer` of both versions and run
`scripts/smoke-test-promptbridge.ps1` against each; `promptbridge/README.md` has the details.

If the change touches the API or `scripts/test-bridge.gradle`, also check the cross-project path,
which is the one that breaks silently:

```powershell
./gradlew install
```

```powershell
./gradlew -p examples/consumer-1.21.1 runClientBridge
```

```powershell
./gradlew -p examples/consumer-1.20.1 runClientBridge
```

A change to the API, to `scripts/test-bridge.gradle` or to anything a consuming project compiles
against reaches those projects' CI only once it is published: the `Publish` workflow pushes to this
repository's `maven` branch, and "Publishing" in `README.md` has the steps. It is manual, and
starting it, pushing to that branch or bumping `mod_version` needs the user's word.

`Flans-Mod-Ultimate-2.0` and `Flans-Mod-Ultimate-2.0-1.21.1` carry verbatim copies of
`scripts/test-bridge.gradle`, so a change to it is copied there. `Subnautica-Mod` has a variant of
its own.

## Conventions

- `common/` is Java 17, which the 1.20.1 module's compiler enforces. Only `neoforge-1.21.1` may use
  21.
- Allman braces, as the Spotless Eclipse config enforces.
- Mod id and package root: `testbridge` / `dev.testbridge`, on both versions.
- Versions live in `gradle.properties` only: the root one for what both share, the module's for the
  rest.
- Comments explain **why**. A comment that restates the code is noise.
- English in code and documentation.
