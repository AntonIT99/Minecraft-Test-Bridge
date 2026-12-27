package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;

import java.util.Locale;
import java.util.Optional;

/**
 * Everything the bridge reads from system properties, in one place.
 *
 * <p>
 * The port property is the on switch. No property, no socket: a run that does not ask for the
 * bridge gets a mod that registers one lifecycle listener and then does nothing at all.
 */
public final class BridgeSettings
{
    /** Required. Setting it is what starts the HTTP server. */
    public static final String PORT = "testbridge.port";
    /** Optional shared secret; when set, every request must carry it. */
    public static final String TOKEN = "testbridge.token";
    /** Optional: keep the vanilla pause-on-lost-focus behaviour instead of turning it off. */
    public static final String KEEP_PAUSE = "testbridge.keepPauseOnLostFocus";
    /** Optional: register the built-in demo state source, for checking the bridge itself. */
    public static final String DEMO_SOURCE = "testbridge.demoSource";
    /** Optional: how long a client-thread call may take, in milliseconds. */
    public static final String TIMEOUT = "testbridge.timeoutMillis";

    public static final String TOKEN_HEADER = "X-TestBridge-Token";

    private BridgeSettings()
    {}

    /**
     * @return the configured port, or empty when the bridge should stay off
     * @throws IllegalStateException
     *             when the property is set but not a usable port
     */
    public static Optional<Integer> port()
    {
        String value = trimmed(PORT);
        if (value == null)
            return Optional.empty();
        int port;
        try
        {
            port = Integer.parseInt(value);
        }
        catch (NumberFormatException exception)
        {
            throw new IllegalStateException(PORT + " is not a number: " + value);
        }
        // Port 0 would work technically, but then nobody knows where to knock.
        if (port < 1 || port > 65535)
            throw new IllegalStateException(PORT + " is out of range: " + port);
        return Optional.of(port);
    }

    /** Whether the request carries the token, as a header or a query parameter, if one is set. */
    static boolean allows(HttpExchange exchange)
    {
        String expected = trimmed(TOKEN);
        if (expected == null)
            return true;
        String presented = exchange.getRequestHeaders().getFirst(TOKEN_HEADER);
        return BridgeServer.secretMatches(presented != null ? presented : HttpSupport.query(exchange).get("token"), expected);
    }

    public static boolean keepPauseOnLostFocus()
    {
        return flag(KEEP_PAUSE);
    }

    public static boolean demoSource()
    {
        return flag(DEMO_SOURCE);
    }

    public static long timeoutMillis()
    {
        String value = trimmed(TIMEOUT);
        if (value == null)
            return 10_000L;
        try
        {
            return Math.max(100L, Long.parseLong(value));
        }
        catch (NumberFormatException exception)
        {
            return 10_000L;
        }
    }

    /**
     * A bare {@code -Dtestbridge.demoSource} with no value counts as on, the way a command-line
     * switch usually does.
     */
    private static boolean flag(String property)
    {
        String value = System.getProperty(property);
        if (value == null)
            return false;
        return switch (value.trim().toLowerCase(Locale.ROOT))
        {
            case "", "true", "1", "yes", "on" -> true;
            default -> false;
        };
    }

    private static String trimmed(String property)
    {
        String value = System.getProperty(property);
        if (value == null)
            return null;
        String result = value.trim();
        return result.isEmpty() ? null : result;
    }
}
