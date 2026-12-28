# PromptBridge roadmap

Each step lands on every supported Minecraft version, and in Test Bridge too, because the shared
code is where it goes.

1. **MCP endpoint. Done.** The bridge speaks the Model Context Protocol, so Claude and other agents
   see typed tools. Only tools that work on that side are offered.
2. **Build, inspect, undo. Done.** Read a region, place blocks and shapes, run commands and get their
   output. Edits run through a queue spread over ticks, with progress, cancel, limits and undo.
3. **See the result. Done.** Pictures from any point near the player, and what a human builder has:
   free patterns, copies that are turned or mirrored, paintings, item frames and other decorations.
4. **Entities and squads. Done.** Groups of mobs in formation, equipped as wanted, that carry out
   orders such as move, hold and attack by themselves.
5. **Extension API. Done.** Other mods register tools of their own, and vehicles for squads and
   scenes. Creatures of other mods work without it.
6. **Scenes. Done.** Camera paths, actors and cues on a timeline that can be saved and replayed. On
   a dedicated server only the actors and cues; the camera there needs step 8.
7. **Keep and record. Done.** Builds as files for any world, snapshots that put a place back, and
   scenes recorded as video. The video has no sound yet.
8. **Both sides together.** A client and a dedicated server that both have the mod cooperate, with
   permissions deciding who may do what.
9. **A client for the agent.** On a server or LAN world, the agent starts a client of its own for a
   long task, so the player's view stays theirs. It asks first, and asks on which computer. It needs a
   second Minecraft account (one account cannot be in a world twice), a game folder and a port of its
   own, and on another computer a way to start the game there and an SSH tunnel to the bridge, which
   stays loopback only. Building alone does not need this where the server or LAN host has the mod;
   seeing the result does.
10. **More versions**, 26 and later.
