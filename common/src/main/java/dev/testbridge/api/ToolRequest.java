package dev.testbridge.api;

import java.util.List;
import java.util.Map;

/**
 * The arguments of one call of a {@link BridgeTool}.
 *
 * <p>
 * The bridge has checked them by then: a required one is there, a number is within its range, and
 * nothing is there that the tool did not declare. The accessors without a fallback are for required
 * ones and throw an {@link IllegalArgumentException} for one that is missing.
 */
public final class ToolRequest
{
    private final Map<String, Object> values;

    /**
     * For the bridge, and for unit tests of a mod's tools.
     *
     * @param values
     *            a {@code String}, {@code Number}, {@code Boolean}, {@code double[]} of three or
     *            {@code List} of strings by parameter name
     */
    public ToolRequest(Map<String, ?> values)
    {
        this.values = Map.copyOf(values);
    }

    public boolean has(String name)
    {
        return values.containsKey(name);
    }

    public String string(String name)
    {
        return get(name, String.class);
    }

    public String string(String name, String fallback)
    {
        return has(name) ? string(name) : fallback;
    }

    public int integer(String name)
    {
        return get(name, Number.class).intValue();
    }

    public int integer(String name, int fallback)
    {
        return has(name) ? integer(name) : fallback;
    }

    public double number(String name)
    {
        return get(name, Number.class).doubleValue();
    }

    public double number(String name, double fallback)
    {
        return has(name) ? number(name) : fallback;
    }

    public boolean flag(String name, boolean fallback)
    {
        return has(name) ? get(name, Boolean.class) : fallback;
    }

    /**
     * @return x, y and z
     */
    public double[] position(String name)
    {
        return get(name, double[].class).clone();
    }

    /**
     * @return the strings, empty when none were given
     */
    public List<String> strings(String name)
    {
        return has(name) ? ((List<?>) get(name, List.class)).stream().map(String::valueOf).toList() : List.of();
    }

    private <T> T get(String name, Class<T> type)
    {
        Object value = values.get(name);
        if (value == null)
            throw new IllegalArgumentException(name + " is missing");
        if (!type.isInstance(value))
            throw new IllegalArgumentException(name + " is not a " + type.getSimpleName());
        return type.cast(value);
    }
}
