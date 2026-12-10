package dev.testbridge.internal;

import net.minecraft.client.Minecraft;

import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.TestBridge;

/**
 * A state source and an action that belong to no mod, registered only when a run passes
 * {@code -Dtestbridge.demoSource}.
 *
 * <p>
 * It exists so the extension API can be exercised without a consuming mod in the run: the smoke
 * test reads {@code sources.demo} and calls {@code POST /action?name=demo.echo}, and both paths are
 * the same ones Subnautica or Flan's will use. It is also the shortest worked example of the API,
 * which is why it is written as if it were in a consuming mod rather than inside the bridge.
 */
public final class DemoStateSource
{
    private DemoStateSource()
    {}

    public static void register()
    {
        TestBridge.registerStateSource("demo", DemoStateSource::writeState);
        TestBridge.registerAction("demo.echo", (request, result) ->
        {
            result.put("echo", request.string("text", ""));
            result.put("onClientThread", Minecraft.getInstance().isSameThread());
        });
    }

    private static void writeState(StateBuilder state)
    {
        Minecraft minecraft = Minecraft.getInstance();
        state.put("note", "Registered through the public API, exactly as a consuming mod would.");
        // Proving the threading contract is part of what this demo is for: a consuming mod may
        // read the player straight out of Minecraft because this call is on the client thread.
        state.put("onClientThread", minecraft.isSameThread());
        state.put("hasLevel", minecraft.level != null);
        state.put("hasPlayer", minecraft.player != null);
        state.array("numberShapes", array ->
        {
            // The two JSON edge cases a renderer actually produces, so a script sees them once
            // here rather than discovering them mid-investigation.
            array.add(Double.NaN);
            array.add(Double.POSITIVE_INFINITY);
            array.add(1.5);
        });
    }
}
