package dev.testbridge.internal;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import dev.testbridge.api.StateBuilder;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;

/**
 * One call's worth of block changes, which is also one step of undo.
 *
 * <p>
 * Blocks are set without letting their neighbours react. Otherwise a torch would drop off a wall
 * that is being replaced, unrecorded, and undo could not bring it back. Fences, walls and stairs
 * are joined up in a second pass instead, whose changes are recorded like the others.
 */
final class BlockEdit extends WorldJob
{
    /**
     * @param tag
     *            block entity data, or {@code null}
     */
    record Placement(BlockState state, CompoundTag tag)
    {}

    /**
     * @param replaces
     *            the blocks that may be overwritten, or {@code null} for any
     */
    record Part(Shape shape, List<Placement> blocks, Set<Block> replaces)
    {}

    private static final int FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;

    private enum Undo
    {
        NONE, RUNNING, PARTIAL, DONE
    }

    final int id;
    private final ResourceKey<Level> dimension;
    private final List<Part> parts;
    private final boolean connect;
    private final long total;

    // Where the walk through the parts is.
    private int part;
    private int x;
    private int y;
    private int z;
    private boolean partEntered;
    /** How many changes the first pass made, once it is over. */
    private int placed = -1;
    private int connected;

    // What was there before, in the order it was changed. Server thread only.
    private final LongArrayList positions = new LongArrayList();
    private final List<BlockState> before = new ArrayList<>();
    private final Int2ObjectMap<CompoundTag> entitiesBefore = new Int2ObjectOpenHashMap<>();

    private volatile long visited;
    private volatile int changed;
    private volatile int outside;
    private volatile Undo undo = Undo.NONE;

    BlockEdit(int id, MinecraftServer server, ResourceKey<Level> dimension, List<Part> parts, boolean connect)
    {
        super(server);
        this.id = id;
        this.dimension = dimension;
        this.parts = List.copyOf(parts);
        this.connect = connect;
        this.total = parts.stream().mapToLong(entry -> entry.shape().volume()).sum();
    }

    @Override
    boolean step(long deadline)
    {
        ServerLevel level = level();
        while (placed < 0)
        {
            if (!place(level))
                placed = positions.size();
            else if (!timeLeft(deadline))
                return false;
        }
        while (connect && connected < placed)
        {
            BlockPos pos = BlockPos.of(positions.getLong(connected++));
            hold(level, pos.getX(), pos.getZ());
            connectAround(level, pos);
            if (!timeLeft(deadline))
                return false;
        }
        return true;
    }

    /** Handles one cell. @return whether there was one left */
    private boolean place(ServerLevel level)
    {
        if (part >= parts.size())
            return false;
        Part current = parts.get(part);
        Shape shape = current.shape();
        if (!partEntered)
        {
            x = shape.minX();
            y = shape.minY();
            z = shape.minZ();
            partEntered = true;
        }

        int index = shape.at(x, y, z);
        if (index != Shape.EMPTY)
        {
            BlockPos pos = new BlockPos(x, y, z);
            hold(level, x, z);
            if (!level.isInWorldBounds(pos))
                outside++;
            else if (current.replaces() == null || current.replaces().contains(level.getBlockState(pos).getBlock()))
                set(level, pos, current.blocks().get(index));
        }
        visited++;

        advance(shape);
        return true;
    }

    /** Walks one chunk after the other, so that each has to be loaded only once. */
    private void advance(Shape shape)
    {
        int firstX = Math.max(shape.minX(), x & ~15);
        int firstZ = Math.max(shape.minZ(), z & ~15);
        int lastX = Math.min(shape.maxX(), x | 15);
        int lastZ = Math.min(shape.maxZ(), z | 15);
        if (x < lastX)
        {
            x++;
            return;
        }
        x = firstX;
        if (z < lastZ)
        {
            z++;
            return;
        }
        z = firstZ;
        if (y < shape.maxY())
        {
            y++;
            return;
        }
        y = shape.minY();
        if (lastX < shape.maxX())
        {
            x = lastX + 1;
            return;
        }
        x = shape.minX();
        if (lastZ < shape.maxZ())
        {
            z = lastZ + 1;
            return;
        }
        part++;
        partEntered = false;
    }

    private void set(ServerLevel level, BlockPos pos, Placement placement)
    {
        BlockState old = level.getBlockState(pos);
        if (old == placement.state() && placement.tag() == null)
            return;
        // A block that only changes its state keeps its block entity, contents included.
        BlockEntity entity = old.is(placement.state().getBlock()) && placement.tag() == null ? null : level.getBlockEntity(pos);
        CompoundTag saved = entity == null ? null : ServerVersion.save(entity);
        write(level, pos, placement.state(), placement.tag());

        if (saved != null)
            entitiesBefore.put(positions.size(), saved);
        positions.add(pos.asLong());
        before.add(old);
        changed = positions.size();
    }

    private static void write(ServerLevel level, BlockPos pos, BlockState state, CompoundTag tag)
    {
        // A container that is replaced spills its contents, unless it is emptied first.
        if (!level.getBlockState(pos).is(state.getBlock()))
            Clearable.tryClear(level.getBlockEntity(pos));
        level.setBlock(pos, state, FLAGS);
        BlockEntity entity = tag == null ? null : level.getBlockEntity(pos);
        if (entity != null)
        {
            ServerVersion.load(entity, tag);
            entity.setChanged();
            level.sendBlockUpdated(pos, state, state, Block.UPDATE_CLIENTS);
        }
    }

    private void connectAround(ServerLevel level, BlockPos pos)
    {
        connect(level, pos);
        for (Direction direction : Direction.values())
            connect(level, pos.relative(direction));
    }

    private void connect(ServerLevel level, BlockPos pos)
    {
        BlockState state = level.getBlockState(pos);
        if (state.getValues().isEmpty() || !level.isInWorldBounds(pos))
            return;
        BlockState joined = Block.updateFromNeighbourShapes(state, level, pos);
        // Another block, usually air, means this one cannot stay here. It was asked for, so it does.
        if (joined != state && joined.is(state.getBlock()))
            set(level, pos, new Placement(joined, null));
    }

    private ServerLevel level()
    {
        ServerLevel level = server.getLevel(dimension);
        if (level == null)
            throw new BridgeException(409, "The dimension is gone: " + dimension.location());
        return level;
    }

    int size()
    {
        return changed;
    }

    boolean isUndoable()
    {
        return undo == Undo.NONE || undo == Undo.PARTIAL;
    }

    boolean hasEnded()
    {
        return status() != Status.WAITING && status() != Status.RUNNING;
    }

    /** Takes the edit back. One that fails halfway can be run again and carries on. */
    WorldJob undo()
    {
        undo = Undo.RUNNING;
        return new WorldJob(server)
        {
            @Override
            boolean step(long deadline)
            {
                ServerLevel level = level();
                for (int last = positions.size() - 1; last >= 0; last--)
                {
                    BlockPos pos = BlockPos.of(positions.getLong(last));
                    hold(level, pos.getX(), pos.getZ());
                    write(level, pos, before.get(last), entitiesBefore.get(last));
                    positions.removeLong(last);
                    before.remove(last);
                    entitiesBefore.remove(last);
                    if (!timeLeft(deadline))
                        return positions.isEmpty();
                }
                return true;
            }

            @Override
            void finish(Status outcome, String message)
            {
                undo = outcome == Status.DONE ? Undo.DONE : Undo.PARTIAL;
                super.finish(outcome, message);
            }
        };
    }

    void write(StateBuilder json)
    {
        json.put("edit", id);
        json.put("status", switch (undo)
        {
            case NONE -> status().name().toLowerCase(Locale.ROOT);
            case RUNNING -> "undoing";
            case PARTIAL -> "partly undone";
            case DONE -> "undone";
        });
        json.put("dimension", dimension.location().toString());
        json.put("blocksChanged", changed);
        if (!hasEnded())
            json.put("percent", total == 0 ? 100 : visited * 100 / total);
        if (outside > 0)
            json.put("skippedOutsideWorld", outside);
        if (error() != null)
            json.put("error", error());
    }
}
