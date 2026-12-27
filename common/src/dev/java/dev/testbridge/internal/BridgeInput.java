package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;

import java.io.IOException;

import dev.testbridge.api.ActionRequest;
import dev.testbridge.api.StateBuilder;

/** Dispatches in-game actions without depending on the focused window or native input injection. */
final class BridgeInput
{
    private BridgeInput()
    {}

    static void handle(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        ActionRequest request = new ActionRequest(HttpSupport.query(exchange), "");
        String action = request.require("action");
        String body = ClientThread.call(() -> JsonWriter.document(state ->
        {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player == null || minecraft.gameMode == null)
                throw new BridgeException(409, "Load a world before interacting with the client");

            state.put("ok", true);
            state.put("action", action);
            switch (action)
            {
                case "use_block" -> useBlock(minecraft, state);
                case "click" -> click(minecraft, request, state);
                default -> throw new IllegalArgumentException("Unknown input action: " + action);
            }
            state.put("tick", BridgeTicks.count());
        }), BridgeSettings.timeoutMillis());
        HttpSupport.respond(exchange, 200, body);
    }

    private static void useBlock(Minecraft minecraft, StateBuilder state)
    {
        if (minecraft.screen != null)
            throw new BridgeException(409, "Close the screen before using a block");
        if (!(minecraft.hitResult instanceof BlockHitResult block) || block.getType() != HitResult.Type.BLOCK)
            throw new BridgeException(409, "The crosshair is not aimed at a block in reach");

        // useItemOn sends the normal interaction packet, so server permissions and reach still apply.
        state.put("handled", minecraft.gameMode.useItemOn(minecraft.player, InteractionHand.MAIN_HAND, block).consumesAction());
        state.putVector("block", block.getBlockPos().getX(), block.getBlockPos().getY(), block.getBlockPos().getZ());
    }

    private static void click(Minecraft minecraft, ActionRequest request, StateBuilder state)
    {
        String expected = request.require("screen");
        if (!(minecraft.screen instanceof AbstractContainerScreen<?> screen) || !screen.getClass().getName().equals(expected))
            throw new BridgeException(409, "The expected container screen is no longer open");

        double x = request.number("x", Double.NaN);
        double y = request.number("y", Double.NaN);
        int button = request.integer("button", 0);
        if (!Double.isFinite(x) || !Double.isFinite(y) || x < 0 || y < 0 || x >= screen.width || y >= screen.height || button < 0 || button > 2)
            throw new IllegalArgumentException("Expected GUI coordinates inside the screen and button 0, 1 or 2");

        boolean handled = screen.mouseClicked(x, y, button);
        if (minecraft.screen == screen)
            screen.mouseReleased(x, y, button);
        state.put("handled", handled);
    }
}
