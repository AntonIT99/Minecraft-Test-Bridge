# Version parity

One build carries the bridge for two Minecraft versions:

| Module | Loader | Java | Published as |
| --- | --- | --- | --- |
| `neoforge-1.21.1` | NeoForge 1.21.1 | 21 | `dev.testbridge:testbridge` |
| `forge-1.20.1` | Forge 1.20.1 | 17 | `dev.testbridge:testbridge-1.20.1` |

This file says what differs between them and why. It is part of the change whenever the answer to
"does this exist on both versions?" changes.

## What is the same

**Everything in `common/`**, which is nearly everything: the public API, the server, the endpoints,
the vanilla state, the tests, and the parts that belong to one edition (`common/src/dev`, `common/src/prod`). It is one set of files compiled into each module, so it cannot drift.
That covers everything a caller can see (endpoints, query parameters, JSON shapes, status codes) and
everything a consuming mod compiles against, `dev.testbridge.api`.

The mod id is `testbridge` on both, so the presence check `ModList.get().isLoaded("testbridge")` is
the same line in a 1.20.1 and a 1.21.1 consumer. `scripts/` serves both as well, the consuming
projects' `test-bridge.gradle` included.

**No endpoint, field or action exists on one version only.** There is nothing to list here, and
that is the point of the rule in `AGENTS.md`.

## What differs, and why

### The build

| | 1.21.1 | 1.20.1 |
| --- | --- | --- |
| Plugin | `net.neoforged.moddev` | `net.neoforged.moddev.legacyforge` |
| Extension | `neoForge { version = neo_version }` | `legacyForge { enable { forgeVersion = "1.20.1-47.4.32" } }` |
| Java toolchain | 21 | 17 |
| Plugin repositories | Gradle plugin portal only | plus `maven.minecraftforge.net` and `maven.parchmentmc.org` |
| Mod metadata | `META-INF/neoforge.mods.toml` | `META-INF/mods.toml` |
| Dependency entry | `type="required"`, `modId="neoforge"` | `mandatory=true`, `modId="forge"` |
| Version mismatch | `[[mods.displayTest]]` table | `displayTest` field in `[[mods]]` |
| `pack.mcmeta` | `pack_format` 34 | `pack_format` 15 |
| Artifact id | `testbridge` | `testbridge-1.20.1` |
| Default `runClientBridge` port | 9876 | 9877 |

Two of those deserve more than a table row.

**`obfuscateJar = false`.** A Forge 1.20.1 production jar carries SRG names, and ModDevGradle
reobfuscates the jar by default. The bridge turns that off. It is only ever loaded into a
development run, where Minecraft is in named mappings, so a reobfuscated jar would be unloadable in
the one place this mod is used. It is also what lets a consuming project load the jar with
`--fml.mavenRoots` without a remapping configuration, which is otherwise needed for every external
mod a 1.20.1 project consumes. 1.21.1 has no such step at all.

**The artifact id carries the Minecraft version.** Both modules publish to the same repositories
under the same group, so one of the two has to be distinguishable. `testbridge` stayed with 1.21.1
because three projects already named it. `scripts/test-bridge.gradle` picks the right one by the
ModDevGradle extension it finds in the consuming project.

The rest of the build is shared, in `gradle/version-module.gradle`.

### The loader-facing code

Each module has three classes of its own, and `ExampleConsumerMod` differs in the example consumers.

**`TestBridgeMod`**, the entry point: the loader's packages and event bus. Its constructor takes
`(IEventBus, ModContainer)` on 1.21.1 and `FMLJavaModLoadingContext` on 1.20.1. Two differences are
not mechanical:

- Forge 1.20.1's `@Mod` has no `dist` attribute, so the client-only gate that the annotation carries
  on 1.21.1 is an explicit `FMLEnvironment.dist != Dist.CLIENT` check at the top of the constructor.
- Forge 1.20.1 has one `TickEvent.ClientTickEvent` with a `phase` field where 1.21.1 has
  `ClientTickEvent.Post`. The handler checks for `Phase.END`, which is the same moment in the tick.

What the entry points have in common is in `BridgeLifecycle`.

**`GameVersion`**, the calls `common/` needs that the versions spell differently:

| Does | 1.21.1 | 1.20.1 |
| --- | --- | --- |
| Open an existing world | `createWorldOpenFlows().openWorld(name, onFail)` | `createWorldOpenFlows().loadLevel(lastScreen, name)` |
| Create a world | `createFreshLevel(name, settings, options, dimensions, screen)` | same without the trailing screen |
| Leave a world, then show the title screen | `minecraft.disconnect()` | `minecraft.clearLevel(new GenericDirtMessageScreen(...))` |
| Name a fluid type | `NeoForgeRegistries.FLUID_TYPES.getKey(...)` | `ForgeRegistries.FLUID_TYPES.get().getKey(...)` |
| Whether the terrain in view is meshed | `levelRenderer.hasRenderedAllSections()` | `levelRenderer.hasRenderedAllChunks()` |
| Draw a frame | `gameRenderer.render(minecraft.getTimer(), true)` | `gameRenderer.render(minecraft.getFrameTime(), Util.getNanos(), true)` |
| Turn and zoom a scene's camera, hide player and HUD | `ViewportEvent`, `RenderPlayerEvent`, `RenderGuiEvent` of NeoForge | the same events of Forge |
| List the mods | `net.neoforged.fml.ModList` | `net.minecraftforge.fml.ModList` |
| Turn the mouse wheel over a screen | `mouseScrolled(x, y, 0, notches)` | `mouseScrolled(x, y, notches)` |

The HUD needs an event because `hideGui` is not enough: 1.20.1 draws the chat all the same while a
screen is open.

`Minecraft.disconnect()` does not exist on 1.20.1; `clearLevel` is what it calls underneath, and
the dirt screen is the one the pause menu hands it, so the integrated server has somewhere to
render while it finishes saving. Both versions run `/world` and `/leave` through `ClientTickQueue`
for the reason the README gives — on 1.20.1 `clearLevel` drives its own tick loop too, so the
measurement that put world operations on that path holds there as well.

The `.get()` on 1.20.1's `FLUID_TYPES` is there because Forge builds that registry late and exposes
it as a `Supplier`.

A saved build carries the version it was written in. 1.21.1 upgrades one from 1.20.1 with Minecraft's
own data fixer; 1.20.1 refuses one from 1.21.1, because nothing can turn it back.

**`ServerVersion`**, the same for calls a dedicated server needs. `GameVersion` names client classes,
so it cannot be loaded there:

| Does | 1.21.1 | 1.20.1 |
| --- | --- | --- |
| Save a block entity | `saveWithFullMetadata(registries)` | `saveWithFullMetadata()` |
| Load a block entity | `loadWithComponents(tag, registries)` | `load(tag)` |
| Read and write a compressed NBT file | `NbtIo` with a `Path` and an `NbtAccounter` | `NbtIo` with a `File` |
| The game's folder | `getServerDirectory()`, a `Path` | `getServerDirectory()`, a `File` |
| Hear how a command ended | `withCallback((success, result) -> ...)` | `withCallback((context, success, result) -> ...)`, called twice per command |
| Read an item as in `/give` | `new ItemParser(registries).parse(reader)`, with components | `ItemParser.parseForItem(items, reader)`, with NBT |
| Prepare a spawned mob | `EventHooks.finalizeMobSpawn` | `ForgeEventFactory.onFinalizeSpawn`, with an extra tag |
