package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import net.minecraft.server.MinecraftServer;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import dev.testbridge.api.ActionRequest;
import dev.testbridge.api.BridgeAction;
import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.TestBridge;

/**
 * The endpoints both editions have. Whatever is safe in a real game belongs here rather than in
 * the development edition's {@code BridgeRoutes}.
 *
 * <p>
 * This class is loaded on dedicated servers. {@link ClientThread} and {@link VanillaState} name
 * client classes, so they may only be reached when {@link #client} is set.
 */
public final class SharedRoutes
{
    private final boolean client;
    private final Supplier<MinecraftServer> server;
    private final long timeoutMillis;

    /**
     * @param client
     *            whether this process is a client
     * @param server
     *            gives the server running in this process, or {@code null} while there is none
     */
    public SharedRoutes(boolean client, Supplier<MinecraftServer> server, long timeoutMillis)
    {
        this.client = client;
        this.server = server;
        this.timeoutMillis = timeoutMillis;
    }

    public Map<String, HttpHandler> routes()
    {
        Map<String, HttpHandler> routes = new LinkedHashMap<>();
        routes.put("/capabilities", this::capabilities);
        routes.put("/state", this::state);
        routes.put("/sources", this::sources);
        routes.put("/action", this::action);
        return routes;
    }

    /** What can be reached right now: it changes as a client opens and leaves worlds. */
    private void capabilities(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        MinecraftServer running = server.get();
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("client", client);
            state.put("server", running == null ? "none" : running.isDedicatedServer() ? "dedicated" : "integrated");
        }));
    }

    private void state(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        Map<String, String> parameters = HttpSupport.query(exchange);
        Set<String> wanted = BridgeServer.first(parameters, "sources")
            .map(value -> Arrays.stream(value.split(",")).map(name -> name.trim().toLowerCase(Locale.ROOT)).filter(name -> !name.isEmpty()).collect(Collectors.toSet())).orElse(null);
        boolean includeVanilla = !"false".equalsIgnoreCase(parameters.getOrDefault("vanilla", "true"));

        // Read before the client's part, never from inside it: the client thread must not wait for
        // the server thread, which may itself be waiting for the client.
        String serverState = includeVanilla ? serverState() : null;
        String body = client
            ? ClientThread.call(() -> JsonWriter.document(state -> writeState(state, serverState, includeVanilla, wanted)), timeoutMillis)
            : JsonWriter.document(state -> writeState(state, serverState, includeVanilla, wanted));
        HttpSupport.respond(exchange, 200, body);
    }

    private String serverState()
    {
        MinecraftServer running = server.get();
        return running == null ? null : GameThread.call(running, "server", () -> JsonWriter.document(state -> ServerState.write(state, running)), timeoutMillis);
    }

    private void writeState(StateBuilder state, String serverState, boolean includeVanilla, Set<String> wanted)
    {
        state.put("ok", true);
        if (includeVanilla)
            ((JsonWriter) state).raw("server", serverState);
        if (client)
        {
            state.put("tick", BridgeTicks.count());
            VanillaState.write(state, includeVanilla, wanted);
        }
        else if (includeVanilla)
        {
            state.putNull("client");
            state.putNull("world");
            state.putNull("player");
        }
    }

    private void sources(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "GET");
        HttpSupport.respond(exchange, 200, JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.array("stateSources", array -> TestBridge.stateSourceNames().forEach(array::add));
            state.array("actions", array -> TestBridge.actionNames().forEach(array::add));
        }));
    }

    private void action(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        Map<String, String> parameters = HttpSupport.query(exchange);
        String name = BridgeServer.first(parameters, "name").orElseThrow(() -> new BridgeException(400, "No action given; send ?name=..."));
        BridgeAction action = TestBridge.action(name);
        if (action == null)
            throw new BridgeException(404, "No action named " + name + "; GET /sources lists them");
        // The API promises an action the client thread, and a dedicated server has none.
        if (!client)
            throw new BridgeException(409, "Actions need a client, and this is a dedicated server");

        ActionRequest request = new ActionRequest(parameters, HttpSupport.body(exchange));
        String body = ClientThread.call(() -> JsonWriter.document(state ->
        {
            state.put("ok", true);
            state.put("action", name);
            state.object("result", result ->
            {
                try
                {
                    action.run(request, result);
                }
                catch (IllegalArgumentException failure)
                {
                    throw new BridgeException(400, String.valueOf(failure.getMessage()), failure);
                }
                catch (Exception failure)
                {
                    throw new BridgeException(500, failure.getClass().getSimpleName() + ": " + failure.getMessage(), failure);
                }
            });
        }), timeoutMillis);
        HttpSupport.respond(exchange, 200, body);
    }
}
