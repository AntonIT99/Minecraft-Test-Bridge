package dev.testbridge.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** Reads tool arguments, naming the one that is wrong so an agent can correct it. */
record ToolArguments(JsonObject json)
{
    /** Minecraft's own horizontal limit; it also keeps the sums on coordinates inside an int. */
    private static final int MAX_COORDINATE = 30_000_000;

    /** For documents that are saved: a misspelt key would otherwise show only when it is played. */
    void only(String... keys)
    {
        for (String key : json.keySet())
            if (!List.of(keys).contains(key))
                throw new BridgeException(400, "Nothing here is called " + key + "; possible are " + String.join(", ", keys));
    }

    boolean has(String key)
    {
        return json.has(key) && !json.get(key).isJsonNull();
    }

    String string(String key)
    {
        JsonElement value = required(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString())
            throw wrong(key, "a string");
        return value.getAsString();
    }

    String string(String key, String fallback)
    {
        return has(key) ? string(key) : fallback;
    }

    boolean flag(String key, boolean fallback)
    {
        if (!has(key))
            return fallback;
        JsonElement value = json.get(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw wrong(key, "true or false");
        return value.getAsBoolean();
    }

    int integer(String key, int min, int max)
    {
        int value = integer(required(key), key);
        if (value < min || value > max)
            throw wrong(key, "between " + min + " and " + max);
        return value;
    }

    double number(String key, double min, double max)
    {
        JsonElement value = required(key);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !(value.getAsDouble() >= min && value.getAsDouble() <= max))
            throw wrong(key, "a number between " + min + " and " + max);
        return value.getAsDouble();
    }

    int[] position(String key)
    {
        return integers(required(key), key, 3);
    }

    double[] point(String key)
    {
        JsonArray array = array(key);
        double[] point = new double[3];
        if (array.size() != 3)
            throw wrong(key, "three numbers in an array");
        for (int index = 0; index < 3; index++)
        {
            JsonElement value = array.get(index);
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !(Math.abs(value.getAsDouble()) <= MAX_COORDINATE))
                throw wrong(key, "three numbers in an array");
            point[index] = value.getAsDouble();
        }
        return point;
    }

    int[] integers(String key, int length)
    {
        return integers(required(key), key, length);
    }

    List<int[]> positions(String key)
    {
        List<int[]> positions = new ArrayList<>();
        for (JsonElement entry : array(key))
            positions.add(integers(entry, key, 3));
        return positions;
    }

    List<String> strings(String key)
    {
        List<String> strings = new ArrayList<>();
        for (JsonElement entry : array(key))
        {
            if (!entry.isJsonPrimitive())
                throw wrong(key, "an array of strings");
            strings.add(entry.getAsString());
        }
        return strings;
    }

    List<ToolArguments> objects(String key)
    {
        List<ToolArguments> objects = new ArrayList<>();
        for (JsonElement entry : array(key))
        {
            if (!entry.isJsonObject())
                throw wrong(key, "an array of objects");
            objects.add(new ToolArguments(entry.getAsJsonObject()));
        }
        return objects;
    }

    JsonObject object(String key)
    {
        JsonElement value = required(key);
        if (!value.isJsonObject())
            throw wrong(key, "an object");
        return value.getAsJsonObject();
    }

    JsonArray array(String key)
    {
        JsonElement value = required(key);
        if (!value.isJsonArray())
            throw wrong(key, "an array");
        return value.getAsJsonArray();
    }

    private JsonElement required(String key)
    {
        if (!has(key))
            throw new BridgeException(400, key + " is missing");
        return json.get(key);
    }

    private static int[] integers(JsonElement value, String key, int length)
    {
        if (!value.isJsonArray() || value.getAsJsonArray().size() != length)
            throw wrong(key, length + " whole numbers in an array");
        int[] numbers = new int[length];
        for (int index = 0; index < length; index++)
        {
            numbers[index] = integer(value.getAsJsonArray().get(index), key);
            if (Math.abs((long) numbers[index]) > MAX_COORDINATE)
                throw wrong(key, "within " + MAX_COORDINATE + " blocks of the origin");
        }
        return numbers;
    }

    private static int integer(JsonElement value, String key)
    {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || value.getAsDouble() != Math.rint(value.getAsDouble()) || Math.abs(value.getAsDouble()) > Integer.MAX_VALUE)
            throw wrong(key, "whole numbers");
        return (int) value.getAsDouble();
    }

    static BridgeException wrong(String key, String expected)
    {
        return new BridgeException(400, key + " must be " + expected);
    }
}
