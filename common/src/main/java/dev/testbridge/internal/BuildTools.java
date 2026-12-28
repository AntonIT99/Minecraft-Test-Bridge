package dev.testbridge.internal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * The tools that read and change blocks. They need a server in this process, so in a client they
 * work in single-player worlds.
 */
final class BuildTools
{
    private static final int MAX_READ = 32_768;
    private static final int MAX_CELLS = 1_000_000;
    private static final int MAX_SIDE = 1024;
    private static final int MAX_EDITS = 50;
    /** Around 20 bytes each, so some 60 MB at worst. */
    private static final long MAX_REMEMBERED_BLOCKS = 3_000_000;
    private static final long READ_TIMEOUT_MILLIS = 30_000;
    /** How long a call waits for its edit; one that takes longer is reported as running. */
    private static final long EDIT_WAIT_MILLIS = 8_000;

    private static final String POSITION = "{\"type\":\"array\",\"items\":{\"type\":\"integer\"},\"minItems\":3,\"maxItems\":3,\"description\":\"%s\"}";
    private static final String DIMENSION = "\"dimension\":{\"type\":\"string\",\"description\":\"Default: minecraft:overworld. get_state has the player's.\"}";

    private static final String READ_SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["from","to"],"properties":{\
        "from":%s,"to":%s,\
        "counts_only":{"type":"boolean","description":"Only count the blocks, which allows 1000000 of them instead of 32768."},%s}}""".formatted(POSITION.formatted("One corner, [x, y, z]."),
        POSITION.formatted("The opposite corner, included."), DIMENSION);

    private static final String SURFACE_SCHEMA = """
        {"type":"object","additionalProperties":false,"required":["from","to"],"properties":{\
        "from":{"type":"array","items":{"type":"integer"},"minItems":2,"maxItems":2,"description":"One corner, [x, z]."},\
        "to":{"type":"array","items":{"type":"integer"},"minItems":2,"maxItems":2,"description":"The opposite corner, included."},%s}}""".formatted(DIMENSION);

    private static final String PLACE_SCHEMA = """
        {"type":"object","additionalProperties":false,"properties":{\
        "origin":%s,\
        "shapes":{"type":"array","description":"Placed in order; later ones overwrite earlier ones.","items":{\
        "type":"object","additionalProperties":false,"required":["shape"],"properties":{\
        "shape":{"enum":["box","sphere","cylinder","line","blocks","pattern","copy","build"],"description":"box: from, to. sphere: center, radius. cylinder: upright, center (of its bottom layer), radius, height. line: from, to. blocks: positions. pattern: from (lowest, north-west corner), palette, layers. copy: from and to of what is there, and target, the lowest, north-west corner of the copy; decorations come along. build: name, one of get_builds, and target likewise."},\
        "block":{"type":"string","description":"As in /setblock: minecraft:oak_stairs[facing=east,half=top], optionally followed by {nbt}. minecraft:air clears. Not used by pattern."},\
        "name":{"type":"string","description":"For build."},\
        "from":%s,"to":%s,"center":%s,"target":%s,\
        "rotate":{"enum":[0,90,180,270],"description":"For pattern, copy and build: degrees clockwise, seen from above. Stairs, doors and the like turn too."},\
        "mirror":{"enum":["x","z"],"description":"For pattern, copy and build: x swaps east and west, z swaps north and south. Happens before rotate."},\
        "copy_air":{"type":"boolean","description":"For copy and build: also copy air, clearing what is there. Default: false."},\
        "repeat":{"type":"object","additionalProperties":false,"required":["times","step"],"properties":{"times":{"type":"integer","minimum":1,"maximum":256},"step":%s},"description":"Places the shape this many times, each step further: a row of windows, a flight of stairs."},\
        "radius":{"type":"integer","minimum":0,"maximum":128},\
        "height":{"type":"integer","minimum":1},\
        "fill":{"enum":["solid","hollow","walls"],"description":"For box, sphere and cylinder. hollow: only the outer skin; what is inside stays. walls: only the sides. Default: solid."},\
        "positions":{"type":"array","items":{"type":"array","items":{"type":"integer"},"minItems":3,"maxItems":3}},\
        "palette":{"type":"object","additionalProperties":{"type":"string"},"description":"One character to a block each. A space leaves what is there."},\
        "layers":{"type":"array","items":{"type":"array","items":{"type":"string"}},"description":"Bottom to top. Each layer is a list of rows from north to south (z up), each row a string from west to east (x up)."},\
        "only_replace":{"type":"array","items":{"type":"string"},"description":"Only overwrite these blocks, such as minecraft:air."}}}},\
        "entities":{"type":"array","description":"Placed after the blocks, and undone with them.","items":{"type":"object","additionalProperties":false,"required":["entity","position"],"properties":{\
        "entity":{"type":"string","description":"minecraft:painting, minecraft:item_frame, minecraft:armor_stand, minecraft:block_display, minecraft:cat, ..."},\
        "position":{"type":"array","items":{"type":"number"},"minItems":3,"maxItems":3,"description":"For paintings and item frames the block they are in, in front of the wall. Otherwise exact; x.5 is the middle of a block."},\
        "facing":{"enum":["north","south","west","east","up","down"],"description":"Where it looks: away from the wall."},\
        "item":{"type":"string","description":"For item frames: the item in it."},\
        "nbt":{"type":"string","description":"More data as in /summon, such as {variant:\\"minecraft:kebab\\"} for a painting."}}}},\
        "remove_decorations":{"type":"object","additionalProperties":false,"required":["from","to"],"properties":{"from":%s,"to":%s},"description":"First removes the paintings, item frames, armor stands and displays in this box. Do this before rebuilding a wall they hang on."},\
        "connect":{"type":"boolean","description":"Join fences, walls, panes and stairs with their neighbours. Default: true. Set false to keep the states exactly as given."},%s}}"""
        .formatted(POSITION.formatted("Added to every position in this call, so a design can use small numbers and be moved. Default: [0, 0, 0]."), POSITION.formatted("[x, y, z]"),
            POSITION.formatted("[x, y, z], included"), POSITION.formatted("[x, y, z]"), POSITION.formatted("[x, y, z]"), POSITION.formatted("[x, y, z]"), POSITION.formatted("[x, y, z]"),
            POSITION.formatted("[x, y, z], included"), DIMENSION);

    private static final String CANCEL_SCHEMA = "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"edit\"],\"properties\":{\"edit\":{\"type\":\"integer\"}}}";

    private final Supplier<MinecraftServer> server;
    private final WorldJobs jobs = new WorldJobs();
    /** Newest first. Only touched by the HTTP thread. */
    private final Deque<BlockEdit> edits = new ArrayDeque<>();
    /** The server the edits belong to; weak, so a world that was left can be freed. */
    private WeakReference<MinecraftServer> editedServer = new WeakReference<>(null);
    private int nextId = 1;

    BuildTools(Supplier<MinecraftServer> server)
    {
        this.server = server;
    }

    List<McpTool> tools()
    {
        return List.of(
            new McpTool("read_blocks", "Read blocks", "Reads a box of the world. Rows run west to east, listed north to south; numbers are palette indices, and 3*5 means five times 3.", READ_SCHEMA,
                true, arguments -> read(new ToolArguments(arguments))),
            new McpTool("read_surface", "Read the surface",
                "Reads the height (y of the highest block) and that block for each column, in the same format as read_blocks. Use it to find the ground before building. Up to 32768 columns.",
                SURFACE_SCHEMA, true, arguments -> readSurface(new ToolArguments(arguments))),
            new McpTool("place_blocks", "Build",
                "Builds anything block by block: any block in any state, in patterns you draw, plus shapes for the plain parts, copies, and entities such as paintings. One call is one edit, and undo_edit takes back whole edits, so group what belongs together. "
                    + "Up to 1000000 blocks per call. A large edit goes on in the background; get_edits has its progress. "
                    + "Undo does not cover what the game does afterwards by itself, such as water spreading or sand falling. Leaves need persistent=true or they decay.",
                PLACE_SCHEMA, false, arguments -> place(new ToolArguments(arguments))),
            new McpTool("get_edits", "List edits", "Lists the edits of this session that undo_edit can take back, newest first, with their progress.", McpTool.NO_INPUT, true, arguments -> list()),
            new McpTool("cancel_edit", "Cancel an edit", "Stops a running edit. What it already placed stays until undo_edit.", CANCEL_SCHEMA, false,
                arguments -> cancel(new ToolArguments(arguments))),
            new McpTool("undo_edit", "Undo the last edit",
                "Takes back the newest edit that is not undone yet; call it again to go further back. It also overwrites what others changed in those places since. The history is lost when the world is closed.",
                McpTool.NO_INPUT, false, arguments -> undo()));
    }

    // -- reading ----------------------------------------------------------------------------------

    private String read(ToolArguments arguments)
    {
        boolean countsOnly = arguments.flag("counts_only", false);
        Shape box = Shape.box(arguments.position("from"), arguments.position("to"));
        checkSize(box, countsOnly ? MAX_CELLS : MAX_READ);
        return read(arguments, box, countsOnly ? AreaReader.Mode.COUNTS : AreaReader.Mode.BLOCKS);
    }

    private String readSurface(ToolArguments arguments)
    {
        int[] from = arguments.integers("from", 2);
        int[] to = arguments.integers("to", 2);
        Shape area = Shape.box(new int[]{from[0], 0, from[1]}, new int[]{to[0], 0, to[1]});
        checkSize(area, MAX_READ);
        return read(arguments, area, AreaReader.Mode.SURFACE);
    }

    private String read(ToolArguments arguments, Shape box, AreaReader.Mode mode)
    {
        MinecraftServer running = server();
        AreaReader reader = new AreaReader(running, level(running, arguments), box, mode);
        run(reader, READ_TIMEOUT_MILLIS);
        return JsonWriter.document(reader::write);
    }

    /** Has something read while the caller waits for it. */
    void run(WorldJob reader, long timeoutMillis)
    {
        jobs.submit(reader);
        if (!reader.await(timeoutMillis))
        {
            reader.cancel();
            throw new BridgeException(504, "Reading took too long. Read a smaller area, or wait for a running edit; get_edits lists them");
        }
        if (reader.status() != WorldJob.Status.DONE)
            throw new BridgeException(500, reader.error());
    }

    static void checkSize(Shape box, int limit)
    {
        if (box.longestSide() > MAX_SIDE)
            throw new BridgeException(400, "No side may be longer than " + MAX_SIDE + " blocks, and this has " + box.longestSide());
        if (box.volume() > limit)
            throw new BridgeException(400, "At most " + limit + " blocks at once, and this is " + box.volume());
    }

    // -- editing ----------------------------------------------------------------------------------

    private String place(ToolArguments arguments)
    {
        MinecraftServer running = server();
        ServerLevel level = level(running, arguments);
        Map<String, BlockEdit.Placement> parsed = new HashMap<>();
        List<BlockEdit.Part> parts = new ArrayList<>();
        long volume = 0;
        Set<String> unknown = new TreeSet<>();
        int[] origin = arguments.has("origin") ? arguments.position("origin") : new int[3];
        for (ToolArguments entry : arguments.has("shapes") ? arguments.objects("shapes") : List.<ToolArguments>of())
        {
            int times = 1;
            int[] step = new int[3];
            if (entry.has("repeat"))
            {
                ToolArguments repeat = new ToolArguments(entry.object("repeat"));
                times = repeat.integer("times", 1, 256);
                step = repeat.position("step");
            }
            List<BlockEdit.Part> once = entry.string("shape").equals("build") ? List.of(saved(running, entry, parsed, unknown)) : parts(entry, parsed, origin);
            for (int time = 0; time < times; time++)
                for (BlockEdit.Part part : once)
                {
                    checkSize(part.shape(), MAX_CELLS);
                    volume += part.shape().volume();
                    if (volume > MAX_CELLS)
                        throw new BridgeException(400, "One edit may cover at most " + MAX_CELLS + " blocks; split it");
                    Shape shape = part.shape().moved(origin[0] + time * step[0], origin[1] + time * step[1], origin[2] + time * step[2]);
                    parts.add(new BlockEdit.Part(shape, part.blocks(), part.replaces(), part.copy(), part.stored()));
                }
        }
        List<CompoundTag> entities = new ArrayList<>();
        for (ToolArguments entry : arguments.has("entities") ? arguments.objects("entities") : List.<ToolArguments>of())
            entities.add(entity(entry, origin));
        Shape clear = null;
        if (arguments.has("remove_decorations"))
        {
            ToolArguments box = new ToolArguments(arguments.object("remove_decorations"));
            clear = Shape.box(box.position("from"), box.position("to")).moved(origin[0], origin[1], origin[2]);
            checkChunks(clear);
        }
        if (parts.isEmpty() && entities.isEmpty() && clear == null)
            throw new BridgeException(400, "Nothing to place");

        return start(running, level, parts, arguments.flag("connect", true), entities, clear, false, unknown);
    }

    /**
     * @param unknown
     *            blocks that were asked for and that this game does not have
     */
    String start(MinecraftServer running, ServerLevel level, List<BlockEdit.Part> parts, boolean connect, List<CompoundTag> entities, Shape clear, boolean clearAll, Set<String> unknown)
    {
        server();
        BlockEdit edit = new BlockEdit(nextId++, running, level.dimension(), parts, connect, entities, clear, clearAll);
        edits.addFirst(edit);
        forgetOldEdits();
        jobs.submit(edit);
        edit.await(EDIT_WAIT_MILLIS);
        return JsonWriter.document(json ->
        {
            edit.write(json);
            if (!unknown.isEmpty())
                json.array("missingBlocks", list -> unknown.forEach(list::add));
        });
    }

    private static BlockEdit.Part saved(MinecraftServer running, ToolArguments entry, Map<String, BlockEdit.Placement> parsed, Set<String> unknown)
    {
        SavedArea area = SavedAreaTools.loadBuild(running, SavedFiles.name(entry, "name"));
        unknown.addAll(area.unknown);
        return area.part(entry.position("target"), entry.flag("copy_air", false), mirror(entry), rotation(entry), replaces(entry, parsed), false);
    }

    private static Set<Block> replaces(ToolArguments entry, Map<String, BlockEdit.Placement> parsed)
    {
        if (!entry.has("only_replace"))
            return null;
        Set<Block> replaces = new HashSet<>();
        for (String name : entry.strings("only_replace"))
            replaces.add(placement(name, parsed).state().getBlock());
        return replaces;
    }

    private static List<BlockEdit.Part> parts(ToolArguments entry, Map<String, BlockEdit.Placement> parsed, int[] origin)
    {
        String kind = entry.string("shape");
        Set<Block> replaces = replaces(entry, parsed);
        if (kind.equals("pattern"))
            return List.of(pattern(entry, parsed, replaces));
        if (kind.equals("copy"))
            return List.of(copy(entry, replaces, origin));

        List<BlockEdit.Placement> block = List.of(placement(entry.string("block"), parsed));
        List<Shape> shapes = switch (kind)
        {
            case "box" -> List.of(filled(entry, Shape.box(entry.position("from"), entry.position("to"))));
            case "sphere" -> List.of(filled(entry, Shape.sphere(entry.position("center"), entry.integer("radius", 0, 128))));
            case "cylinder" -> List.of(filled(entry, Shape.cylinder(entry.position("center"), entry.integer("radius", 0, 128), entry.integer("height", 1, MAX_SIDE))));
            case "line" -> {
                checkSide(entry.position("from"), entry.position("to"));
                yield Shape.line(entry.position("from"), entry.position("to"));
            }
            case "blocks" -> entry.positions("positions").stream().map(position -> Shape.box(position, position)).toList();
            default -> throw new BridgeException(400, "No such shape: " + kind);
        };
        return shapes.stream().map(shape -> new BlockEdit.Part(shape, block, replaces, null)).toList();
    }

    private static void checkSide(int[] from, int[] to)
    {
        int side = Shape.box(from, to).longestSide();
        if (side > MAX_SIDE)
            throw new BridgeException(400, "A line may be at most " + MAX_SIDE + " blocks long, and this has " + side);
    }

    private static Shape filled(ToolArguments entry, Shape shape)
    {
        return switch (entry.string("fill", "solid"))
        {
            case "solid" -> shape;
            case "hollow" -> shape.hollow();
            case "walls" -> shape.walls();
            default -> throw ToolArguments.wrong("fill", "solid, hollow or walls");
        };
    }

    private static BlockEdit.Part pattern(ToolArguments entry, Map<String, BlockEdit.Placement> parsed, Set<Block> replaces)
    {
        List<BlockEdit.Placement> blocks = new ArrayList<>();
        Map<Character, Integer> indices = new HashMap<>();
        indices.put(' ', Shape.EMPTY);
        JsonObject palette = entry.object("palette");
        for (Map.Entry<String, JsonElement> named : palette.entrySet())
        {
            if (named.getKey().length() != 1 || named.getKey().equals(" "))
                throw new BridgeException(400, "A palette key must be one character other than a space, not: '" + named.getKey() + "'");
            indices.put(named.getKey().charAt(0), blocks.size());
            blocks.add(placement(new ToolArguments(palette).string(named.getKey()), parsed));
        }

        List<int[][]> layers = new ArrayList<>();
        for (JsonElement layer : entry.array("layers"))
        {
            if (!layer.isJsonArray())
                throw ToolArguments.wrong("layers", "an array of layers, each an array of strings");
            List<int[]> rows = new ArrayList<>();
            for (JsonElement row : layer.getAsJsonArray())
                rows.add(row.getAsString().chars().map(character ->
                {
                    Integer index = indices.get((char) character);
                    if (index == null)
                        throw new BridgeException(400, "The palette has no '" + (char) character + "'");
                    return index;
                }).toArray());
            layers.add(rows.toArray(int[][]::new));
        }
        if (layers.isEmpty())
            throw new BridgeException(400, "layers is empty");
        Mirror mirror = mirror(entry);
        Rotation rotation = rotation(entry);
        List<BlockEdit.Placement> turned = blocks.stream().map(block -> new BlockEdit.Placement(block.state().mirror(mirror).rotate(rotation), block.tag())).toList();
        return new BlockEdit.Part(turn(Shape.pattern(entry.position("from"), layers.toArray(int[][][]::new)), mirror, rotation), turned, replaces, null);
    }

    private static BlockEdit.Part copy(ToolArguments entry, Set<Block> replaces, int[] origin)
    {
        Mirror mirror = mirror(entry);
        Rotation rotation = rotation(entry);
        Shape local = Shape.box(entry.position("from"), entry.position("to"));
        checkSize(local, MAX_CELLS);
        checkChunks(local);
        int[] target = entry.position("target");
        BlockEdit.Copy whole = new BlockEdit.Copy(local, mirror, rotation, false);
        Shape shape = turn(new Shape(local.minX(), local.minY(), local.minZ(), local.maxX(), local.maxY(), local.maxZ(), whole::index), mirror, rotation).moved(target[0] - local.minX(),
            target[1] - local.minY(), target[2] - local.minZ());
        Shape source = local.moved(origin[0], origin[1], origin[2]);
        return new BlockEdit.Part(shape, List.of(), replaces, new BlockEdit.Copy(source, mirror, rotation, entry.flag("copy_air", false)));
    }

    private static Shape turn(Shape shape, Mirror mirror, Rotation rotation)
    {
        return shape.turned(mirror == Mirror.FRONT_BACK, mirror == Mirror.LEFT_RIGHT, rotation.ordinal());
    }

    private static Mirror mirror(ToolArguments entry)
    {
        return switch (entry.string("mirror", "none"))
        {
            case "none" -> Mirror.NONE;
            case "x" -> Mirror.FRONT_BACK;
            case "z" -> Mirror.LEFT_RIGHT;
            default -> throw ToolArguments.wrong("mirror", "x or z");
        };
    }

    private static Rotation rotation(ToolArguments entry)
    {
        int degrees = entry.has("rotate") ? entry.integer("rotate", 0, 270) : 0;
        if (degrees % 90 != 0)
            throw ToolArguments.wrong("rotate", "0, 90, 180 or 270");
        return Rotation.values()[degrees / 90];
    }

    /** Where entities are involved, all chunks have to be loaded at once. */
    static void checkChunks(Shape box)
    {
        if (Math.max(box.maxX() - box.minX(), box.maxZ() - box.minZ()) >= 256)
            throw new BridgeException(400, "A box with entities in it may be at most 256 blocks wide");
    }

    private static CompoundTag entity(ToolArguments entry, int[] origin)
    {
        String name = entry.string("entity");
        EntityType<?> type = EntityType.byString(name).filter(EntityType::canSummon).orElseThrow(() -> new BridgeException(400, "Not an entity that can be placed: " + name));
        CompoundTag tag;
        try
        {
            tag = TagParser.parseTag(entry.string("nbt", "{}"));
        }
        catch (CommandSyntaxException failure)
        {
            throw new BridgeException(400, "Cannot read the nbt of " + name + ": " + failure.getMessage());
        }
        tag.putString("id", EntityType.getKey(type).toString());
        double[] position = entry.point("position");
        Decorations.place(tag, position[0] + origin[0], position[1] + origin[1], position[2] + origin[2]);
        if (entry.has("facing"))
        {
            Direction facing = Direction.byName(entry.string("facing"));
            if (facing == null)
                throw ToolArguments.wrong("facing", "north, south, west, east, up or down");
            Decorations.face(tag, facing);
        }
        if (entry.has("item"))
        {
            CompoundTag item = new CompoundTag();
            item.putString("id", entry.string("item"));
            // 1.20.1 reads the first, 1.21.1 the second.
            item.putByte("Count", (byte) 1);
            item.putInt("count", 1);
            tag.put("Item", item);
        }
        return tag;
    }

    private static BlockEdit.Placement placement(String text, Map<String, BlockEdit.Placement> parsed)
    {
        return parsed.computeIfAbsent(text, key ->
        {
            try
            {
                BlockStateParser.BlockResult result = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), key.trim(), true);
                return new BlockEdit.Placement(result.blockState(), result.nbt());
            }
            catch (CommandSyntaxException failure)
            {
                throw new BridgeException(400, "Not a block: " + key + " (" + failure.getMessage() + ")");
            }
        });
    }

    private String list()
    {
        server();
        return JsonWriter.document(json -> json.array("edits", list -> edits.forEach(edit -> list.object(edit::write))));
    }

    private String cancel(ToolArguments arguments)
    {
        server();
        int id = arguments.integer("edit", 1, Integer.MAX_VALUE);
        BlockEdit edit = edits.stream().filter(candidate -> candidate.id == id).findFirst().orElseThrow(() -> new BridgeException(404, "No edit " + id + "; get_edits lists them"));
        if (edit.hasEnded())
            throw new BridgeException(409, "Edit " + id + " is not running any more");
        edit.cancel();
        edit.await(EDIT_WAIT_MILLIS);
        return JsonWriter.document(edit::write);
    }

    private String undo()
    {
        server();
        BlockEdit edit = edits.stream().filter(BlockEdit::isUndoable).findFirst().orElseThrow(() -> new BridgeException(409, "There is nothing to undo"));
        if (!edit.hasEnded())
            throw new BridgeException(409, "Edit " + edit.id + " is still running; use cancel_edit first");
        WorldJob undo = edit.undo();
        jobs.submit(undo);
        undo.await(EDIT_WAIT_MILLIS);
        return JsonWriter.document(json ->
        {
            edit.write(json);
            if (undo.error() != null)
                json.put("undoError", undo.error());
        });
    }

    private void forgetOldEdits()
    {
        long blocks = 0;
        int count = 0;
        for (Iterator<BlockEdit> iterator = edits.iterator(); iterator.hasNext();)
        {
            BlockEdit edit = iterator.next();
            blocks += edit.size();
            // Everything older goes as well: undoing past a gap would restore the wrong blocks.
            if (++count > MAX_EDITS || blocks > MAX_REMEMBERED_BLOCKS)
                iterator.remove();
        }
    }

    // -- the world --------------------------------------------------------------------------------

    private MinecraftServer server()
    {
        MinecraftServer running = server.get();
        if (running == null)
            throw new BridgeException(409, "No server runs here. Open a single-player world, or connect to the bridge on the server");
        if (editedServer.get() != running)
        {
            edits.clear();
            editedServer = new WeakReference<>(running);
        }
        return running;
    }

    static ServerLevel level(MinecraftServer running, ToolArguments arguments)
    {
        String name = arguments.string("dimension", "minecraft:overworld");
        ResourceLocation id = ResourceLocation.tryParse(name);
        ServerLevel level = id == null ? null : running.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null)
            throw new BridgeException(400, "No dimension " + name + "; get_state lists them");
        return level;
    }
}
