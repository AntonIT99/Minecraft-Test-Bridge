package dev.testbridge.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * A set of cells inside a bounding box, each with the index of the block it gets. Free of Minecraft
 * types, so the geometry can be unit-tested.
 */
record Shape(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, Cells cells)
{
    static final int EMPTY = -1;

    interface Cells
    {
        /** Only asked inside the bounding box. */
        int at(int x, int y, int z);
    }

    static Shape box(int[] from, int[] to)
    {
        return new Shape(Math.min(from[0], to[0]), Math.min(from[1], to[1]), Math.min(from[2], to[2]), Math.max(from[0], to[0]), Math.max(from[1], to[1]), Math.max(from[2], to[2]), (x, y, z) -> 0);
    }

    static Shape sphere(int[] center, int radius)
    {
        return new Shape(center[0] - radius, center[1] - radius, center[2] - radius, center[0] + radius, center[1] + radius, center[2] + radius,
            (x, y, z) -> within(x - center[0], y - center[1], z - center[2], radius) ? 0 : EMPTY);
    }

    /** Stands upright on {@code base}. */
    static Shape cylinder(int[] base, int radius, int height)
    {
        return new Shape(base[0] - radius, base[1], base[2] - radius, base[0] + radius, base[1] + height - 1, base[2] + radius, (x, y, z) -> within(x - base[0], 0, z - base[2], radius) ? 0 : EMPTY);
    }

    private static boolean within(int x, int y, int z, int radius)
    {
        // Half a block more than the radius, or the outermost cells would be four lone spikes.
        double reach = radius + 0.5;
        return (double) x * x + (double) y * y + (double) z * z <= reach * reach;
    }

    /**
     * @param layers
     *            block indices as [y][z][x]; rows may differ in length
     */
    static Shape pattern(int[] corner, int[][][] layers)
    {
        int depth = 1;
        int width = 1;
        for (int[][] layer : layers)
        {
            depth = Math.max(depth, layer.length);
            for (int[] row : layer)
                width = Math.max(width, row.length);
        }
        return new Shape(corner[0], corner[1], corner[2], corner[0] + width - 1, corner[1] + layers.length - 1, corner[2] + depth - 1, (x, y, z) ->
        {
            int[][] layer = layers[y - corner[1]];
            if (z - corner[2] >= layer.length)
                return EMPTY;
            int[] row = layer[z - corner[2]];
            return x - corner[0] < row.length ? row[x - corner[0]] : EMPTY;
        });
    }

    /** One shape per block, because a diagonal's bounding box is mostly empty. */
    static List<Shape> line(int[] from, int[] to)
    {
        int steps = Math.max(Math.abs(to[0] - from[0]), Math.max(Math.abs(to[1] - from[1]), Math.abs(to[2] - from[2])));
        List<Shape> cells = new ArrayList<>(steps + 1);
        for (int step = 0; step <= steps; step++)
        {
            double part = steps == 0 ? 0 : (double) step / steps;
            int[] cell = new int[3];
            for (int axis = 0; axis < 3; axis++)
                cell[axis] = from[axis] + (int) Math.round((to[axis] - from[axis]) * part);
            cells.add(box(cell, cell));
        }
        return cells;
    }

    /** Only the cells with an empty neighbour. */
    Shape hollow()
    {
        return shell(true);
    }

    /** Only the cells with an empty neighbour to the side: no floor and no ceiling. */
    Shape walls()
    {
        return shell(false);
    }

    private Shape shell(boolean vertical)
    {
        return new Shape(minX, minY, minZ, maxX, maxY, maxZ, (x, y, z) ->
        {
            boolean inside = at(x - 1, y, z) != EMPTY && at(x + 1, y, z) != EMPTY && at(x, y, z - 1) != EMPTY && at(x, y, z + 1) != EMPTY
                && (!vertical || at(x, y - 1, z) != EMPTY && at(x, y + 1, z) != EMPTY);
            return inside ? EMPTY : cells.at(x, y, z);
        });
    }

    Shape moved(int x, int y, int z)
    {
        return new Shape(minX + x, minY + y, minZ + z, maxX + x, maxY + y, maxZ + z, (cellX, cellY, cellZ) -> cells.at(cellX - x, cellY - y, cellZ - z));
    }

    /**
     * Mirrors, then turns clockwise as seen from above, which is the order Minecraft uses. The
     * lowest corner stays where it is.
     */
    Shape turned(boolean flipX, boolean flipZ, int quarters)
    {
        int width = maxX - minX;
        int depth = maxZ - minZ;
        boolean sideways = quarters % 2 != 0;
        return new Shape(minX, minY, minZ, minX + (sideways ? depth : width), maxY, minZ + (sideways ? width : depth), (x, y, z) ->
        {
            int right = x - minX;
            int down = z - minZ;
            int fromX = switch (quarters)
            {
                case 1 -> down;
                case 2 -> width - right;
                case 3 -> width - down;
                default -> right;
            };
            int fromZ = switch (quarters)
            {
                case 1 -> depth - right;
                case 2 -> depth - down;
                case 3 -> right;
                default -> down;
            };
            return cells.at(minX + (flipX ? width - fromX : fromX), y, minZ + (flipZ ? depth - fromZ : fromZ));
        });
    }

    /** Where {@link #turned} takes a point, relative to the lowest corner. */
    double[] turnPoint(double x, double z, boolean flipX, boolean flipZ, int quarters)
    {
        double width = maxX - minX + 1;
        double depth = maxZ - minZ + 1;
        double fromX = flipX ? width - (x - minX) : x - minX;
        double fromZ = flipZ ? depth - (z - minZ) : z - minZ;
        return switch (quarters)
        {
            case 1 -> new double[]{depth - fromZ, fromX};
            case 2 -> new double[]{width - fromX, depth - fromZ};
            case 3 -> new double[]{fromZ, width - fromX};
            default -> new double[]{fromX, fromZ};
        };
    }

    int at(int x, int y, int z)
    {
        return x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ ? EMPTY : cells.at(x, y, z);
    }

    /** The size of the bounding box, which is what an edit has to walk through. */
    long volume()
    {
        return (maxX - minX + 1L) * (maxY - minY + 1L) * (maxZ - minZ + 1L);
    }

    int longestSide()
    {
        return Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ)) + 1;
    }
}
