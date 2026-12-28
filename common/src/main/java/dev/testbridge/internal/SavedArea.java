package dev.testbridge.internal;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * A box of the world outside the world: its blocks, what is in them, and entities. Cells are counted
 * from the lowest, north-west corner, first along x, then z, then y.
 *
 * <p>
 * It is written in two formats. A build is a structure file as Minecraft's own structure blocks use
 * them, so it can be exchanged with them. A snapshot never leaves its world and may be much larger,
 * for which that format, with one entry per block, would take gigabytes of memory.
 */
final class SavedArea
{
    /** Leaves alone whatever is there. */
    private static final String VOID = "minecraft:structure_void";

    final int width;
    final int height;
    final int depth;
    private final List<BlockState> palette = new ArrayList<>();
    /** Palette indices, or {@link Shape#EMPTY}. */
    private final int[] cells;
    /** What is in a chest, on a sign and so on, by cell. */
    private final Map<Integer, CompoundTag> contents = new HashMap<>();
    private final List<CompoundTag> entities = new ArrayList<>();
    /** Blocks this game does not have, because a mod is missing. */
    final Set<String> unknown = new TreeSet<>();

    private SavedArea(int width, int height, int depth)
    {
        this.width = width;
        this.height = height;
        this.depth = depth;
        cells = new int[Math.multiplyExact(Math.multiplyExact(width, height), depth)];
    }

    /** Copies a box of the world. */
    static final class Reader extends WorldJob
    {
        private final ServerLevel level;
        private final Shape box;
        private final boolean allEntities;
        private final Map<BlockState, Integer> indices = new HashMap<>();
        final SavedArea area;
        private int next;

        /**
         * @param allEntities
         *            creatures, items and vehicles as well, not only decorations
         */
        Reader(MinecraftServer server, ServerLevel level, Shape box, boolean allEntities)
        {
            super(server);
            this.level = level;
            this.box = box;
            this.allEntities = allEntities;
            area = new SavedArea(box.maxX() - box.minX() + 1, box.maxY() - box.minY() + 1, box.maxZ() - box.minZ() + 1);
        }

        @Override
        boolean step(long deadline)
        {
            while (next < area.cells.length)
            {
                BlockPos pos = new BlockPos(box.minX() + next % area.width, box.minY() + next / area.width / area.depth, box.minZ() + next / area.width % area.depth);
                hold(level, pos.getX(), pos.getZ());
                BlockState state = level.getBlockState(pos);
                area.cells[next] = indices.computeIfAbsent(state, added ->
                {
                    area.palette.add(added);
                    return area.palette.size() - 1;
                });
                BlockEntity entity = state.hasBlockEntity() ? level.getBlockEntity(pos) : null;
                if (entity != null)
                    area.contents.put(next, ServerVersion.save(entity));
                next++;
                if (!timeLeft(deadline))
                    return false;
            }
            if (!entitiesLoaded(level, box))
                return false;
            for (Entity entity : allEntities ? Decorations.everything(level, box) : Decorations.in(level, box))
                area.entities.add(Decorations.save(entity));
            return true;
        }
    }

    int entityCount()
    {
        return entities.size();
    }

    long solidBlocks()
    {
        return Arrays.stream(cells).filter(cell -> cell != Shape.EMPTY && !palette.get(cell).isAir()).count();
    }

    Shape box(int[] corner)
    {
        return Shape.box(corner, new int[]{corner[0] + width - 1, corner[1] + height - 1, corner[2] + depth - 1});
    }

    /**
     * What an edit needs to place it, unturned at the origin of the shape it returns.
     *
     * @param air
     *            whether empty space in it clears what is there
     */
    BlockEdit.Part part(int[] corner, boolean air, Mirror mirror, Rotation rotation, Set<Block> replaces, boolean sameEntities)
    {
        List<BlockEdit.Placement> blocks = new ArrayList<>();
        for (BlockState state : palette)
            blocks.add(new BlockEdit.Placement(state.mirror(mirror).rotate(rotation), null));
        int[] chosen = cells.clone();
        for (int cell = 0; cell < chosen.length; cell++)
        {
            if (chosen[cell] == Shape.EMPTY)
                continue;
            CompoundTag inside = contents.get(cell);
            if (!air && palette.get(chosen[cell]).isAir())
                chosen[cell] = Shape.EMPTY;
            else if (inside != null)
            {
                blocks.add(new BlockEdit.Placement(blocks.get(chosen[cell]).state(), inside));
                chosen[cell] = blocks.size() - 1;
            }
        }
        Shape local = new Shape(corner[0], corner[1], corner[2], corner[0] + width - 1, corner[1] + height - 1, corner[2] + depth - 1,
            (x, y, z) -> chosen[((y - corner[1]) * depth + z - corner[2]) * width + x - corner[0]]);
        return new BlockEdit.Part(local.turned(mirror == Mirror.FRONT_BACK, mirror == Mirror.LEFT_RIGHT, rotation.ordinal()), blocks, replaces, null,
            new BlockEdit.Stored(entities, sameEntities ? null : box(new int[3]), mirror, rotation));
    }

    // -- as a structure file ----------------------------------------------------------------------

    /**
     * @param corner
     *            where it was read, since entities remember their place in the world
     */
    CompoundTag toStructure(int[] corner)
    {
        CompoundTag file = new CompoundTag();
        file.put("size", integers(width, height, depth));
        file.put("palette", paletteTag());
        ListTag blocks = new ListTag();
        for (int cell = 0; cell < cells.length; cell++)
        {
            CompoundTag block = new CompoundTag();
            block.put("pos", integers(cell % width, cell / width / depth, cell / width % depth));
            block.putInt("state", cells[cell]);
            if (contents.containsKey(cell))
            {
                CompoundTag inside = contents.get(cell).copy();
                inside.remove("x");
                inside.remove("y");
                inside.remove("z");
                block.put("nbt", inside);
            }
            blocks.add(block);
        }
        file.put("blocks", blocks);
        ListTag list = new ListTag();
        for (CompoundTag entity : entities)
        {
            ListTag at = entity.getList("Pos", Tag.TAG_DOUBLE);
            ListTag position = new ListTag();
            for (int axis = 0; axis < 3; axis++)
                position.add(DoubleTag.valueOf(at.getDouble(axis) - corner[axis]));
            CompoundTag entry = new CompoundTag();
            entry.put("pos", position);
            entry.put("blockPos", integers(entity.getInt("TileX") - corner[0], entity.getInt("TileY") - corner[1], entity.getInt("TileZ") - corner[2]));
            entry.put("nbt", entity);
            list.add(entry);
        }
        file.put("entities", list);
        return NbtUtils.addCurrentDataVersion(file);
    }

    /** Also reads what structure blocks and other tools wrote. The file must be of this version. */
    static SavedArea fromStructure(CompoundTag file, long limit)
    {
        ListTag size = file.getList("size", Tag.TAG_INT);
        long volume = (long) size.getInt(0) * size.getInt(1) * size.getInt(2);
        if (size.size() != 3 || Math.min(size.getInt(0), Math.min(size.getInt(1), size.getInt(2))) < 1 || volume > limit)
            throw new BridgeException(400, "The build is empty, or larger than " + limit + " blocks");
        SavedArea area = new SavedArea(size.getInt(0), size.getInt(1), size.getInt(2));
        // Some of Minecraft's own have several palettes to pick from at random.
        area.readPalette(file.contains("palettes") ? file.getList("palettes", Tag.TAG_LIST).getList(0) : file.getList("palette", Tag.TAG_COMPOUND));
        Arrays.fill(area.cells, Shape.EMPTY);
        for (Tag entry : file.getList("blocks", Tag.TAG_COMPOUND))
        {
            CompoundTag block = (CompoundTag) entry;
            ListTag pos = block.getList("pos", Tag.TAG_INT);
            int x = pos.getInt(0);
            int y = pos.getInt(1);
            int z = pos.getInt(2);
            int state = block.getInt("state");
            if (x < 0 || y < 0 || z < 0 || x >= area.width || y >= area.height || z >= area.depth || state < 0 || state >= area.palette.size())
                throw new BridgeException(400, "The build is damaged: a block at " + x + " " + y + " " + z);
            int cell = (y * area.depth + z) * area.width + x;
            area.cells[cell] = area.palette.get(state) == null ? Shape.EMPTY : state;
            if (block.contains("nbt"))
                area.contents.put(cell, block.getCompound("nbt"));
        }
        area.dropUnknown();
        for (Tag entry : file.getList("entities", Tag.TAG_COMPOUND))
        {
            CompoundTag entity = ((CompoundTag) entry).getCompound("nbt");
            ListTag pos = ((CompoundTag) entry).getList("pos", Tag.TAG_DOUBLE);
            Decorations.place(entity, pos.getDouble(0), pos.getDouble(1), pos.getDouble(2));
            ListTag block = ((CompoundTag) entry).getList("blockPos", Tag.TAG_INT);
            entity.putInt("TileX", block.getInt(0));
            entity.putInt("TileY", block.getInt(1));
            entity.putInt("TileZ", block.getInt(2));
            area.entities.add(entity);
        }
        return area;
    }

    // -- as a snapshot ----------------------------------------------------------------------------

    CompoundTag toSnapshot()
    {
        CompoundTag file = new CompoundTag();
        file.put("size", integers(width, height, depth));
        file.put("palette", paletteTag());
        file.putIntArray("cells", cells);
        ListTag inside = new ListTag();
        contents.forEach((cell, tag) ->
        {
            CompoundTag entry = new CompoundTag();
            entry.putInt("cell", cell);
            entry.put("nbt", tag);
            inside.add(entry);
        });
        file.put("contents", inside);
        ListTag list = new ListTag();
        list.addAll(entities);
        file.put("entities", list);
        return NbtUtils.addCurrentDataVersion(file);
    }

    static SavedArea fromSnapshot(CompoundTag file)
    {
        ListTag size = file.getList("size", Tag.TAG_INT);
        SavedArea area = new SavedArea(size.getInt(0), size.getInt(1), size.getInt(2));
        int[] cells = file.getIntArray("cells");
        area.readPalette(file.getList("palette", Tag.TAG_COMPOUND));
        if (cells.length != area.cells.length || Arrays.stream(cells).anyMatch(cell -> cell < 0 || cell >= area.palette.size()))
            throw new BridgeException(500, "The snapshot is damaged");
        for (int cell = 0; cell < cells.length; cell++)
            area.cells[cell] = area.palette.get(cells[cell]) == null ? Shape.EMPTY : cells[cell];
        area.dropUnknown();
        for (Tag entry : file.getList("contents", Tag.TAG_COMPOUND))
            area.contents.put(((CompoundTag) entry).getInt("cell"), ((CompoundTag) entry).getCompound("nbt"));
        for (Tag entity : file.getList("entities", Tag.TAG_COMPOUND))
            area.entities.add((CompoundTag) entity);
        return area;
    }

    // -- both -------------------------------------------------------------------------------------

    private ListTag paletteTag()
    {
        ListTag list = new ListTag();
        for (BlockState state : palette)
            list.add(NbtUtils.writeBlockState(state));
        return list;
    }

    private void readPalette(ListTag list)
    {
        for (Tag entry : list)
        {
            String name = ((CompoundTag) entry).getString("Name");
            ResourceLocation id = ResourceLocation.tryParse(name);
            boolean known = id != null && BuiltInRegistries.BLOCK.containsKey(id);
            if (!known)
                unknown.add(name);
            palette.add(known && !name.equals(VOID) ? NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), (CompoundTag) entry) : null);
        }
    }

    /** No cell refers to these entries, but they are still walked through. */
    private void dropUnknown()
    {
        palette.replaceAll(state -> state == null ? Blocks.AIR.defaultBlockState() : state);
    }

    private static ListTag integers(int... values)
    {
        ListTag list = new ListTag();
        for (int value : values)
            list.add(IntTag.valueOf(value));
        return list;
    }
}
