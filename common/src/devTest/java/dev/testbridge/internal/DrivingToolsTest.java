package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DrivingToolsTest
{
    private final List<McpTool> tools = new DrivingTools(() -> null, 100L).tools();

    @Test
    void everyToolIsNamedOnceAndExplained()
    {
        Set<String> names = new HashSet<>();
        for (McpTool tool : tools)
        {
            assertTrue(names.add(tool.name()), tool.name());
            assertTrue(tool.name().matches("[a-z_]+"), tool.name());
            assertTrue(!tool.title().isBlank() && !tool.description().isBlank(), tool.name());
            assertEquals("object", JsonParser.parseString(tool.inputSchema()).getAsJsonObject().get("type").getAsString());
        }
    }

    @Test
    void onlyLookingIsReadOnly()
    {
        assertEquals(List.of("ui_state"), tools.stream().filter(McpTool::readOnly).map(McpTool::name).toList());
    }

    /** A click that names no snapshot could land on whatever has taken the button's place. */
    @Test
    void anInputToAScreenNamesWhatItIsBasedOn()
    {
        for (String name : List.of("ui_click", "ui_hover", "ui_scroll", "ui_close"))
            assertTrue(refusal(name, "{}").contains("snapshot"), name);
    }

    @Test
    void refusesArgumentsBeforeTheGameIsTouched()
    {
        assertTrue(refusal("wait_ticks", "{\"ticks\":100000}").contains("1200"));
        assertTrue(refusal("mouse_button", "{\"button\":\"middle\",\"down\":true}").contains("left"));
        assertTrue(refusal("interact_entity", "{\"entity\":\"minecraft:pig\"}").contains("world"));
    }

    @Test
    void aPictureNameCannotLeaveItsFolder()
    {
        assertEquals("inventory.png", BridgeRoutes.pictureName("inventory"));
        assertEquals("inventory.PNG", BridgeRoutes.pictureName("inventory.PNG"));
        assertThrows(BridgeException.class, () -> BridgeRoutes.pictureName("../inventory"));
    }

    private String refusal(String name, String arguments)
    {
        McpTool tool = tools.stream().filter(candidate -> candidate.name().equals(name)).findFirst().orElseThrow();
        JsonObject parsed = JsonParser.parseString(arguments).getAsJsonObject();
        return assertThrows(BridgeException.class, () -> tool.handler().apply(parsed)).getMessage();
    }
}
