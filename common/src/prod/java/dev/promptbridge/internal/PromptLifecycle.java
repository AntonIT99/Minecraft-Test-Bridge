package dev.promptbridge.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.SharedConstants;
import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import dev.testbridge.internal.BridgeServer;
import dev.testbridge.internal.BridgeTicks;
import dev.testbridge.internal.HttpSupport;
import dev.testbridge.internal.JsonWriter;
import dev.testbridge.internal.SceneTools;
import dev.testbridge.internal.SharedRoutes;

/**
 * Decides whether the production edition runs and what it is attached to.
 *
 * <p>
 * In a client the socket lives as long as the game, and an integrated server attaches and detaches
 * as worlds are opened and left. On a dedicated server it lives as long as the server does.
 */
public final class PromptLifecycle
{
    public static final String MOD_ID = "promptbridge";

    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static final long TIMEOUT_MILLIS = 10_000L;

    private static PromptSettings settings;
    private static String version;
    private static boolean onClient;
    // Written by the server thread, read by the HTTP thread.
    private static volatile MinecraftServer minecraftServer;
    private static BridgeServer bridge;

    private PromptLifecycle()
    {}

    /** @return whether the bridge is enabled; when it is not, nothing else needs registering */
    public static boolean configure(Path configDirectory, String modVersion, boolean client)
    {
        version = modVersion;
        onClient = client;
        try
        {
            settings = PromptSettings.load(configDirectory, System.getProperties());
        }
        catch (IOException | IllegalArgumentException failure)
        {
            LOGGER.error("PromptBridge stays off, {} is unusable: {}", PromptSettings.FILE_NAME, failure.getMessage());
            return false;
        }
        if (!settings.enabled())
            LOGGER.info("PromptBridge is off; set enabled=true in config/{} to use it", PromptSettings.FILE_NAME);
        return settings.enabled();
    }

    public static void endClientTick()
    {
        BridgeTicks.increment();
    }

    public static void serverStarted(MinecraftServer server)
    {
        minecraftServer = server;
        if (!onClient)
            start();
    }

    /** Detaches while the server still runs its tasks; a stopped one would run them on our thread. */
    public static void serverStopping()
    {
        SceneTools.serverStopping();
        minecraftServer = null;
        if (!onClient)
            stop();
    }

    public static synchronized void start()
    {
        Map<String, HttpHandler> routes = new LinkedHashMap<>();
        routes.put("/health", exchange -> health(exchange, routes));
        routes.putAll(new SharedRoutes(onClient, () -> minecraftServer, TIMEOUT_MILLIS).routes("PromptBridge", version));
        try
        {
            bridge = BridgeServer.start(settings.port(), "PromptBridge", PromptLifecycle::isAuthorized, routes);
        }
        catch (IOException failure)
        {
            LOGGER.error("PromptBridge could not bind 127.0.0.1:{}: {}", settings.port(), failure.getMessage());
        }
    }

    public static synchronized void stop()
    {
        if (bridge == null)
            return;
        bridge.stop();
        bridge = null;
    }

    private static boolean isAuthorized(HttpExchange exchange)
    {
        return BridgeServer.secretMatches(exchange.getRequestHeaders().getFirst("Authorization"), "Bearer " + settings.token());
    }

    private static void health(HttpExchange exchange, Map<String, HttpHandler> routes) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("mod", MOD_ID);
            state.put("version", version);
            state.put("minecraft", SharedConstants.getCurrentVersion().getName());
            state.array("endpoints", endpoints -> routes.keySet().forEach(endpoints::add));
        }));
    }
}
