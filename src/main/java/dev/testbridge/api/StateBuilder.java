package dev.testbridge.api;

import java.util.function.Consumer;

/**
 * Collects named values into one JSON object.
 *
 * <p>
 * Implementations write straight into the response, so a builder handed to a {@link StateSource} is
 * valid only for the duration of that call. Do not keep a reference to it.
 *
 * <p>
 * The interface carries no Minecraft types on purpose: a consuming mod can unit-test the code that
 * fills it without a game running.
 */
public interface StateBuilder
{
    /**
     * Writes a string, or JSON {@code null} when {@code value} is {@code null}.
     */
    StateBuilder put(String key, String value);

    StateBuilder put(String key, boolean value);

    StateBuilder put(String key, long value);

    /**
     * Writes a number. JSON has no spelling for {@code NaN} or an infinity, so those become
     * {@code null} rather than invalid JSON — which matters, because a wrong fog or density value
     * is exactly the kind of thing a test run is looking for.
     */
    StateBuilder put(String key, double value);

    StateBuilder putNull(String key);

    /**
     * Writes a nested object. The body is called once, immediately.
     */
    StateBuilder object(String key, Consumer<StateBuilder> body);

    /**
     * Writes a nested array. The body is called once, immediately.
     */
    StateBuilder array(String key, Consumer<ArrayBuilder> body);

    /**
     * Writes {@code value.toString()}, or JSON {@code null} when {@code value} is {@code null}.
     * Convenient for enums, {@code ResourceLocation}s and the like.
     */
    default StateBuilder putString(String key, Object value)
    {
        return put(key, value == null ? null : value.toString());
    }

    /**
     * Writes three numbers as {@code [x, y, z]}, the shape a driving script can compare directly.
     */
    default StateBuilder putVector(String key, double x, double y, double z)
    {
        return array(key, array -> array.add(x).add(y).add(z));
    }
}
