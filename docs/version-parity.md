# Version parity

The bridge exists for two Minecraft versions, from one repository:

| Branch | Worktree | Loader | Java | Published as |
| --- | --- | --- | --- | --- |
| `master` | `Minecraft-Test-Bridge` | NeoForge 1.21.1 | 21 | `dev.testbridge:testbridge` |
| `1.20.1-forge` | `Minecraft-Test-Bridge-1.20.1` | Forge 1.20.1 | 17 | `dev.testbridge:testbridge-1.20.1` |

This file is the map a port follows. It is identical on both branches, and it is part of the change
whenever the answer to "does this exist on both versions?" changes.

## What is the same

**Everything a caller can see.** The same ten endpoints, the same query parameters, the same JSON
shapes, the same status codes. `GET /health` on either version lists the same endpoint set. A
driving script written against one works against the other with no change but the port it knocks
on, which is why `scripts/bridge.ps1` and `scripts/smoke-test.ps1` are byte-for-byte identical on
the two branches and both pass on both.

**Everything a consuming mod compiles against.** `dev.testbridge.api` is identical: same package,
same types, same signatures, no Minecraft types. A mod's hook class moves between the two versions
unchanged. The mod id is `testbridge` on both, so the presence check
`ModList.get().isLoaded("testbridge")` is the same line in a 1.20.1 and a 1.21.1 consumer.

**Everything that is pure Java.** These files are identical on both branches and can be copied
verbatim when a change touches them:

- `src/main/java/dev/testbridge/api/` — all six types
- `src/main/java/dev/testbridge/internal/` — `BridgeException`, `BridgeServer`, `BridgeSettings`,
  `ClientThread`, `DemoStateSource`, `HttpSupport`, `JsonWriter`
- `src/test/java/` — both tests
- `scripts/bridge.ps1`, `scripts/smoke-test.ps1`
- `config/spotless/eclipse-java-formatter.xml`, `.editorconfig`

**No endpoint, field or action exists on one version only.** There is nothing to list here, and
that is the point of the rule in `AGENTS.md`.

## What differs, and why

### The build

| | 1.21.1 | 1.20.1 |
| --- | --- | --- |
| Plugin | `net.neoforged.moddev` | `net.neoforged.moddev.legacyforge` |
| Extension | `neoForge { version = neo_version }` | `legacyForge { enable { forgeVersion = "1.20.1-47.4.29" } }` |
| Java toolchain | 21 | 17 |
| Plugin repositories | Gradle plugin portal only | plus `maven.minecraftforge.net` and `maven.parchmentmc.org` |
| Mod metadata | `META-INF/neoforge.mods.toml` | `META-INF/mods.toml` |
| Dependency entry | `type="required"`, `modId="neoforge"` | `mandatory=true`, `modId="forge"` |
| Version mismatch | `[[mods.displayTest]]` table | `displayTest` field in `[[mods]]` |
| `pack.mcmeta` | `pack_format` 34 | `pack_format` 15 |
| Artifact id | `testbridge` | `testbridge-1.20.1` |

Two of those deserve more than a table row.

**`obfuscateJar = false`.** A Forge 1.20.1 production jar carries SRG names, and ModDevGradle
reobfuscates the jar by default. The bridge turns that off. It is only ever loaded into a
development run, where Minecraft is in named mappings, so a reobfuscated jar would be unloadable in
the one place this mod is used. It is also what lets a consuming project load the jar with
`--fml.mavenRoots` without a remapping configuration, which is otherwise needed for every external
mod a 1.20.1 project consumes. 1.21.1 has no such step at all.

**The artifact id carries the Minecraft version.** Both branches publish to the same local Maven
repository under the same group, so one of the two has to be distinguishable. `testbridge` stayed
with 1.21.1 because three projects already name it; `testbridge-1.20.1` is the 1.20.1 artifact, and
`scripts/test-bridge.gradle` on this branch names it.

### The loader-facing code

Four files in `src/main` differ, plus `ExampleConsumerMod` in the example consumer:

**`TestBridgeMod`** — `net.minecraftforge.*` in place of `net.neoforged.*`;
`MinecraftForge.EVENT_BUS` for `NeoForge.EVENT_BUS`; the constructor takes
`FMLJavaModLoadingContext` rather than `(IEventBus, ModContainer)`; `addListener` needs a typed
lambda parameter because Forge's event bus has no `(Class, Consumer)` overload. The one difference
that is not mechanical: Forge 1.20.1's `@Mod` has no `dist` attribute, so the client-only gate that
the annotation carries on 1.21.1 is an explicit `FMLEnvironment.dist != Dist.CLIENT` check at the
top of the constructor. `FMLLoader.isProduction()` exists on both and is spelled the same.

**`BridgeTicks`, `ClientTickQueue`** — Forge 1.20.1 has one `TickEvent.ClientTickEvent` with a
`phase` field where 1.21.1 has `ClientTickEvent.Post`. Both handlers check
`event.phase == TickEvent.Phase.END`, which is the same moment in the tick.

**`VanillaState`** — `ForgeRegistries.FLUID_TYPES.get().getKey(...)` for
`NeoForgeRegistries.FLUID_TYPES.getKey(...)`. The `.get()` is there because Forge 1.20.1 builds
that registry late and exposes it as a `Supplier`.

**`BridgeRoutes`** — three vanilla signatures moved between the versions:

| Does | 1.21.1 | 1.20.1 |
| --- | --- | --- |
| Open an existing world | `createWorldOpenFlows().openWorld(name, onFail)` | `createWorldOpenFlows().loadLevel(lastScreen, name)` |
| Create a world | `createFreshLevel(name, settings, options, dimensions, screen)` | same without the trailing screen |
| Leave a world | `minecraft.disconnect()` | `minecraft.clearLevel(new GenericDirtMessageScreen(...))`, then the title screen |

`Minecraft.disconnect()` does not exist on 1.20.1; `clearLevel` is what it calls underneath, and
the dirt screen is the one the pause menu hands it, so the integrated server has somewhere to
render while it finishes saving. Both versions run `/world` and `/leave` through `ClientTickQueue`
for the reason the README gives — on 1.20.1 `clearLevel` drives its own tick loop too, so the
measurement that put world operations on that path holds there as well.
