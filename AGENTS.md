# Agent instructions

## What this project is

A client-side NeoForge **1.21.1** development mod that lets a script or an agent drive a running
development client over HTTP. Shared by several mod projects of the same author:
`Minecraft-Subnautica-Project/Subnautica-Mod`, `Flans-Mod-Ultimate-2.0-1.21.1` and
`Minecraft-Star-Wars-Project`.

Read `README.md` first. It carries the reasoning this file does not repeat.

## Non-negotiables

1. **The API in `dev.testbridge.api` is the product.** Three mods compile against it. Adding to it
   is cheap; changing or removing anything in it is not. It must stay free of Minecraft types, so
   consuming mods can unit-test against it.
2. **The bridge knows nothing about any consuming mod.** No mod id, no feature, no special case
   belongs in this repository. If Subnautica needs something, it needs a state source or an action
   of its own, through the public API.
3. **The three gates stay.** `Dist.CLIENT`, `FMLLoader.isProduction()`, and the `testbridge.port`
   property. No property may override the production check. Loopback stays spelled out as IPv4.
4. **Anything touching game state runs on the client thread**, through `ClientThread` — or, for
   world operations only, through `ClientTickQueue`. The README says why those are two different
   paths; do not merge them without re-measuring.
5. **No new runtime dependency.** The JDK brings the HTTP server, and `JsonWriter` is the whole
   JSON story. A library here would land in three other projects' development classpaths.
6. **Measured, not assumed.** Several comments in this code record a measurement — the IPv6
   loopback, the world-loading deadlock, the asynchronous screenshot write. Keep that habit, and
   keep the comment with the code it explains.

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

## Conventions

- Java 21. Allman braces, as the Spotless Eclipse config enforces.
- Mod id and package root: `testbridge` / `dev.testbridge`.
- Versions live in `gradle.properties` only.
- Comments explain **why**. A comment that restates the code is noise.
- English in code and documentation.
