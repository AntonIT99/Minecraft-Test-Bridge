package dev.testbridge.internal;

import java.util.function.Consumer;

import dev.testbridge.api.ArrayBuilder;
import dev.testbridge.api.StateBuilder;

/**
 * A JSON writer small enough to need no dependency: the JDK ships the HTTP server, and this file is
 * the only other thing the bridge would otherwise pull in a library for.
 *
 * <p>
 * One instance writes one document into one buffer. It implements both builder interfaces of the
 * public API; the nesting state is a cursor into the buffer, not a tree, so nothing is retained
 * after {@link #finish()}.
 */
public final class JsonWriter implements StateBuilder, ArrayBuilder
{
    private final StringBuilder out = new StringBuilder(512);
    /** Whether the container currently being written is still empty, per nesting level. */
    private final boolean[] empty = new boolean[64];
    private int depth;

    private JsonWriter()
    {}

    /**
     * Starts a document whose root is an object, and runs {@code body} against it.
     */
    public static String document(Consumer<StateBuilder> body)
    {
        JsonWriter writer = new JsonWriter();
        writer.out.append('{');
        writer.empty[0] = true;
        body.accept(writer);
        return writer.finish();
    }

    private String finish()
    {
        out.append('}');
        return out.toString();
    }

    // -- object members -------------------------------------------------------------------------

    @Override
    public StateBuilder put(String key, String value)
    {
        key(key);
        string(value);
        return this;
    }

    @Override
    public StateBuilder put(String key, boolean value)
    {
        key(key);
        out.append(value);
        return this;
    }

    @Override
    public StateBuilder put(String key, long value)
    {
        key(key);
        out.append(value);
        return this;
    }

    @Override
    public StateBuilder put(String key, double value)
    {
        key(key);
        number(value);
        return this;
    }

    @Override
    public StateBuilder putNull(String key)
    {
        key(key);
        out.append("null");
        return this;
    }

    @Override
    public StateBuilder object(String key, Consumer<StateBuilder> body)
    {
        key(key);
        open('{');
        body.accept(this);
        close('}');
        return this;
    }

    @Override
    public StateBuilder array(String key, Consumer<ArrayBuilder> body)
    {
        key(key);
        open('[');
        body.accept(this);
        close(']');
        return this;
    }

    /**
     * Writes an already-serialised JSON document as the value of {@code key}. The caller is
     * responsible for it being valid JSON; the bridge uses it to fold a nested response in.
     */
    public JsonWriter raw(String key, String rawJson)
    {
        key(key);
        out.append(rawJson == null || rawJson.isEmpty() ? "null" : rawJson);
        return this;
    }

    // -- array elements -------------------------------------------------------------------------

    @Override
    public ArrayBuilder add(String value)
    {
        element();
        string(value);
        return this;
    }

    @Override
    public ArrayBuilder add(boolean value)
    {
        element();
        out.append(value);
        return this;
    }

    @Override
    public ArrayBuilder add(long value)
    {
        element();
        out.append(value);
        return this;
    }

    @Override
    public ArrayBuilder add(double value)
    {
        element();
        number(value);
        return this;
    }

    @Override
    public ArrayBuilder addNull()
    {
        element();
        out.append("null");
        return this;
    }

    @Override
    public ArrayBuilder object(Consumer<StateBuilder> body)
    {
        element();
        open('{');
        body.accept(this);
        close('}');
        return this;
    }

    @Override
    public ArrayBuilder array(Consumer<ArrayBuilder> body)
    {
        element();
        open('[');
        body.accept(this);
        close(']');
        return this;
    }

    // -- mechanics ------------------------------------------------------------------------------

    private void key(String key)
    {
        separate();
        string(key == null ? "null" : key);
        out.append(':');
    }

    private void element()
    {
        separate();
    }

    private void separate()
    {
        if (empty[depth])
            empty[depth] = false;
        else
            out.append(',');
    }

    private void open(char bracket)
    {
        if (depth + 1 >= empty.length)
            throw new IllegalStateException("JSON nesting too deep");
        out.append(bracket);
        depth++;
        empty[depth] = true;
    }

    private void close(char bracket)
    {
        out.append(bracket);
        depth--;
    }

    private void number(double value)
    {
        // JSON cannot spell NaN or an infinity. Emitting null keeps the document parseable and
        // still tells the caller the value was not a number, which is the interesting case.
        if (Double.isNaN(value) || Double.isInfinite(value))
            out.append("null");
        else if (value == Math.rint(value) && Math.abs(value) < 1e15)
            out.append((long) value);
        else
            out.append(value);
    }

    private void string(String value)
    {
        if (value == null)
        {
            out.append("null");
            return;
        }
        out.append('"');
        for (int index = 0; index < value.length(); index++)
        {
            char character = value.charAt(index);
            switch (character)
            {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    // Escape the C0 controls, and U+2028/U+2029 as well: those are legal JSON but
                    // break a JavaScript consumer that eval()s the document.
                    if (character < 0x20 || character == '\u2028' || character == '\u2029')
                        out.append(String.format("\\u%04x", (int) character));
                    else
                        out.append(character);
                }
            }
        }
        out.append('"');
    }
}
