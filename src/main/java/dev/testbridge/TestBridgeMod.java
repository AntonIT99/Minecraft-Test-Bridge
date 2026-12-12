package dev.testbridge;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.util.Optional;

import dev.testbridge.api.TestBridge;
import dev.testbridge.internal.BridgeRoutes;
import dev.testbridge.internal.BridgeServer;
import dev.testbridge.internal.BridgeSettings;
import dev.testbridge.internal.BridgeTicks;
import dev.testbridge.internal.ClientTickQueue;
import dev.testbridge.internal.DemoStateSource;

/**
 * The mod entry point, and the only place that decides whether the bridge runs at all.
 *
 * <p>
 * Three gates, in order:
 * <ol>
 * <li>{@link Dist#CLIENT}, so nothing is registered on a dedicated server. On 1.21.1 the
 * {@code @Mod} annotation carries a {@code dist} attribute that stops the class being constructed
 * at all; Forge 1.20.1 has no such attribute, so the check is spelled out here. It is the same
 * gate, in the only place this version offers.</li>
 * <li>{@link FMLLoader#isProduction()}, so a jar that reached a real installation by accident opens
 * no socket. There is no property that overrides this.</li>
 * <li>{@code testbridge.port}, so even in development only a run that asks for the bridge gets it.
 * This is why a consuming project can leave the bridge in its development classpath and still have
 * exactly one driven run.</li>
 * </ol>
 */
@Mod(TestBridge.MOD_ID)
public final class TestBridgeMod
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");

    private static BridgeServer server;

    private final String version;

    public TestBridgeMod(FMLJavaModLoadingContext context)
    {
        version = context.getContainer().getModInfo().getVersion().toString();

        if (FMLEnvironment.dist != Dist.CLIENT)
            return;

        if (FMLLoader.isProduction())
        {
            LOGGER.warn("Test Bridge is a development tool and stays off in a production environment. " + "Remove it from the mods folder.");
            return;
        }

        Optional<Integer> port;
        try
        {
            port = BridgeSettings.port();
        }
        catch (IllegalStateException failure)
        {
            LOGGER.error("Test Bridge stays off: {}", failure.getMessage());
            return;
        }

        if (port.isEmpty())
        {
            LOGGER.info("Test Bridge is loaded but idle; set -D{}=<port> on a run to drive it", BridgeSettings.PORT);
            return;
        }

        IEventBus modBus = context.getModEventBus();
        int chosenPort = port.get();
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> start(chosenPort)));
        MinecraftForge.EVENT_BUS.register(BridgeTicks.class);
        MinecraftForge.EVENT_BUS.register(ClientTickQueue.class);
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> stop());
        // A crash or a kill leaves no shutdown event, and a socket still bound to a dead JVM makes
        // the next run fail for a reason nobody connects to this one.
        Runtime.getRuntime().addShutdownHook(new Thread(TestBridgeMod::stop, "testbridge-shutdown"));
    }

    private void start(int port)
    {
        applyPauseOnLostFocus();

        if (BridgeSettings.demoSource())
            DemoStateSource.register();

        try
        {
            server = BridgeServer.start(port, BridgeSettings.token().orElse(null), BridgeRoutes.routes(version));
        }
        catch (IOException failure)
        {
            // Loud, because a run that was asked to be driveable and is not would otherwise only
            // reveal itself as a connection refused on the other side.
            LOGGER.error("Test Bridge could not bind 127.0.0.1:{}: {}", port, failure.getMessage());
        }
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
    private void applyPauseOnLostFocus()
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

    private static synchronized void stop()
    {
        if (server == null)
            return;
        server.stop();
        server = null;
    }
}
