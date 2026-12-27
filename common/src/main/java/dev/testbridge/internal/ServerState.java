package dev.testbridge.internal;

import net.minecraft.server.MinecraftServer;

import dev.testbridge.api.StateBuilder;

/** What the bridge reports about the running server, integrated or dedicated. */
final class ServerState
{
    private ServerState()
    {}

    /** To be called on the server thread. */
    static void write(StateBuilder state, MinecraftServer server)
    {
        state.put("dedicated", server.isDedicatedServer());
        state.put("tick", server.getTickCount());
        state.put("players", server.getPlayerCount());
        state.array("dimensions", dimensions -> server.getAllLevels().forEach(level -> dimensions.add(level.dimension().location().toString())));
    }
}
