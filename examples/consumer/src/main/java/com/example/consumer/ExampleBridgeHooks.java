package com.example.consumer;

import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.TestBridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * The only class in this mod that mentions the bridge. Entered behind the presence check in
 * {@link ExampleConsumerMod}, so a run without the bridge never loads it.
 *
 * <p>
 * What a real mod would report here is whatever its own code decided, especially values the
 * rendering actually applied: the fog start and end a water renderer used this frame, the air a
 * diving mechanic thinks the player has. Those turn "it looks wrong" into a number a test compares.
 */
final class ExampleBridgeHooks
{
    /** Stands in for a value a real mod's own code produced during the last frame. */
    private static volatile double lastAppliedFogEnd = Double.NaN;

    private ExampleBridgeHooks()
    {
    }

    static void register()
    {
        TestBridge.registerStateSource("bridgeexample", ExampleBridgeHooks::writeState);

        // An action for something no chat command can express. A real mod might force its renderer
        // to recompute, or set an internal value a test needs at an exact number.
        TestBridge.registerAction("bridgeexample.set_fog_end", (request, result) ->
        {
            lastAppliedFogEnd = request.number("value", 0);
            result.put("fogEnd", lastAppliedFogEnd);
        });
    }

    private static void writeState(StateBuilder state)
    {
        // On the client thread, so reading the player straight out of Minecraft is safe here.
        LocalPlayer player = Minecraft.getInstance().player;
        state.put("ready", true);
        state.object("fog", fog -> fog.put("lastAppliedEnd", lastAppliedFogEnd));
        if (player == null)
        {
            state.putNull("breath");
            return;
        }
        state.object("breath", breath ->
        {
            breath.put("air", player.getAirSupply());
            breath.put("maxAir", player.getMaxAirSupply());
            breath.put("underWater", player.isUnderWater());
        });
    }
}
