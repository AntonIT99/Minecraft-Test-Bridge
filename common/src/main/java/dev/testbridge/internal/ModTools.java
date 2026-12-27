package dev.testbridge.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import dev.testbridge.api.BridgeTool;
import dev.testbridge.api.TestBridge;
import dev.testbridge.api.ToolRequest;

/** Offers the tools of installed mods like the bridge's own. */
final class ModTools
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");

    private final boolean client;
    private final Supplier<MinecraftServer> server;
    private final long timeoutMillis;
    private final Set<String> reported = new HashSet<>();

    ModTools(boolean client, Supplier<MinecraftServer> server, long timeoutMillis)
    {
        this.client = client;
        this.server = server;
        this.timeoutMillis = timeoutMillis;
    }

    /** Read anew each time, because mods register theirs after the bridge has started. */
    List<McpTool> with(List<McpTool> own)
    {
        List<McpTool> all = new ArrayList<>(own);
        for (BridgeTool tool : TestBridge.tools().values())
        {
            if (tool.side() == BridgeTool.Side.CLIENT && !client)
                continue;
            if (own.stream().anyMatch(known -> known.name().equals(tool.name())))
            {
                if (reported.add(tool.name()))
                    LOGGER.warn("A mod's tool {} is not offered, because the bridge has one of that name", tool.name());
                continue;
            }
            all.add(new McpTool(tool.name(), title(tool.name()), tool.description(), schema(tool).toString(), tool.isReadOnly(), arguments -> run(tool, request(tool, arguments))));
        }
        return all;
    }

    private static String title(String name)
    {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1).replace('_', ' ');
    }

    static JsonObject schema(BridgeTool tool)
    {
        JsonObject properties = new JsonObject();
        JsonArray required = new JsonArray();
        for (BridgeTool.Parameter parameter : tool.parameters())
        {
            JsonObject property = new JsonObject();
            property.addProperty("type", switch (parameter.type())
            {
                case TEXT, CHOICE -> "string";
                case INTEGER -> "integer";
                case NUMBER -> "number";
                case FLAG -> "boolean";
                case POSITION, TEXTS -> "array";
            });
            switch (parameter.type())
            {
                case CHOICE -> {
                    JsonArray choices = new JsonArray();
                    parameter.choices().forEach(choices::add);
                    property.add("enum", choices);
                }
                case INTEGER -> {
                    property.addProperty("minimum", (long) parameter.min());
                    property.addProperty("maximum", (long) parameter.max());
                }
                case NUMBER -> {
                    property.addProperty("minimum", parameter.min());
                    property.addProperty("maximum", parameter.max());
                }
                case POSITION, TEXTS -> {
                    JsonObject items = new JsonObject();
                    items.addProperty("type", parameter.type() == BridgeTool.Type.POSITION ? "number" : "string");
                    property.add("items", items);
                    if (parameter.type() == BridgeTool.Type.POSITION)
                    {
                        property.addProperty("minItems", 3);
                        property.addProperty("maxItems", 3);
                    }
                }
                default -> {
                }
            }
            if (!parameter.description().isEmpty())
                property.addProperty("description", parameter.description());
            properties.add(parameter.name(), property);
            if (parameter.required())
                required.add(parameter.name());
        }
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.addProperty("additionalProperties", false);
        if (!required.isEmpty())
            schema.add("required", required);
        schema.add("properties", properties);
        return schema;
    }

    /** Checks the arguments here, so that no mod has to. */
    static ToolRequest request(BridgeTool tool, JsonObject json)
    {
        ToolArguments given = new ToolArguments(json);
        given.only(tool.parameters().stream().map(BridgeTool.Parameter::name).toArray(String[]::new));
        Map<String, Object> values = new HashMap<>();
        for (BridgeTool.Parameter parameter : tool.parameters())
        {
            String name = parameter.name();
            if (given.has(name))
                values.put(name, value(given, parameter));
            else if (parameter.required())
                throw new BridgeException(400, name + " is missing");
        }
        return new ToolRequest(values);
    }

    private static Object value(ToolArguments given, BridgeTool.Parameter parameter)
    {
        String name = parameter.name();
        return switch (parameter.type())
        {
            case TEXT -> given.string(name);
            case CHOICE -> {
                String chosen = given.string(name);
                if (!parameter.choices().contains(chosen))
                    throw ToolArguments.wrong(name, String.join(", ", parameter.choices()));
                yield chosen;
            }
            case INTEGER -> given.integer(name, (int) parameter.min(), (int) parameter.max());
            case NUMBER -> given.number(name, parameter.min(), parameter.max());
            case FLAG -> given.flag(name, false);
            case POSITION -> given.point(name);
            case TEXTS -> {
                for (JsonElement entry : given.array(name))
                    if (!entry.isJsonPrimitive())
                        throw ToolArguments.wrong(name, "an array of strings");
                yield given.strings(name);
            }
        };
    }

    private String run(BridgeTool tool, ToolRequest request)
    {
        Supplier<String> work = () -> JsonWriter.document(result ->
        {
            try
            {
                tool.handler().run(request, result);
            }
            catch (IllegalArgumentException | IllegalStateException failure)
            {
                throw new BridgeException(400, String.valueOf(failure.getMessage()), failure);
            }
            catch (BridgeException failure)
            {
                throw failure;
            }
            catch (Exception failure)
            {
                LOGGER.warn("The tool {} failed", tool.name(), failure);
                throw new BridgeException(500, tool.name() + " failed: " + failure.getClass().getSimpleName() + ": " + failure.getMessage(), failure);
            }
        });
        if (tool.side() == BridgeTool.Side.CLIENT)
            return ClientThread.call(work, timeoutMillis);
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "No server runs here. Open a single-player world, or connect to the bridge on the server");
        return GameThread.call(running, "server", work, timeoutMillis);
    }
}
