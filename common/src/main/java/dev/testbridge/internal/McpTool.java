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
 *            answers the arguments with JSON text or a {@link Picture}; a {@link BridgeException} becomes an error the
 *            agent can read
 */
record McpTool(String name, String title, String description, String inputSchema, boolean readOnly, Function<JsonObject, Object> handler)
{
    /** Named here rather than in the client code that takes it, so a server can load this class. */
    record Picture(String text, byte[] png)
    {}

    static final String NO_INPUT = "{\"type\":\"object\",\"additionalProperties\":false}";
}
