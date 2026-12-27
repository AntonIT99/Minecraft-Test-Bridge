package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import dev.testbridge.api.BridgeTool;
import dev.testbridge.api.TestBridge;
import dev.testbridge.api.ToolRequest;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModToolsTest
{
    private static final BridgeTool STORM = BridgeTool.onServer("example_storm", "Starts a storm").position("center", "Where").required().integer("minutes", "How long", 1, 60)
        .choice("kind", "Which", "sand", "snow").flag("loud", "Whether to thunder").texts("spare", "Whom to spare").run((request, result) -> result.put("minutes", request.integer("minutes", 5)));

    @AfterEach
    void clear()
    {
        TestBridge.removeTool("example_storm");
        TestBridge.removeTool("get_state");
        TestBridge.removeTool("example_view");
    }

    @Test
    void describesItsParameters()
    {
        JsonObject schema = ModTools.schema(STORM);
        assertEquals("[\"center\"]", schema.getAsJsonArray("required").toString());
        JsonObject properties = schema.getAsJsonObject("properties");
        assertEquals("{\"type\":\"integer\",\"minimum\":1,\"maximum\":60,\"description\":\"How long\"}", properties.get("minutes").toString());
        assertEquals("[\"sand\",\"snow\"]", properties.getAsJsonObject("kind").get("enum").toString());
        assertEquals(3, properties.getAsJsonObject("center").get("minItems").getAsInt());
    }

    @Test
    void readsTypedArguments()
    {
        ToolRequest request = request("{\"center\":[1,2.5,-3],\"minutes\":7,\"loud\":true,\"spare\":[\"a\",\"b\"]}");
        assertArrayEquals(new double[]{1, 2.5, -3}, request.position("center"));
        assertEquals(7, request.integer("minutes"));
        assertTrue(request.flag("loud", false));
        assertEquals(List.of("a", "b"), request.strings("spare"));
        assertEquals("sand", request.string("kind", "sand"));
        assertThrows(IllegalArgumentException.class, () -> request.string("kind"));
    }

    @Test
    void refusesWhatTheToolDidNotDeclare()
    {
        assertTrue(refusal("{}").contains("center"));
        assertTrue(refusal("{\"center\":[1,2]}").contains("center"));
        assertTrue(refusal("{\"center\":[1,2,3],\"minutes\":61}").contains("60"));
        assertTrue(refusal("{\"center\":[1,2,3],\"kind\":\"rain\"}").contains("snow"));
        assertTrue(refusal("{\"center\":[1,2,3],\"minuets\":6}").contains("minuets"));
    }

    @Test
    void refusesToolsAnAgentCouldNotUse()
    {
        assertThrows(IllegalArgumentException.class, () -> BridgeTool.onServer("example.storm", "Starts a storm"));
        assertThrows(IllegalArgumentException.class, () -> BridgeTool.onServer("example_storm", " "));
        assertThrows(IllegalStateException.class, () -> BridgeTool.onServer("example_storm", "Starts a storm").required());
        TestBridge.registerTool(STORM);
        assertThrows(IllegalArgumentException.class, () -> TestBridge.registerTool(STORM));
    }

    @Test
    void offersOnlyWhatCanWorkHere()
    {
        McpTool own = new McpTool("get_state", "State", "Reads", McpTool.NO_INPUT, true, arguments -> "");
        TestBridge.registerTool(STORM);
        TestBridge.registerTool(BridgeTool.onServer("get_state", "Hides the bridge's own").run((request, result) ->
        {
        }));
        TestBridge.registerTool(BridgeTool.onClient("example_view", "Looks").readOnly().run((request, result) ->
        {
        }));
        ModTools onServer = new ModTools(false, () -> null, 100);
        assertEquals(List.of("get_state", "example_storm"), onServer.with(List.of(own)).stream().map(McpTool::name).toList());
        assertEquals("Reads", onServer.with(List.of(own)).get(0).description());
        assertFalse(onServer.with(List.of(own)).get(1).readOnly());
        assertEquals(3, new ModTools(true, () -> null, 100).with(List.of(own)).size());
    }

    private static ToolRequest request(String json)
    {
        return ModTools.request(STORM, JsonParser.parseString(json).getAsJsonObject());
    }

    private static String refusal(String json)
    {
        return assertThrows(BridgeException.class, () -> request(json)).getMessage();
    }
}
