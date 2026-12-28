package dev.testbridge.internal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import net.minecraft.nbt.CompoundTag;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * A folder of saved areas: {@code <name>.nbt}, and next to each a small {@code <name>.json} that says
 * what it is, so that a list does not have to unpack them all. The latter may be missing, for a file
 * that came from elsewhere.
 */
record SavedFiles(Path folder, String kind)
{
    private static final String NBT = ".nbt";
    private static final String ABOUT = ".json";

    /** It becomes a file name, so nothing else may be in it. */
    static String name(ToolArguments arguments, String key)
    {
        String name = arguments.string(key);
        if (!name.matches("[a-z0-9_-]{1,64}"))
            throw ToolArguments.wrong(key, "up to 64 of a-z, 0-9, _ and -");
        return name;
    }

    /** To be asked before the work of reading an area. */
    void requireFree(String name, boolean replace)
    {
        if (!replace && Files.exists(folder.resolve(name + NBT)))
            throw new BridgeException(409, "There is a " + kind + " named " + name + " already. Choose another name, or set replace if it is to be lost");
    }

    void write(String name, CompoundTag tag, JsonObject about)
    {
        // Moved into place, so that a crash halfway does not cost the one it replaces.
        Path unfinished = folder.resolve(name + ".tmp");
        try
        {
            Files.createDirectories(folder);
            ServerVersion.writeNbt(tag, unfinished);
            Files.move(unfinished, folder.resolve(name + NBT), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(folder.resolve(name + ABOUT), about.toString());
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not save the " + kind + " " + name + ": " + failure.getMessage(), failure);
        }
    }

    CompoundTag read(String name)
    {
        Path file = folder.resolve(name + NBT);
        if (!Files.exists(file))
            throw new BridgeException(404, "No " + kind + " named " + name);
        try
        {
            return ServerVersion.readNbt(file);
        }
        catch (IOException | RuntimeException failure)
        {
            throw new BridgeException(500, "Could not read " + file + ": " + failure.getMessage(), failure);
        }
    }

    JsonObject about(String name)
    {
        Path file = folder.resolve(name + ABOUT);
        try
        {
            return Files.exists(file) ? JsonParser.parseString(Files.readString(file)).getAsJsonObject() : new JsonObject();
        }
        catch (IOException | JsonParseException | IllegalStateException failure)
        {
            return new JsonObject();
        }
    }

    List<String> names()
    {
        if (!Files.isDirectory(folder))
            return List.of();
        try (Stream<Path> files = Files.list(folder))
        {
            return new ArrayList<>(files.map(file -> file.getFileName().toString()).filter(file -> file.endsWith(NBT)).map(file -> file.substring(0, file.length() - NBT.length())).sorted().toList());
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not read " + folder + ": " + failure.getMessage(), failure);
        }
    }

    void delete(String name)
    {
        try
        {
            if (!Files.deleteIfExists(folder.resolve(name + NBT)))
                throw new BridgeException(404, "No " + kind + " named " + name);
            Files.deleteIfExists(folder.resolve(name + ABOUT));
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not delete the " + kind + " " + name + ": " + failure.getMessage(), failure);
        }
    }
}
