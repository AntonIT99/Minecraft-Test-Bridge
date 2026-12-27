package dev.testbridge.internal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ShapeTest
{
    @Test
    void boxesTakeTheirCornersInAnyOrder()
    {
        Shape box = Shape.box(new int[]{3, 5, -1}, new int[]{1, 3, 1});
        assertEquals(27, count(box));
        assertEquals(26, count(box.hollow()));
        assertEquals(24, count(box.walls()));
        assertEquals(0, box.at(2, 3, 0));
        assertEquals(Shape.EMPTY, box.at(0, 3, 0));
    }

    @Test
    void roundShapesAreRound()
    {
        int[] center = {10, 0, 10};
        assertEquals(1, count(Shape.sphere(center, 0)));
        assertEquals(19, count(Shape.sphere(center, 1)));
        assertEquals(18, count(Shape.sphere(center, 1).hollow()));
        assertEquals(9 * 4, count(Shape.cylinder(center, 1, 4)));
        assertEquals(8 * 4, count(Shape.cylinder(center, 1, 4).walls()));
        assertEquals(3, Shape.cylinder(center, 1, 4).maxY());
    }

    @Test
    void linesReachBothEnds()
    {
        List<Shape> line = Shape.line(new int[]{0, 0, 0}, new int[]{-4, 2, 0});
        assertEquals(5, line.size());
        assertEquals(0, line.get(0).minX());
        assertEquals(-4, line.get(4).minX());
        assertEquals(2, line.get(4).minY());
        assertEquals(1, Shape.line(new int[]{1, 1, 1}, new int[]{1, 1, 1}).size());
    }

    @Test
    void patternsMayHaveUnevenRows()
    {
        Shape pattern = Shape.pattern(new int[]{0, 64, 0}, new int[][][]{{{0, 1, 0}, {1}}, {{Shape.EMPTY, 1}}});
        assertEquals(1, pattern.at(1, 64, 0));
        assertEquals(1, pattern.at(0, 64, 1));
        assertEquals(Shape.EMPTY, pattern.at(1, 64, 1));
        assertEquals(Shape.EMPTY, pattern.at(0, 65, 0));
        assertEquals(1, pattern.at(1, 65, 0));
        assertEquals(5, count(pattern));
    }

    @Test
    void repeatedValuesAreWrittenOnce()
    {
        assertEquals("0*3 7 0", AreaReader.runs(new int[]{9, 0, 0, 0, 7, 0, 9}, 1, 5));
    }

    private static int count(Shape shape)
    {
        int count = 0;
        for (int x = shape.minX(); x <= shape.maxX(); x++)
            for (int y = shape.minY(); y <= shape.maxY(); y++)
                for (int z = shape.minZ(); z <= shape.maxZ(); z++)
                    if (shape.at(x, y, z) != Shape.EMPTY)
                        count++;
        return count;
    }
}
