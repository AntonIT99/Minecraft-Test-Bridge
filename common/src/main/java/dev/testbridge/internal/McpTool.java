package dev.testbridge.internal;

import com.google.gson.JsonObject;

import java.util.function.Function;

/**
 * One tool an agent can call over MCP.
 *
 * @param inputSchema
 *            the arguments, as a JSON Schema document
 * @param readOnly
 *            whether it leaves the game as it was, which lets a client skip asking the user
 * @param handler
 *            answers the arguments with JSON text; a {@link BridgeException} becomes an error the
 *            agent can read
 */
record McpTool(String name, String title, String description, String inputSchema, boolean readOnly, Function<JsonObject, String> handler)
{
    static final String NO_INPUT = "{\"type\":\"object\",\"additionalProperties\":false}";
}
