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
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import dev.testbridge.api.TestBridge;

/**
 * The HTTP front end of both editions.
 *
 * <p>
 * It binds the loopback address only, and that is not configurable. Who may call is up to the
 * edition, which passes the check in: anything that can reach this socket and passes it can act in
 * the game. Whether to start at all is the edition's decision too.
 *
 * <p>
 * Requests are served one at a time. Almost every handler ends up waiting on a game thread, so a
 * thread pool would buy nothing but a harder failure mode to read.
 */
public final class BridgeServer
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");

    private final HttpServer server;
    private final int port;
    private final String name;
    private final Predicate<HttpExchange> authorized;

    private BridgeServer(HttpServer server, String name, Predicate<HttpExchange> authorized)
    {
        this.server = server;
        // Asked rather than remembered, because port 0 lets the system pick one.
        this.port = server.getAddress().getPort();
        this.name = name;
        this.authorized = authorized;
    }

    /**
     * Binds the socket and starts serving.
     *
     * @param name
     *            the edition, for the log
     * @param authorized
     *            whether a request may be served
     */
    public static BridgeServer start(int port, String name, Predicate<HttpExchange> authorized, Map<String, HttpHandler> routes) throws IOException
    {
        // Loopback only, and not because a configuration said so. The address is spelled out as
        // IPv4 rather than taken from InetAddress.getLoopbackAddress(), which on this platform
        // returns ::1: the socket then answers http://[::1]:port and refuses http://127.0.0.1:port,
        // which looks exactly like a bridge that failed to start. Measured, not guessed.
        InetSocketAddress address = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
        HttpServer server = HttpServer.create(address, 8);
        BridgeServer bridge = new BridgeServer(server, name, authorized);
        routes.forEach((path, handler) -> server.createContext(path, bridge.wrap(path, handler)));
        server.setExecutor(Executors.newSingleThreadExecutor(namedThreads()));
        server.start();
        TestBridge.setRunning(true);
        LOGGER.info("{} listening on http://127.0.0.1:{}", name, bridge.port);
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
        LOGGER.info("{} stopped", name);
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
                if (!hostIsLocal(exchange.getRequestHeaders().getFirst("Host")))
                {
                    // A browser the developer happens to have open could be told by a web page to
                    // post here; a foreign Host header is the signature of that.
                    HttpSupport.respondError(exchange, 403, "Unexpected Host header");
                    return;
                }
                if (!originIsLocal(exchange.getRequestHeaders().getFirst("Origin")))
                {
                    // The other signature: a page posting straight to 127.0.0.1 has a local Host,
                    // but the browser names the page it came from.
                    HttpSupport.respondError(exchange, 403, "Unexpected Origin header");
                    return;
                }
                if (!authorized.test(exchange))
                {
                    HttpSupport.respondError(exchange, 401, "Missing or wrong token");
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
                LOGGER.warn("{} request {} failed", name, path, failure);
                HttpSupport.respondError(exchange, 500, failure.getClass().getSimpleName() + ": " + failure.getMessage());
            }
            finally
            {
                exchange.close();
            }
        };
    }

    /** Only browsers send an origin, so callers without one are fine. */
    static boolean originIsLocal(String origin)
    {
        if (origin == null)
            return true;
        int scheme = origin.indexOf("://");
        return scheme > 0 && hostIsLocal(origin.substring(scheme + 3));
    }

    static boolean hostIsLocal(String host)
    {
        if (host == null)
            return true;
        String name = host;
        int colon = name.lastIndexOf(':');
        if (colon > 0 && name.indexOf(']') < colon)
            name = name.substring(0, colon);
        name = name.replace("[", "").replace("]", "").toLowerCase(Locale.ROOT);
        // Whole names only: a prefix match on "127." would let 127.example.com through.
        return name.equals("localhost") || name.equals("127.0.0.1") || name.equals("::1") || name.equals("0:0:0:0:0:0:0:1");
    }

    /** Compares in constant time, so a secret cannot be found one character at a time. */
    public static boolean secretMatches(String presented, String expected)
    {
        return presented != null && MessageDigest.isEqual(presented.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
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
