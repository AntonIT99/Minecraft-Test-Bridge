package dev.testbridge.internal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import dev.testbridge.api.ArrayBuilder;
import dev.testbridge.api.StateBuilder;

/**
 * The Model Context Protocol over its Streamable HTTP transport, so an agent sees typed tools
 * instead of having to be taught the endpoints.
 *
 * <p>
 * Two generations of the protocol are spoken. Since 2026-07-28 every request stands alone and
 * carries its version; before, a client opened with {@code initialize}. The older one is served
 * without a session, which it allows, so nothing is remembered between requests in either case.
 *
 * <p>
 * Requests are read with Gson because Minecraft brings it, on a client and on a server; it is not a
 * dependency of ours.
 */
final class McpEndpoint
{
    static final String MODERN_VERSION = "2026-07-28";
    /** Newest first. Older ones demand request batching. */
    static final List<String> LEGACY_VERSIONS = List.of("2025-11-25", "2025-06-18");

    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");
    private static final String META = "io.modelcontextprotocol/";
    private static final String BASE64_PREFIX = "=?base64?";
    private static final String BASE64_SUFFIX = "?=";
    /** The tools only change with the installed mods, but a restart should not leave old ones cached for long. */
    private static final long CACHE_MILLIS = 60_000L;

    /** A building's worth of patterns and positions. */
    private static final int MAX_BODY_BYTES = 1024 * 1024;

    private static final int PARSE_ERROR = -32700;
    private static final int INVALID_REQUEST = -32600;
    private static final int METHOD_NOT_FOUND = -32601;
    private static final int INVALID_PARAMS = -32602;
    private static final int INTERNAL_ERROR = -32603;
    private static final int HEADER_MISMATCH = -32020;
    private static final int UNSUPPORTED_VERSION = -32022;

    private final String name;
    private final String version;
    private final String instructions;
    private final Supplier<List<McpTool>> tools;

    McpEndpoint(String name, String version, String instructions, Supplier<List<McpTool>> tools)
    {
        this.name = name;
        this.version = version;
        this.instructions = instructions;
        this.tools = tools;
    }

    void handle(HttpExchange exchange) throws IOException
    {
        BridgeServer.requireMethod(exchange, "POST");
        String id = "null";
        try
        {
            JsonObject message = parse(HttpSupport.body(exchange, MAX_BODY_BYTES));
            String method = string(message, "method");
            if (!message.has("id") && method != null)
            {
                // A notification. None of them needs anything done here.
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            id = id(message);
            if (method == null)
                throw new RpcException(400, INVALID_REQUEST, "No method given");
            JsonObject params = object(message, "params");

            if (method.equals("initialize"))
            {
                reply(exchange, id, false, initialize(params));
                return;
            }
            boolean modern = isModern(exchange, method, params);
            Consumer<StateBuilder> result = switch (method)
            {
                case "tools/list" -> this::listTools;
                case "tools/call" -> callTool(params);
                case "server/discover" -> modern ? this::discover : null;
                case "ping" -> modern ? null : empty ->
                {
                };
                default -> null;
            };
            if (result == null)
                throw new RpcException(modern ? 404 : 200, METHOD_NOT_FOUND, "Method not found: " + method);
            reply(exchange, id, modern, result);
        }
        catch (RpcException failure)
        {
            String failedId = id;
            HttpSupport.respond(exchange, failure.status, JsonWriter.document(response ->
            {
                response.put("jsonrpc", "2.0");
                ((JsonWriter) response).raw("id", failedId);
                response.object("error", error ->
                {
                    error.put("code", failure.code);
                    error.put("message", failure.getMessage());
                    if (failure.requestedVersion != null)
                        error.object("data", data ->
                        {
                            data.array("supported", McpEndpoint::writeVersions);
                            data.put("requested", failure.requestedVersion);
                        });
                });
            }));
        }
    }

    // -- which protocol ---------------------------------------------------------------------------

    /**
     * Checks the version a request declares, and for the modern protocol what else it must carry.
     *
     * @return whether to answer in the modern protocol
     */
    private static boolean isModern(HttpExchange exchange, String method, JsonObject params)
    {
        String header = header(exchange, "MCP-Protocol-Version");
        JsonObject meta = object(params, "_meta");
        String declared = string(meta, META + "protocolVersion");
        if (header == null)
            throw new RpcException(400, HEADER_MISMATCH, "The MCP-Protocol-Version header is missing");
        if (declared != null && !declared.equals(header))
            throw new RpcException(400, HEADER_MISMATCH, "MCP-Protocol-Version header '" + header + "' does not match body value '" + declared + "'");
        if (LEGACY_VERSIONS.contains(header))
            return false;
        if (!header.equals(MODERN_VERSION))
            throw new RpcException(header);

        if (declared == null || !meta.has(META + "clientCapabilities"))
            throw new RpcException(400, INVALID_PARAMS, "_meta must hold " + META + "protocolVersion and " + META + "clientCapabilities");
        requireHeader(exchange, "Mcp-Method", method);
        if (method.equals("tools/call"))
            requireHeader(exchange, "Mcp-Name", string(params, "name"));
        return true;
    }

    private static void requireHeader(HttpExchange exchange, String name, String expected)
    {
        String value = header(exchange, name);
        if (value == null)
            throw new RpcException(400, HEADER_MISMATCH, "The " + name + " header is missing");
        if (!decodeHeader(value).equals(expected))
            throw new RpcException(400, HEADER_MISMATCH, name + " header value '" + value + "' does not match body value '" + expected + "'");
    }

    /** Values a header cannot hold as they are arrive as {@code =?base64?...?=}. */
    static String decodeHeader(String value)
    {
        if (!value.startsWith(BASE64_PREFIX) || !value.endsWith(BASE64_SUFFIX) || value.length() < BASE64_PREFIX.length() + BASE64_SUFFIX.length())
            return value;
        try
        {
            byte[] decoded = Base64.getDecoder().decode(value.substring(BASE64_PREFIX.length(), value.length() - BASE64_SUFFIX.length()));
            return new String(decoded, StandardCharsets.UTF_8);
        }
        catch (IllegalArgumentException malformed)
        {
            throw new RpcException(400, HEADER_MISMATCH, "Not valid Base64 in a header: " + value);
        }
    }

    private static String header(HttpExchange exchange, String name)
    {
        String value = exchange.getRequestHeaders().getFirst(name);
        return value == null ? null : value.trim();
    }

    // -- methods ----------------------------------------------------------------------------------

    private Consumer<StateBuilder> initialize(JsonObject params)
    {
        String requested = string(params, "protocolVersion");
        return result ->
        {
            result.put("protocolVersion", LEGACY_VERSIONS.contains(requested) ? requested : LEGACY_VERSIONS.get(0));
            writeCapabilities(result);
            result.object("serverInfo", this::writeIdentity);
            result.put("instructions", instructions);
        };
    }

    private void discover(StateBuilder result)
    {
        result.array("supportedVersions", McpEndpoint::writeVersions);
        writeCapabilities(result);
        result.put("instructions", instructions);
        writeCaching(result);
    }

    private void listTools(StateBuilder result)
    {
        result.array("tools", list -> tools.get().forEach(tool -> list.object(entry ->
        {
            entry.put("name", tool.name());
            entry.put("title", tool.title());
            entry.put("description", tool.description());
            ((JsonWriter) entry).raw("inputSchema", tool.inputSchema());
            entry.object("annotations", hints -> hints.put("readOnlyHint", tool.readOnly()));
        })));
        writeCaching(result);
    }

    private Consumer<StateBuilder> callTool(JsonObject params)
    {
        String wanted = string(params, "name");
        McpTool tool = tools.get().stream().filter(candidate -> candidate.name().equals(wanted)).findFirst().orElseThrow(() -> new RpcException(200, INVALID_PARAMS, "Unknown tool: " + wanted));
        JsonObject arguments = object(params, "arguments");

        Object text;
        boolean failed = false;
        try
        {
            text = tool.handler().apply(arguments);
        }
        catch (BridgeException | IllegalArgumentException failure)
        {
            // Part of the result rather than a protocol error, because that is what an agent gets
            // to read and can act on.
            text = String.valueOf(failure.getMessage());
            failed = true;
        }
        catch (ClassCastException | IllegalStateException | UnsupportedOperationException failure)
        {
            // How Gson reports a value of another type than the one asked for.
            text = "An argument has the wrong type; the tool's input schema has the right ones";
            failed = true;
        }
        catch (RuntimeException failure)
        {
            LOGGER.warn("MCP tool {} failed", tool.name(), failure);
            throw new RpcException(200, INTERNAL_ERROR, failure.getClass().getSimpleName() + ": " + failure.getMessage());
        }

        McpTool.Picture picture = text instanceof McpTool.Picture taken ? taken : null;
        String answer = picture == null ? String.valueOf(text) : picture.text();
        boolean isError = failed;
        return result ->
        {
            result.array("content", content ->
            {
                content.object(part ->
                {
                    part.put("type", "text");
                    part.put("text", answer);
                });
                if (picture != null)
                    content.object(part ->
                    {
                        part.put("type", "image");
                        part.put("data", Base64.getEncoder().encodeToString(picture.png()));
                        part.put("mimeType", "image/png");
                    });
            });
            result.put("isError", isError);
        };
    }

    // -- answers ----------------------------------------------------------------------------------

    private void reply(HttpExchange exchange, String id, boolean modern, Consumer<StateBuilder> body) throws IOException
    {
        HttpSupport.respond(exchange, 200, JsonWriter.document(response ->
        {
            response.put("jsonrpc", "2.0");
            ((JsonWriter) response).raw("id", id);
            response.object("result", result ->
            {
                body.accept(result);
                if (modern)
                {
                    result.put("resultType", "complete");
                    result.object("_meta", meta -> meta.object(META + "serverInfo", this::writeIdentity));
                }
            });
        }));
    }

    private void writeIdentity(StateBuilder identity)
    {
        identity.put("name", name);
        identity.put("version", version);
    }

    private static void writeCapabilities(StateBuilder result)
    {
        result.object("capabilities", capabilities -> capabilities.object("tools", tools ->
        {
        }));
    }

    private static void writeCaching(StateBuilder result)
    {
        result.put("ttlMs", CACHE_MILLIS);
        result.put("cacheScope", "private");
    }

    private static void writeVersions(ArrayBuilder versions)
    {
        versions.add(MODERN_VERSION);
        LEGACY_VERSIONS.forEach(versions::add);
    }

    // -- reading ----------------------------------------------------------------------------------

    private static JsonObject parse(String body)
    {
        JsonElement parsed;
        try
        {
            parsed = JsonParser.parseString(body);
        }
        catch (JsonParseException malformed)
        {
            throw new RpcException(400, PARSE_ERROR, "The body is not valid JSON");
        }
        if (!parsed.isJsonObject())
            throw new RpcException(400, INVALID_REQUEST, "The body must be one JSON-RPC message");
        return parsed.getAsJsonObject();
    }

    /** The request id as JSON, to be echoed exactly as it came. */
    private static String id(JsonObject message)
    {
        JsonElement id = message.get("id");
        if (id == null || !id.isJsonPrimitive() || id.getAsJsonPrimitive().isBoolean())
            throw new RpcException(400, INVALID_REQUEST, "The id must be a string or a number");
        return id.toString();
    }

    private static String string(JsonObject object, String key)
    {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : null;
    }

    private static JsonObject object(JsonObject parent, String key)
    {
        JsonElement value = parent.get(key);
        if (value == null || value.isJsonNull())
            return new JsonObject();
        if (!value.isJsonObject())
            throw new RpcException(400, INVALID_PARAMS, key + " must be an object");
        return value.getAsJsonObject();
    }

    /** A JSON-RPC error with the HTTP status it travels under. */
    private static final class RpcException extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        private final int status;
        private final int code;
        private final String requestedVersion;

        RpcException(int status, int code, String message)
        {
            super(message);
            this.status = status;
            this.code = code;
            this.requestedVersion = null;
        }

        RpcException(String requestedVersion)
        {
            super("Unsupported protocol version");
            this.status = 400;
            this.code = UNSUPPORTED_VERSION;
            this.requestedVersion = requestedVersion;
        }
    }
}
