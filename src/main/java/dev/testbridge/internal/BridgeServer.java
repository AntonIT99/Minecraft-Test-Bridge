package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import dev.testbridge.api.TestBridge;

/**
 * The HTTP front end.
 *
 * <p>
 * Three properties of this class are the whole security story, and none of them is configurable:
 * it binds the loopback address only, it refuses to start in a production environment, and it does
 * not start at all unless a run explicitly set {@code testbridge.port}. On top of that an optional
 * token can be required, which is worth setting on a shared machine, because anything that can
 * reach this socket can run commands as the player.
 *
 * <p>
 * Requests are served one at a time. Almost every handler ends up waiting on the client thread, so
 * a thread pool would buy nothing but a harder failure mode to read.
 */
public final class BridgeServer
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");

    private final HttpServer server;
    private final int port;
    private final String token;

    private BridgeServer(HttpServer server, int port, String token)
    {
        this.server = server;
        this.port = port;
        this.token = token;
    }

    /**
     * Binds the socket and starts serving.
     */
    public static BridgeServer start(int port, String token, Map<String, HttpHandler> routes) throws IOException
    {
        // Loopback only, and not because a configuration said so. The address is spelled out as
        // IPv4 rather than taken from InetAddress.getLoopbackAddress(), which on this platform
        // returns ::1: the socket then answers http://[::1]:port and refuses http://127.0.0.1:port,
        // which looks exactly like a bridge that failed to start. Measured, not guessed.
        InetSocketAddress address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        HttpServer server = HttpServer.create(address, 8);
        BridgeServer bridge = new BridgeServer(server, port, token);
        routes.forEach((path, handler) -> server.createContext(path, bridge.wrap(path, handler)));
        server.setExecutor(Executors.newSingleThreadExecutor(namedThreads()));
        server.start();
        TestBridge.setRunning(true);
        LOGGER.info("Test Bridge listening on http://127.0.0.1:{} ({})", port, token == null ? "no token required" : "token required");
        return bridge;
    }

    public int port()
    {
        return port;
    }

    public void stop()
    {
        TestBridge.setRunning(false);
        server.stop(0);
        LOGGER.info("Test Bridge stopped");
    }

    private static ThreadFactory namedThreads()
    {
        AtomicInteger counter = new AtomicInteger();
        return task ->
        {
            Thread thread = new Thread(task, "testbridge-http-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /**
     * Adds to every route what every route needs: the peer check, the token check, exact path
     * matching, and turning any failure into a JSON answer with a status that means something.
     */
    private HttpHandler wrap(String path, HttpHandler handler)
    {
        return exchange ->
        {
            try
            {
                // Defence in depth. The socket is already loopback-bound, so this should be
                // unreachable; if it ever fires, something is forwarding traffic.
                if (!exchange.getRemoteAddress().getAddress().isLoopbackAddress())
                {
                    HttpSupport.respondError(exchange, 403, "Only loopback callers are served");
                    return;
                }
                // HttpServer matches a context as a path prefix, which would make /statexyz hit
                // /state. The bridge answers exactly what it documents.
                if (!path.equals(exchange.getRequestURI().getPath()))
                {
                    HttpSupport.respondError(exchange, 404, "No such endpoint: " + exchange.getRequestURI().getPath());
                    return;
                }
                if (!hostIsLocal(exchange))
                {
                    // A browser the developer happens to have open could be told by a web page to
                    // post here; a foreign Host header is the signature of that.
                    HttpSupport.respondError(exchange, 403, "Unexpected Host header");
                    return;
                }
                if (!tokenMatches(exchange))
                {
                    HttpSupport.respondError(exchange, 401, "Missing or wrong " + BridgeSettings.TOKEN_HEADER);
                    return;
                }
                handler.handle(exchange);
            }
            catch (BridgeException failure)
            {
                HttpSupport.respondError(exchange, failure.status(), failure.getMessage());
            }
            catch (IllegalArgumentException failure)
            {
                HttpSupport.respondError(exchange, 400, String.valueOf(failure.getMessage()));
            }
            catch (RuntimeException | IOException failure)
            {
                LOGGER.warn("Test Bridge request {} failed", path, failure);
                HttpSupport.respondError(exchange, 500, failure.getClass().getSimpleName() + ": " + failure.getMessage());
            }
            finally
            {
                exchange.close();
            }
        };
    }

    private static boolean hostIsLocal(HttpExchange exchange)
    {
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null)
            return true;
        String name = host;
        int colon = name.lastIndexOf(':');
        if (colon > 0 && name.indexOf(']') < colon)
            name = name.substring(0, colon);
        name = name.replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
        return name.equals("localhost") || name.equals("127.0.0.1") || name.equals("::1") || name.equals("0:0:0:0:0:0:0:1") || name.startsWith("127.");
    }

    private boolean tokenMatches(HttpExchange exchange)
    {
        if (token == null)
            return true;
        String presented = exchange.getRequestHeaders().getFirst(BridgeSettings.TOKEN_HEADER);
        if (presented == null)
            presented = HttpSupport.query(exchange).get("token");
        if (presented == null)
            return false;
        // Constant-time, so a wrong token cannot be found one character at a time.
        return java.security.MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @throws BridgeException
     *             when the request does not use one of the allowed methods
     */
    public static void requireMethod(HttpExchange exchange, String... allowed)
    {
        String method = exchange.getRequestMethod();
        for (String candidate : allowed)
        {
            if (candidate.equalsIgnoreCase(method))
                return;
        }
        throw new BridgeException(405, method + " is not allowed here; use " + String.join(" or ", allowed));
    }

    public static Optional<String> first(Map<String, String> parameters, String name)
    {
        String value = parameters.get(name);
        return value == null || value.isEmpty() ? Optional.empty() : Optional.of(value);
    }
}
