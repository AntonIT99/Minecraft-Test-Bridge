package dev.testbridge.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.storage.LevelResource;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Supplier;

/**
 * The tools that keep parts of the world: builds, to be placed again in any world, and snapshots, to
 * put a place back as it was.
 */
final class SavedAreaTools
{
    private static final int MAX_BUILD = 500_000;
    /** A battlefield of 250 by 250 blocks, 64 high. */
    private static final int MAX_SNAPSHOT = 4_000_000;
    private static final long READ_TIMEOUT_MILLIS = 60_000;

    private static final String NAME = "\"name\":{\"type\":\"string\",\"description\":\"a-z, 0-9, _ and -.\"}";
    private static final String BOX = """
        "from":{"type":"array","items":{"type":"integer"},"minItems":3,"maxItems":3,"description":"One corner, [x, y, z]."},\
        "to":{"type":"array","items":{"type":"integer"},"minItems":3,"maxItems":3,"description":"The opposite corner, included."},\
        "description":{"type":"string","description":"What it is, for later."},\
        "replace":{"type":"boolean","description":"Overwrite one of the same name. Default: false."},\
        "dimension":{"type":"string","description":"Default: minecraft:overworld."}""";
    private static final String NAMED_SCHEMA = "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"name\"],\"properties\":{" + NAME + "}}";

    private final Supplier<MinecraftServer> server;
    private final BuildTools build;

    SavedAreaTools(Supplier<MinecraftServer> server, BuildTools build)
    {
        this.server = server;
        this.build = build;
    }

    List<McpTool> tools()
    {
        return List.of(new McpTool("save_build", "Save a build",
            "Keeps a building, with what is in its chests and its paintings and other decorations, so that place_blocks can put it anywhere in any world with the shape build. Up to 500000 blocks. "
                + "Choose the box tightly, without the ground.",
            "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"name\",\"from\",\"to\"],\"properties\":{" + NAME + "," + BOX + "}}", false,
            arguments -> saveBuild(new ToolArguments(arguments))),
            new McpTool("get_builds", "List the builds", "Lists the saved builds with their size, x by y by z.", McpTool.NO_INPUT, true, arguments -> list(builds(running()), "builds")),
            new McpTool("delete_build", "Delete a build", "Deletes a saved build for good. What was placed of it stays.", NAMED_SCHEMA, false,
                arguments -> delete(builds(running()), new ToolArguments(arguments))),
            new McpTool("save_snapshot", "Save a snapshot",
                "Remembers a place as it is now, to put it back with restore_snapshot: before a battle, before commands, which undo_edit does not cover, or before anything else that may do damage. "
                    + "Up to 4000000 blocks and 256 wide. It is kept with the world.",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"name\",\"from\",\"to\"],\"properties\":{" + NAME
                    + ",\"entities\":{\"enum\":[\"decorations\",\"all\"],\"description\":\"decorations: paintings, item frames, armor stands and displays. all: also animals, villagers, vehicles and dropped items. Default: decorations.\"},"
                    + BOX + "}}",
                false, arguments -> saveSnapshot(new ToolArguments(arguments))),
            new McpTool("restore_snapshot", "Restore a snapshot",
                "Puts a place back as it was when the snapshot was taken, including what was built there since. If it was taken with entities=all, creatures that died return, and everything that came since goes, except players. "
                    + "It is an edit: get_edits has its progress, and undo_edit takes it back. The snapshot stays.",
                NAMED_SCHEMA, false, arguments -> restore(new ToolArguments(arguments))),
            new McpTool("get_snapshots", "List the snapshots", "Lists the snapshots of this world.", McpTool.NO_INPUT, true, arguments -> list(snapshots(running()), "snapshots")),
            new McpTool("delete_snapshot", "Delete a snapshot", "Deletes a snapshot for good.", NAMED_SCHEMA, false, arguments -> delete(snapshots(running()), new ToolArguments(arguments))));
    }

    private MinecraftServer running()
    {
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "No server runs here. Open a single-player world, or connect to the bridge on the server");
        return running;
    }

    /** For all worlds of this game. */
    private static SavedFiles builds(MinecraftServer running)
    {
        return new SavedFiles(ServerVersion.directory(running).resolve("promptbridge").resolve("builds"), "build");
    }

    private static SavedFiles snapshots(MinecraftServer running)
    {
        return new SavedFiles(running.getWorldPath(LevelResource.ROOT).resolve("promptbridge").resolve("snapshots").normalize(), "snapshot");
    }

    private String saveBuild(ToolArguments arguments)
    {
        MinecraftServer running = running();
        SavedFiles files = builds(running);
        String name = SavedFiles.name(arguments, "name");
        files.requireFree(name, arguments.flag("replace", false));
        Shape box = box(arguments, MAX_BUILD);
        SavedArea area = read(running, BuildTools.level(running, arguments), box, false);
        if (area.solidBlocks() == 0)
            throw new BridgeException(400, "There is only air");
        JsonObject about = about(arguments, area);
        files.write(name, area.toStructure(corner(box)), about);
        return answer("saved", name, about);
    }

    private String saveSnapshot(ToolArguments arguments)
    {
        MinecraftServer running = running();
        SavedFiles files = snapshots(running);
        String name = SavedFiles.name(arguments, "name");
        files.requireFree(name, arguments.flag("replace", false));
        boolean all = switch (arguments.string("entities", "decorations"))
        {
            case "decorations" -> false;
            case "all" -> true;
            default -> throw ToolArguments.wrong("entities", "decorations or all");
        };
        Shape box = box(arguments, MAX_SNAPSHOT);
        ServerLevel level = BuildTools.level(running, arguments);
        SavedArea area = read(running, level, box, all);
        String dimension = level.dimension().location().toString();
        CompoundTag file = area.toSnapshot();
        file.putIntArray("corner", corner(box));
        file.putBoolean("allEntities", all);
        file.putString("dimension", dimension);
        JsonObject about = about(arguments, area);
        JsonArray from = new JsonArray();
        for (int value : corner(box))
            from.add(value);
        about.add("from", from);
        about.addProperty("dimension", dimension);
        about.addProperty("entities", all ? "all" : "decorations");
        files.write(name, file, about);
        return answer("saved", name, about);
    }

    private String restore(ToolArguments arguments)
    {
        MinecraftServer running = running();
        CompoundTag file = snapshots(running).read(SavedFiles.name(arguments, "name"));
        if (NbtUtils.getDataVersion(file, 0) != gameVersion())
            throw new BridgeException(409, "This snapshot was taken in another version of Minecraft");
        SavedArea area = SavedArea.fromSnapshot(file);
        JsonObject place = new JsonObject();
        place.addProperty("dimension", file.getString("dimension"));
        int[] corner = file.getIntArray("corner");
        BlockEdit.Part part = area.part(corner, true, Mirror.NONE, Rotation.NONE, null, true);
        return build.start(running, BuildTools.level(running, new ToolArguments(place)), List.of(part), false, List.of(), area.box(corner), file.getBoolean("allEntities"), area.unknown);
    }

    /** For the shape {@code build} of place_blocks. */
    static SavedArea loadBuild(MinecraftServer running, String name)
    {
        CompoundTag file = builds(running).read(name);
        int version = NbtUtils.getDataVersion(file, 500);
        if (version > gameVersion())
            throw new BridgeException(409, "The build " + name + " was saved in a newer version of Minecraft, which this one cannot read");
        if (version < gameVersion())
            file = DataFixTypes.STRUCTURE.updateToCurrentVersion(running.getFixerUpper(), file, version);
        return SavedArea.fromStructure(file, MAX_BUILD);
    }

    private static int gameVersion()
    {
        return SharedConstants.getCurrentVersion().getDataVersion().getVersion();
    }

    private SavedArea read(MinecraftServer running, ServerLevel level, Shape box, boolean allEntities)
    {
        SavedArea.Reader reader = new SavedArea.Reader(running, level, box, allEntities);
        build.run(reader, READ_TIMEOUT_MILLIS);
        return reader.area;
    }

    private static Shape box(ToolArguments arguments, int limit)
    {
        Shape box = Shape.box(arguments.position("from"), arguments.position("to"));
        BuildTools.checkSize(box, limit);
        BuildTools.checkChunks(box);
        return box;
    }

    private static int[] corner(Shape box)
    {
        return new int[]{box.minX(), box.minY(), box.minZ()};
    }

    private static JsonObject about(ToolArguments arguments, SavedArea area)
    {
        JsonObject about = new JsonObject();
        if (arguments.has("description"))
            about.addProperty("description", arguments.string("description"));
        about.addProperty("size", area.width + "x" + area.height + "x" + area.depth);
        about.addProperty("blocks", area.solidBlocks());
        about.addProperty("entityCount", area.entityCount());
        about.addProperty("savedAt", LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString());
        return about;
    }

    private static String answer(String what, String name, JsonObject about)
    {
        JsonObject answer = new JsonObject();
        answer.addProperty(what, name);
        about.entrySet().forEach(entry -> answer.add(entry.getKey(), entry.getValue()));
        return answer.toString();
    }

    private static String list(SavedFiles files, String key)
    {
        JsonArray list = new JsonArray();
        for (String name : files.names())
        {
            JsonObject entry = new JsonObject();
            entry.addProperty("name", name);
            files.about(name).entrySet().forEach(about -> entry.add(about.getKey(), about.getValue()));
            list.add(entry);
        }
        JsonObject answer = new JsonObject();
        answer.add(key, list);
        return answer.toString();
    }

    private static String delete(SavedFiles files, ToolArguments arguments)
    {
        String name = SavedFiles.name(arguments, "name");
        files.delete(name);
        return JsonWriter.document(answer -> answer.put("deleted", name));
    }
}
