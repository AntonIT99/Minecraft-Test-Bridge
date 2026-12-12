# Agent instructions

## What this project is

A client-side development mod that lets a script or an agent drive a running development client
over HTTP. One repository carries it for two Minecraft versions, and **this worktree is the Forge
1.20.1 one** (`1.20.1-forge`); `master` is NeoForge 1.21.1. Shared by several mod projects of the
same author: `Flans-Mod-Ultimate-2.0` on 1.20.1, and `Minecraft-Subnautica-Project/Subnautica-Mod`,
`Flans-Mod-Ultimate-2.0-1.21.1` and `Minecraft-Star-Wars-Project` on 1.21.1.

Read `README.md` first. It carries the reasoning this file does not repeat.

## Two versions, one tool

| Branch | Worktree | Loader | Java | Artifact | Consumers |
| --- | --- | --- | --- | --- | --- |
| `master` | `Minecraft-Test-Bridge` | NeoForge 1.21.1 | 21 | `dev.testbridge:testbridge` | `Subnautica-Mod`, `Flans-Mod-Ultimate-2.0-1.21.1`, `Minecraft-Star-Wars-Project` |
| `1.20.1-forge` | `Minecraft-Test-Bridge-1.20.1` | Forge 1.20.1, ModDevGradle `legacyforge` | 17 | `dev.testbridge:testbridge-1.20.1` | `Flans-Mod-Ultimate-2.0` |

**When any mod or project needs a feature in this bridge, first decide whether it is meaningful on
both versions — and when it is, implement it on both.** The goal is one tool, equally capable on
1.20.1 and 1.21.1: the same endpoints, the same public API, the same JSON shapes, so a driving
script or a consuming mod's hook class does not care which version it is pointed at.

- Most features are meaningful on both: an endpoint, a state field, an action, a script, a
  document. Do both, in the same sitting, with the same commit subject on each branch.
- Some are not, because they rest on a game system only one version has. Then implement it where it
  belongs and say in the commit message why the other version does not get it.
- A feature that is meaningful on both but harder on one is still owed on both. If a port truly
  cannot work, the endpoint or field still exists there and answers with a clear error, so a script
  gets a 4xx with a reason instead of a 404 it has to interpret.
- The two branches never merge into each other: the loader-facing code differs. Port by hand.
  `docs/version-parity.md` lists which files are identical on both branches — most of them — and
  what differs in the handful that are not, with the reason for each. Keep it current: it is part
  of the change, not a note about it.

## Non-negotiables

1. **The API in `dev.testbridge.api` is the product.** Four mods compile against it. Adding to it
   is cheap; changing or removing anything in it is not. It must stay free of Minecraft types, so
   consuming mods can unit-test against it. It is also the contract that keeps the two versions
   interchangeable, so a change here is a change on both branches.
2. **The bridge knows nothing about any consuming mod.** No mod id, no feature, no special case
   belongs in this repository. If Flan's needs something, it needs a state source or an action of
   its own, through the public API.
3. **The three gates stay.** The client-side check (`FMLEnvironment.dist`, because Forge 1.20.1's
   `@Mod` has no `dist` attribute), `FMLLoader.isProduction()`, and the `testbridge.port` property.
   No property may override the production check. Loopback stays spelled out as IPv4.
4. **Anything touching game state runs on the client thread**, through `ClientThread` — or, for
   world operations only, through `ClientTickQueue`. The README says why those are two different
   paths; do not merge them without re-measuring.
5. **No new runtime dependency.** The JDK brings the HTTP server, and `JsonWriter` is the whole
   JSON story. A library here would land in four other projects' development classpaths.
6. **Measured, not assumed.** Several comments in this code record a measurement — the IPv6
   loopback, the world-loading deadlock, the asynchronous screenshot write. Keep that habit, and
   keep the comment with the code it explains.
7. **Both versions, or a reason.** See *Two versions, one tool* above.
8. **The jar stays in named mappings.** `obfuscateJar = false` is deliberate and
   `docs/version-parity.md` says why: a reobfuscated jar cannot load in a development run, which is
   the only place this mod is ever loaded.

## Before you finish a change

```powershell
./gradlew build
```

```powershell
./gradlew spotlessApply
```

Then prove it still drives a client, which `build` cannot:

```powershell
./gradlew runClientBridge
```

```powershell
./scripts/smoke-test.ps1
```

If the change touches the API or `scripts/test-bridge.gradle`, also check the cross-project path,
which is the one that breaks silently:

```powershell
./gradlew install
```

```powershell
./gradlew -p examples/consumer runClientBridge
```

A change to the API, to `scripts/test-bridge.gradle` or to anything a consuming project compiles
against reaches those projects' CI only once it is published: the `Publish` workflow pushes to this
repository's `maven` branch, and "Publishing" in `README.md` has the steps. It is manual, and
starting it, pushing to that branch or bumping `mod_version` needs the user's word.

And unless the change is genuinely 1.20.1-only, do the same in the other worktree before you call
it done:

```powershell
cd ../Minecraft-Test-Bridge
```

## Conventions

- Java 17 here, Java 21 on `master` — so code written here ports upward unchanged, and a feature
  written there must not reach for a language or library feature 17 lacks without needing it.
- Allman braces, as the Spotless Eclipse config enforces.
- Mod id and package root: `testbridge` / `dev.testbridge`, on both versions.
- Versions live in `gradle.properties` only.
- Comments explain **why**. A comment that restates the code is noise.
- English in code and documentation.
