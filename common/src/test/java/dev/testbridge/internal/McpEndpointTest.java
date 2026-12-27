package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McpEndpointTest
{
    private static final String VERSION = "MCP-Protocol-Version";
    private static final String META = "\"_meta\":{\"io.modelcontextprotocol/protocolVersion\":\"2026-07-28\",\"io.modelcontextprotocol/clientCapabilities\":{}}";

    private BridgeServer server;

    @BeforeEach
    void start() throws IOException
    {
        McpTool echo = new McpTool("echo", "Echo", "Echoes", McpTool.NO_INPUT, true, arguments -> arguments.get("text").getAsString());
        McpTool busy = new McpTool("busy", "Busy", "Fails", McpTool.NO_INPUT, false, arguments ->
        {
            throw new BridgeException(409, "No world is loaded");
        });
        McpTool look = new McpTool("look", "Look", "Shows", McpTool.NO_INPUT, true, arguments -> new McpTool.Picture("A view", new byte[]{1, 2, 3}));
        McpEndpoint endpoint = new McpEndpoint("Test", "1", "Read this", () -> List.of(echo, busy, look));
        server = BridgeServer.start(0, "Test", exchange -> true, Map.of("/mcp", endpoint::handle));
    }

    @AfterEach
    void stop()
    {
        server.stop();
    }

    @Test
    void modernClientsNeedNoHandshake() throws Exception
    {
        JsonObject discovered = result(modern("server/discover", null, META));
        assertEquals("complete", discovered.get("resultType").getAsString());
        assertEquals("2026-07-28", discovered.getAsJsonArray("supportedVersions").get(0).getAsString());

        JsonObject listed = result(modern("tools/list", null, META));
        assertEquals(3, listed.getAsJsonArray("tools").size());
        assertTrue(listed.has("ttlMs") && listed.has("cacheScope"));

        JsonObject called = result(modern("tools/call", "echo", META + ",\"name\":\"echo\",\"arguments\":{\"text\":\"a \\\"b\\\"\"}"));
        assertEquals("a \"b\"", text(called));
        assertFalse(called.get("isError").getAsBoolean());
    }

    @Test
    void picturesFollowTheirText() throws Exception
    {
        JsonObject called = result(modern("tools/call", "look", META + ",\"name\":\"look\""));
        assertEquals("A view", text(called));
        JsonObject image = called.getAsJsonArray("content").get(1).getAsJsonObject();
        assertEquals("image", image.get("type").getAsString());
        assertEquals("image/png", image.get("mimeType").getAsString());
        assertEquals("AQID", image.get("data").getAsString());
    }

    @Test
    void legacyClientsGetTheirHandshake() throws Exception
    {
        JsonObject initialized = result(post(rpc("initialize", "\"protocolVersion\":\"2025-06-18\"")));
        assertEquals("2025-06-18", initialized.get("protocolVersion").getAsString());
        assertEquals("2025-11-25", result(post(rpc("initialize", "\"protocolVersion\":\"2024-11-05\""))).get("protocolVersion").getAsString());

        HttpResponse<String> notified = post("{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", VERSION, "2025-06-18");
        assertEquals(202, notified.statusCode());
        assertEquals("", notified.body());

        assertEquals(3, result(post(rpc("tools/list", ""), VERSION, "2025-06-18")).getAsJsonArray("tools").size());
        assertEquals("hi", text(result(post(rpc("tools/call", "\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}"), VERSION, "2025-06-18"))));
        assertTrue(result(post(rpc("ping", ""), VERSION, "2025-06-18")).entrySet().isEmpty());
    }

    @Test
    void toolFailuresReachTheAgent() throws Exception
    {
        JsonObject called = result(modern("tools/call", "busy", META + ",\"name\":\"busy\""));
        assertTrue(called.get("isError").getAsBoolean());
        assertEquals("No world is loaded", text(called));

        JsonObject mistyped = result(modern("tools/call", "echo", META + ",\"name\":\"echo\",\"arguments\":{\"text\":{}}"));
        assertTrue(mistyped.get("isError").getAsBoolean());
    }

    @Test
    void protocolErrorsCarryTheirCode() throws Exception
    {
        assertError(400, -32022, post(rpc("tools/list", ""), VERSION, "1900-01-01"));
        assertError(400, -32020, post(rpc("tools/list", META)));
        assertError(400, -32020, post(rpc("tools/list", META), VERSION, "2025-11-25"));
        assertError(400, -32020, post(rpc("tools/list", META), VERSION, "2026-07-28"));
        assertError(400, -32020, modern("tools/call", "busy", META + ",\"name\":\"echo\""));
        assertError(400, -32602, modern("tools/list", null, ""));
        assertError(404, -32601, modern("nope", null, META));
        assertError(200, -32602, modern("tools/call", "nope", META + ",\"name\":\"nope\""));
        assertError(400, -32700, post("{"));
        assertError(400, -32600, post("[]"));
    }

    @Test
    void encodedHeadersAreDecoded()
    {
        assertEquals("Hello, 世界", McpEndpoint.decodeHeader("=?base64?SGVsbG8sIOS4lueVjA==?="));
        assertEquals("plain", McpEndpoint.decodeHeader("plain"));
    }

    private static void assertError(int status, int code, HttpResponse<String> response)
    {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, JsonParser.parseString(response.body()).getAsJsonObject().getAsJsonObject("error").get("code").getAsInt(), response.body());
    }

    private static JsonObject result(HttpResponse<String> response)
    {
        assertEquals(200, response.statusCode(), response.body());
        JsonObject message = JsonParser.parseString(response.body()).getAsJsonObject();
        assertEquals(7, message.get("id").getAsInt());
        return message.getAsJsonObject("result");
    }

    private static String text(JsonObject result)
    {
        return result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
    }

    private static String rpc(String method, String params)
    {
        return "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + method + "\",\"params\":{" + params + "}}";
    }

    private HttpResponse<String> modern(String method, String name, String params) throws Exception
    {
        String body = rpc(method, params);
        return name == null ? post(body, VERSION, "2026-07-28", "Mcp-Method", method) : post(body, VERSION, "2026-07-28", "Mcp-Method", method, "Mcp-Name", name);
    }

    private HttpResponse<String> post(String body, String... headers) throws Exception
    {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.port() + "/mcp")).POST(HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0)
            request.headers(headers);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
