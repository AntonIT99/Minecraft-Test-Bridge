package dev.testbridge.internal;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FormationTest
{
    @Test
    void nobodyStandsOnAnybody()
    {
        for (Formation formation : Formation.values())
            for (int count : new int[]{1, 2, 3, 7, 13, 60})
            {
                double[][] slots = formation.slots(count, 2);
                assertEquals(count, slots.length);
                double right = 0;
                double forward = 0;
                for (int first = 0; first < count; first++)
                {
                    right += slots[first][0];
                    forward += slots[first][1];
                    for (int second = 0; second < first; second++)
                        assertTrue(Math.hypot(slots[first][0] - slots[second][0], slots[first][1] - slots[second][1]) > 1.5, formation + " of " + count);
                }
                assertEquals(0, right, 1e-6);
                assertEquals(0, forward, 1e-6);
            }
    }

    @Test
    void theFirstStandInFront()
    {
        assertArrayEquals(new double[][]{{0, 1}, {-1, -0.5}, {1, -0.5}}, roundedToHalves(Formation.WEDGE.slots(3, 1.5)));
        double[][] line = Formation.LINE.slots(14, 1);
        assertEquals(1, line[0][1] - line[13][1], 1e-6);
    }

    private static double[][] roundedToHalves(double[][] slots)
    {
        for (double[] slot : slots)
            for (int axis = 0; axis < 2; axis++)
                slot[axis] = Math.rint(slot[axis] * 2) / 2 + 0.0;
        return slots;
    }
}
