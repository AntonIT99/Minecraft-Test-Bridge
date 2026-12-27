package dev.testbridge.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.util.Optional;

/**
 * Decides whether the bridge runs, starts it and stops it. The entry point of each Minecraft
 * version only supplies what its loader spells differently: the client-side check, the production
 * check and the events.
 */
public final class BridgeLifecycle
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");

    private static BridgeServer server;

    private BridgeLifecycle()
    {}

    /**
     * The gates that are the same on every loader.
     *
     * @return the port to serve on, or empty when the bridge stays off, which has then been logged
     */
    public static Optional<Integer> requestedPort(boolean production)
    {
        if (production)
        {
            LOGGER.warn("Test Bridge is a development tool and stays off in a production environment. " + "Remove it from the mods folder.");
            return Optional.empty();
        }

        Optional<Integer> port;
        try
        {
            port = BridgeSettings.port();
        }
        catch (IllegalStateException failure)
        {
            LOGGER.error("Test Bridge stays off: {}", failure.getMessage());
            return Optional.empty();
        }

        if (port.isEmpty())
            LOGGER.info("Test Bridge is loaded but idle; set -D{}=<port> on a run to drive it", BridgeSettings.PORT);
        return port;
    }

    /** Called on the client thread, once the client is far enough along to have its options. */
    public static void start(int port, String version)
    {
        applyPauseOnLostFocus();

        if (BridgeSettings.demoSource())
            DemoStateSource.register();

        // A crash or a kill leaves no shutdown event, and a socket still bound to a dead JVM makes
        // the next run fail for a reason nobody connects to this one.
        Runtime.getRuntime().addShutdownHook(new Thread(BridgeLifecycle::stop, "testbridge-shutdown"));

        try
        {
            server = BridgeServer.start(port, "Test Bridge", BridgeSettings::allows, BridgeRoutes.routes(version));
        }
        catch (IOException failure)
        {
            // Loud, because a run that was asked to be driveable and is not would otherwise only
            // reveal itself as a connection refused on the other side.
            LOGGER.error("Test Bridge could not bind 127.0.0.1:{}: {}", port, failure.getMessage());
        }
    }

    /**
     * To be called at the end of every client tick, from inside {@code Minecraft.tick()}:
     * {@link ClientTickQueue} depends on being there.
     */
    public static void endClientTick()
    {
        BridgeTicks.increment();
        ClientTickQueue.drain();
    }

    public static synchronized void stop()
    {
        if (server == null)
            return;
        server.stop();
        server = null;
    }

    /**
     * Turns pause-on-lost-focus off for driven runs.
     *
     * <p>
     * A single-player game pauses when its window loses focus, and an agent driving the client
     * never has it focused. The client keeps draining its task queue while paused, so requests
     * still answer, but the world stops advancing: a command lands and nothing happens, which
     * reads exactly like a broken mod. Driven runs therefore turn the setting off rather than
     * leaving it as a step someone has to remember.
     */
    private static void applyPauseOnLostFocus()
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.options == null)
            return;
        if (BridgeSettings.keepPauseOnLostFocus())
        {
            LOGGER.info("Test Bridge leaves pauseOnLostFocus as it is, by request");
            return;
        }
        if (!minecraft.options.pauseOnLostFocus)
            return;
        // Changed in memory and deliberately not saved: a consuming project may point its driven
        // run at the same game directory as its normal client, and a tool has no business
        // rewriting a developer's options.txt.
        minecraft.options.pauseOnLostFocus = false;
        LOGGER.info("Test Bridge turned pauseOnLostFocus off, so a driven world keeps running " + "while the window is in the background (-D{} keeps it on)", BridgeSettings.KEEP_PAUSE);
    }
}
