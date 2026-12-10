package dev.testbridge.api;

import java.util.function.Consumer;

/**
 * Collects values into one JSON array. The same lifetime rule as {@link StateBuilder} applies: the
 * builder is valid only inside the call that received it.
 */
public interface ArrayBuilder
{
    ArrayBuilder add(String value);

    ArrayBuilder add(boolean value);

    ArrayBuilder add(long value);

    /**
     * Adds a number; {@code NaN} and the infinities become {@code null}, as in {@link StateBuilder}.
     */
    ArrayBuilder add(double value);

    ArrayBuilder addNull();

    ArrayBuilder object(Consumer<StateBuilder> body);

    ArrayBuilder array(Consumer<ArrayBuilder> body);

    default ArrayBuilder addString(Object value)
    {
        return add(value == null ? null : value.toString());
    }
}
