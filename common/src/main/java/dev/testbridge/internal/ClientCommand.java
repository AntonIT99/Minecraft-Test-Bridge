package dev.testbridge.internal;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;

/** Sends commands as the player. Names client classes, so a dedicated server must not reach it. */
final class ClientCommand
{
    private ClientCommand()
    {}

    /**
     * It goes through {@code player.connection.sendCommand(String)}. There is no command method on
     * {@code LocalPlayer} in 1.20.1 or 1.21.1, and typing into the chat screen from outside the game
     * does not work — both were measured before this project existed, which is half the reason it
     * exists.
     *
     * @return the client tick it was sent in
     */
    static long send(String command, long timeoutMillis)
    {
        return ClientThread.call(() ->
        {
            LocalPlayer player = Minecraft.getInstance().player;
            if (player == null)
                throw new BridgeException(409, "No player; load a world first");
            ClientPacketListener connection = player.connection;
            if (connection == null)
                throw new BridgeException(409, "The player has no server connection");
            connection.sendCommand(command);
            return BridgeTicks.count();
        }, timeoutMillis);
    }
}
