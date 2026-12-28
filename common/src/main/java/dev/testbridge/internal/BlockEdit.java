package dev.testbridge.internal;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Clearable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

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
     * @param copy
     *            where the blocks come from instead of {@code blocks}, or {@code null}
     * @param stored
     *            entities that come with {@code blocks}, or {@code null}
     */
    record Part(Shape shape, List<Placement> blocks, Set<Block> replaces, Copy copy, Stored stored)
    {
        Part(Shape shape, List<Placement> blocks, Set<Block> replaces, Copy copy)
        {
            this(shape, blocks, replaces, copy, null);
        }
    }

    /**
     * @param source
     *            the box the entities are in, to be turned along with the blocks. {@code null} if they
     *            are the very ones that were in the world, and return to where they were
     */
    record Stored(List<CompoundTag> entities, Shape source, Mirror mirror, Rotation rotation)
    {}

    /** The shape of a part that copies answers with the cell's place in the source. */
    record Copy(Shape source, Mirror mirror, Rotation rotation, boolean air)
    {
        int index(int x, int y, int z)
        {
            int width = source.maxX() - source.minX() + 1;
            int depth = source.maxZ() - source.minZ() + 1;
            return ((y - source.minY()) * depth + z - source.minZ()) * width + x - source.minX();
        }
    }

    private record Added(UUID id, BlockPos pos)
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
    private final Shape clear;
    private final boolean clearAll;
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
    private boolean cleared;
    /** What a copying part has read so far, as it will be placed. */
    private List<Placement> copied;
    private final List<CompoundTag> toAdd;
    private int nextToAdd;

    // What was there before, in the order it was changed. Server thread only.
    private final LongArrayList positions = new LongArrayList();
    private final List<BlockState> before = new ArrayList<>();
    private final Int2ObjectMap<CompoundTag> entitiesBefore = new Int2ObjectOpenHashMap<>();

    private final List<CompoundTag> removed = new ArrayList<>();
    private final List<Added> added = new ArrayList<>();
    private final List<String> problems = new CopyOnWriteArrayList<>();

    private volatile int entitiesAdded;
    private volatile int entitiesRemoved;
    private volatile long visited;
    private volatile int changed;
    private volatile int outside;
    private volatile Undo undo = Undo.NONE;

    /**
     * @param entities
     *            placed after the blocks they may hang on
     * @param clear
     *            the box to remove decorations from before anything else, or {@code null}
     * @param clearAll
     *            removes everything but players from it, not only decorations
     */
    BlockEdit(int id, MinecraftServer server, ResourceKey<Level> dimension, List<Part> parts, boolean connect, List<CompoundTag> entities, Shape clear, boolean clearAll)
    {
        super(server);
        this.id = id;
        this.dimension = dimension;
        this.parts = List.copyOf(parts);
        this.connect = connect;
        this.toAdd = new ArrayList<>(entities);
        this.clear = clear;
        this.clearAll = clearAll;
        this.total = parts.stream().mapToLong(entry -> entry.shape().volume() * (entry.copy() == null ? 1 : 2)).sum();
    }

    @Override
    boolean step(long deadline)
    {
        ServerLevel level = level();
        if (!cleared && clear != null)
        {
            if (!entitiesLoaded(level, clear))
                return false;
            for (Entity entity : clearAll ? Decorations.everything(level, clear) : Decorations.in(level, clear))
                remove(entity);
        }
        cleared = true;
        while (placed < 0)
        {
            Boolean more = place(level, deadline);
            if (more == null)
                return false;
            if (!more)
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
        while (nextToAdd < toAdd.size())
        {
            add(level, toAdd.get(nextToAdd++));
            if (!timeLeft(deadline))
                return false;
        }
        return true;
    }

    private void remove(Entity entity)
    {
        removed.add(Decorations.save(entity));
        entity.getSelfAndPassengers().toList().forEach(Entity::discard);
        entitiesRemoved = removed.size();
    }

    private void add(ServerLevel level, CompoundTag tag)
    {
        BlockPos pos = new BlockPos(tag.getInt("TileX"), tag.getInt("TileY"), tag.getInt("TileZ"));
        hold(level, pos.getX(), pos.getZ());
        level.getChunk(pos);
        Entity entity = Decorations.create(tag, level);
        // One that returns may still be alive and have wandered off. It cannot be there twice.
        if (entity != null)
            for (Entity one : entity.getSelfAndPassengers().toList())
            {
                Entity elsewhere = level.getEntity(one.getUUID());
                if (elsewhere != null && !(elsewhere instanceof Player))
                    remove(elsewhere);
            }
        String problem = Decorations.problem(entity, tag);
        if (problem != null)
            problems.add(problem);
        else if (level.tryAddFreshEntityWithPassengers(entity))
        {
            entity.getSelfAndPassengers().forEach(one -> added.add(new Added(one.getUUID(), pos)));
            entitiesAdded++;
        }
        else
            problems.add(tag.getString("id") + ": the game refused it");
    }

    /** Reads what a part copies, before any of it can be overwritten. @return whether it has everything */
    private boolean read(ServerLevel level, Part current, long deadline)
    {
        Copy copy = current.copy();
        Shape source = copy.source();
        int width = source.maxX() - source.minX() + 1;
        int depth = source.maxZ() - source.minZ() + 1;
        while (copied.size() < source.volume())
        {
            int index = copied.size();
            BlockPos pos = new BlockPos(source.minX() + index % width, source.minY() + index / width / depth, source.minZ() + index / width % depth);
            hold(level, pos.getX(), pos.getZ());
            BlockState state = level.getBlockState(pos);
            BlockEntity entity = level.getBlockEntity(pos);
            copied.add(state.isAir() && !copy.air() ? null : new Placement(state.mirror(copy.mirror()).rotate(copy.rotation()), entity == null ? null : ServerVersion.save(entity)));
            visited++;
            if (!timeLeft(deadline))
                return false;
        }
        if (!entitiesLoaded(level, source))
            return false;
        for (Entity entity : Decorations.in(level, source))
            toAdd.add(Decorations.copy(entity, source, current.shape(), copy.mirror(), copy.rotation()));
        return true;
    }

    private void unpack(ServerLevel level, Part current)
    {
        Stored stored = current.stored();
        for (CompoundTag tag : stored.entities())
        {
            // An entity knows best how to turn itself. This one is never part of the world.
            Entity model = stored.source() == null ? null : EntityType.create(tag, level).orElse(null);
            if (stored.source() == null)
                toAdd.add(tag);
            else if (model == null)
                problems.add(tag.getString("id") + ": the game cannot create it");
            else
                toAdd.add(Decorations.copy(model, stored.source(), current.shape(), stored.mirror(), stored.rotation()));
        }
    }

    /** Handles one cell. @return whether there was one left, or {@code null} to go on in the next slice */
    private Boolean place(ServerLevel level, long deadline)
    {
        if (part >= parts.size())
            return false;
        Part current = parts.get(part);
        Shape shape = current.shape();
        if (!partEntered)
        {
            if (current.copy() != null)
            {
                if (copied == null)
                    copied = new ArrayList<>();
                if (!read(level, current, deadline))
                    return null;
            }
            else if (current.stored() != null)
                unpack(level, current);
            x = shape.minX();
            y = shape.minY();
            z = shape.minZ();
            partEntered = true;
        }

        int index = shape.at(x, y, z);
        Placement placement = index == Shape.EMPTY ? null : (copied == null ? current.blocks() : copied).get(index);
        if (placement != null)
        {
            BlockPos pos = new BlockPos(x, y, z);
            hold(level, x, z);
            if (!level.isInWorldBounds(pos))
                outside++;
            else if (current.replaces() == null || current.replaces().contains(level.getBlockState(pos).getBlock()))
                set(level, pos, placement);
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
        copied = null;
    }

    private void set(ServerLevel level, BlockPos pos, Placement placement)
    {
        BlockState old = level.getBlockState(pos);
        if (old == placement.state() && placement.tag() == null)
            return;
        // A block that only changes its state keeps its block entity, contents included.
        BlockEntity entity = old.is(placement.state().getBlock()) && placement.tag() == null ? null : level.getBlockEntity(pos);
        CompoundTag saved = entity == null ? null : ServerVersion.save(entity);
        if (old == placement.state() && placement.tag().equals(saved))
            return;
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
                while (!added.isEmpty())
                {
                    Added last = added.get(added.size() - 1);
                    int[] cell = {last.pos().getX(), last.pos().getY(), last.pos().getZ()};
                    if (!entitiesLoaded(level, Shape.box(cell, cell)))
                        return false;
                    // It may be gone already, or have walked off into a chunk that is not loaded.
                    Entity entity = level.getEntity(last.id());
                    if (entity != null)
                        entity.discard();
                    added.remove(added.size() - 1);
                    if (!timeLeft(deadline))
                        return false;
                }
                for (int last = positions.size() - 1; last >= 0; last--)
                {
                    BlockPos pos = BlockPos.of(positions.getLong(last));
                    hold(level, pos.getX(), pos.getZ());
                    write(level, pos, before.get(last), entitiesBefore.get(last));
                    positions.removeLong(last);
                    before.remove(last);
                    entitiesBefore.remove(last);
                    if (!timeLeft(deadline))
                        return false;
                }
                while (!removed.isEmpty())
                {
                    CompoundTag tag = removed.get(removed.size() - 1);
                    hold(level, tag.getInt("TileX"), tag.getInt("TileZ"));
                    Entity entity = Decorations.create(tag, level);
                    if (entity != null)
                        level.tryAddFreshEntityWithPassengers(entity);
                    removed.remove(removed.size() - 1);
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
        if (entitiesAdded > 0)
            json.put("entitiesPlaced", entitiesAdded);
        if (entitiesRemoved > 0)
            json.put(clearAll ? "entitiesRemoved" : "decorationsRemoved", entitiesRemoved);
        if (!problems.isEmpty())
            json.array("notPlaced", list -> problems.forEach(list::add));
        if (outside > 0)
            json.put("skippedOutsideWorld", outside);
        if (error() != null)
            json.put("error", error());
    }
}
