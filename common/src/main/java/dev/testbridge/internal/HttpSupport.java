package dev.testbridge.internal;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Request and response plumbing: query parsing, body reading, JSON answers.
 */
public final class HttpSupport
{
    /** A driving script sends a command, not a file. Anything larger is a mistake or an attack. */
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private HttpSupport()
    {}

    public static Map<String, String> query(HttpExchange exchange)
    {
        Map<String, String> parameters = new LinkedHashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty())
            return parameters;
        for (String pair : raw.split("&"))
        {
            if (pair.isEmpty())
                continue;
            int separator = pair.indexOf('=');
            String name = separator < 0 ? pair : pair.substring(0, separator);
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            parameters.put(decode(name), decode(value));
        }
        return parameters;
    }

    private static String decode(String value)
    {
        // '+' means a space in a query string, which URLDecoder already handles.
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    public static String body(HttpExchange exchange) throws IOException
    {
        return body(exchange, MAX_BODY_BYTES);
    }

    static String body(HttpExchange exchange, int limit) throws IOException
    {
        try (InputStream input = exchange.getRequestBody())
        {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit)
                throw new BridgeException(413, "Request body larger than " + limit + " bytes");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public static void respond(HttpExchange exchange, int status, String json) throws IOException
    {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (var output = exchange.getResponseBody())
        {
            output.write(bytes);
        }
    }

    public static void respondError(HttpExchange exchange, int status, String message) throws IOException
    {
        respond(exchange, status, JsonWriter.document(state ->
        {
            state.put("ok", false);
            state.put("error", message);
        }));
    }
}
