package dev.testbridge.api;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;

/**
 * The query parameters of one {@code POST /action} call, plus the request body.
 *
 * <p>
 * Everything arrives as text, because that is all an HTTP query string carries. The typed accessors
 * fail loudly rather than guessing: a driving script that sends {@code amount=lots} should get an
 * error, not a silent default.
 */
public final class ActionRequest
{
    private final Map<String, String> parameters;
    private final String body;

    public ActionRequest(Map<String, String> parameters, String body)
    {
        this.parameters = Map.copyOf(parameters);
        this.body = body == null ? "" : body;
    }

    public Map<String, String> parameters()
    {
        return Collections.unmodifiableMap(parameters);
    }

    /**
     * The raw request body, empty when none was sent.
     */
    public String body()
    {
        return body;
    }

    public Optional<String> parameter(String name)
    {
        return Optional.ofNullable(parameters.get(name));
    }

    /**
     * @throws IllegalArgumentException
     *             when the parameter is missing or empty
     */
    public String require(String name)
    {
        String value = parameters.get(name);
        if (value == null || value.isEmpty())
            throw new IllegalArgumentException("Missing parameter: " + name);
        return value;
    }

    public String string(String name, String fallback)
    {
        String value = parameters.get(name);
        return value == null || value.isEmpty() ? fallback : value;
    }

    /**
     * @throws IllegalArgumentException
     *             when the parameter is present but not a number
     */
    public int integer(String name, int fallback)
    {
        String value = parameters.get(name);
        if (value == null || value.isEmpty())
            return fallback;
        try
        {
            return Integer.parseInt(value.trim());
        }
        catch (NumberFormatException exception)
        {
            throw new IllegalArgumentException("Parameter " + name + " is not an integer: " + value);
        }
    }

    public double number(String name, double fallback)
    {
        String value = parameters.get(name);
        if (value == null || value.isEmpty())
            return fallback;
        try
        {
            return Double.parseDouble(value.trim());
        }
        catch (NumberFormatException exception)
        {
            throw new IllegalArgumentException("Parameter " + name + " is not a number: " + value);
        }
    }

    /**
     * {@code true}, {@code 1}, {@code yes} and {@code on} mean true; the matching negatives mean
     * false. Anything else is an error.
     */
    public boolean flag(String name, boolean fallback)
    {
        String value = parameters.get(name);
        if (value == null || value.isEmpty())
            return fallback;
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT))
        {
            case "true", "1", "yes", "on" -> true;
            case "false", "0", "no", "off" -> false;
            default -> throw new IllegalArgumentException("Parameter " + name + " is not a boolean: " + value);
        };
    }
}
