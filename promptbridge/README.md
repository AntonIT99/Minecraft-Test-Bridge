# PromptBridge

The production edition of [Test Bridge](../README.md): it lets an AI agent work inside a real
Minecraft game, on the client, the server, or both. The goal is to build, stage battles and
cinematic scenes, and assist while playing.

**Status: foundation.** An agent can connect and read state, and call actions other mods register.
It cannot change the world by itself yet. The [roadmap](../docs/promptbridge-roadmap.md) has the
plan.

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
3. Send requests to `http://127.0.0.1:9880` with the header `Authorization: Bearer <token>`.

A client and a dedicated server on the same machine need different `port` values.

| Endpoint | What it does |
| --- | --- |
| `GET /health` | Mod and Minecraft version, and the endpoints |
| `GET /capabilities` | `client`: whether there is a client. `server`: `none`, `integrated` or `dedicated`. |
| `GET /state` | Client, world and player as in Test Bridge, plus `server`. A missing side is `null`. |
| `GET /sources`, `POST /action` | As in Test Bridge. Sources and actions run on the client thread, so a dedicated server has neither yet. |

## Safety

- **Off by default**, and a config file that cannot be understood keeps it off.
- **The token is mandatory.** Anyone who has it can use the bridge, so keep the file private.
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
