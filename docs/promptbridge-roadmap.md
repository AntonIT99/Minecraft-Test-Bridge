# PromptBridge roadmap

Each step lands on every supported Minecraft version, and in Test Bridge too, because the shared
code is where it goes.

1. **MCP endpoint. Done.** The bridge speaks the Model Context Protocol, so Claude and other agents
   see typed tools. Only tools that work on that side are offered.
2. **Build, inspect, undo. Done.** Read a region, place blocks and shapes, run commands and get their
   output. Edits run through a queue spread over ticks, with progress, cancel, limits and undo.
3. **See the result.** Screenshots and a movable camera on the client.
4. **Entities and squads.** Spawn, equip and group entities; give orders such as move, hold and
   attack that the mod carries out by itself.
5. **Extension API.** Other mods register their own tools: vehicles, factions, creatures.
6. **Scenes.** Camera paths, actors and cues on a timeline that can be saved and replayed.
7. **Both sides together.** A client and a dedicated server that both have the mod cooperate, with
   permissions deciding who may do what.
8. **More versions**, 26 and later.
