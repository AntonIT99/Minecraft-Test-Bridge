package dev.testbridge.internal;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import dev.testbridge.api.StateBuilder;

/** Reads the blocks of a box, or the surface of a column area, in a form short enough to send. */
final class AreaReader extends WorldJob
{
    enum Mode
    {
        BLOCKS, COUNTS, SURFACE
    }

    private final ServerLevel level;
    private final Shape box;
    private final Mode mode;
    private final Map<BlockState, Integer> palette = new LinkedHashMap<>();
    private final long[] counts;
    /** Palette indices, by y, z and x. */
    private final int[] cells;
    private final int[] heights;
    private final int width;
    private final int depth;
    private final int total;
    private int next;
    /** Only those already loaded; nothing waits for them here. */
    private List<Entity> decorations = List.of();

    /**
     * @param box
     *            for the surface, of any height
     */
    AreaReader(MinecraftServer server, ServerLevel level, Shape box, Mode mode)
    {
        super(server);
        this.level = level;
        this.box = box;
        this.mode = mode;
        this.width = box.maxX() - box.minX() + 1;
        this.depth = box.maxZ() - box.minZ() + 1;
        this.total = mode == Mode.SURFACE ? width * depth : (int) box.volume();
        this.cells = new int[mode == Mode.COUNTS ? 0 : total];
        this.heights = new int[mode == Mode.SURFACE ? total : 0];
        this.counts = new long[mode == Mode.COUNTS ? Block.BLOCK_STATE_REGISTRY.size() : 0];
    }

    @Override
    boolean step(long deadline)
    {
        while (next < total)
        {
            int x = box.minX() + next % width;
            int z = box.minZ() + next / width % depth;
            int y = box.minY() + next / width / depth;
            hold(level, x, z);
            if (mode == Mode.SURFACE)
            {
                // The height of an unloaded chunk reads as the bottom of the world.
                level.getChunk(x >> 4, z >> 4);
                y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) - 1;
                heights[next] = y;
            }
            int index = palette.computeIfAbsent(level.getBlockState(new BlockPos(x, y, z)), state -> palette.size());
            if (mode == Mode.COUNTS)
                counts[index]++;
            else
                cells[next] = index;
            next++;
            if (!timeLeft(deadline))
                return false;
        }
        if (mode == Mode.BLOCKS)
            decorations = Decorations.in(level, box);
        return true;
    }

    void write(StateBuilder json)
    {
        json.put("dimension", level.dimension().location().toString());
        List<String> names = palette.keySet().stream().map(BlockStateParser::serialize).toList();
        if (mode == Mode.COUNTS)
        {
            json.object("counts", list ->
            {
                for (int index = 0; index < names.size(); index++)
                    list.put(names.get(index), counts[index]);
            });
            return;
        }
        json.array("palette", list -> names.forEach(list::add));
        json.array("corner", corner ->
        {
            corner.add(box.minX());
            if (mode == Mode.BLOCKS)
                corner.add(box.minY());
            corner.add(box.minZ());
        });
        if (mode == Mode.SURFACE)
        {
            json.array("heights", rows -> IntStream.range(0, depth).forEach(row -> rows.add(row(heights, row))));
            json.array("blocks", rows -> IntStream.range(0, depth).forEach(row -> rows.add(row(cells, row))));
            return;
        }
        if (!decorations.isEmpty())
            json.array("decorations", list -> decorations.forEach(entity -> list.object(entry -> Decorations.write(entity, entry))));
        json.array("layers", layers -> IntStream.rangeClosed(box.minY(), box.maxY()).forEach(y -> layers.object(layer ->
        {
            int first = (y - box.minY()) * depth;
            layer.put("y", y);
            if (y > box.minY() && sameLayer(first))
                layer.put("sameAsBelow", true);
            else
                layer.array("rows", rows -> IntStream.range(first, first + depth).forEach(row -> rows.add(row(cells, row))));
        })));
    }

    private boolean sameLayer(int firstRow)
    {
        int start = firstRow * width;
        int size = depth * width;
        return Arrays.equals(cells, start, start + size, cells, start - size, start);
    }

    private String row(int[] values, int row)
    {
        return runs(values, row * width, width);
    }

    /** Writes repeated values once: {@code 0*14 3 0}. */
    static String runs(int[] values, int start, int length)
    {
        StringBuilder text = new StringBuilder();
        for (int index = start; index < start + length;)
        {
            int end = index + 1;
            while (end < start + length && values[end] == values[index])
                end++;
            if (text.length() > 0)
                text.append(' ');
            text.append(values[index]);
            if (end - index > 1)
                text.append('*').append(end - index);
            index = end;
        }
        return text.toString();
    }
}
