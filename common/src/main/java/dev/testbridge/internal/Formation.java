package dev.testbridge.internal;

/** Where the members of a squad stand relative to its middle. Free of Minecraft types, so it can be tested. */
enum Formation
{
    /** Ranks of up to twelve, side by side. */
    LINE, COLUMN, BLOCK, WEDGE, CIRCLE, LOOSE;

    private static final int LINE_WIDTH = 12;
    private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));

    /**
     * @return for each member, front ranks first, how far to the right and how far forward it stands
     */
    double[][] slots(int count, double spacing)
    {
        double[][] slots = switch (this)
        {
            case LINE -> ranks(count, LINE_WIDTH);
            case COLUMN -> ranks(count, 2);
            case BLOCK -> ranks(count, (int) Math.ceil(Math.sqrt(count)));
            case WEDGE -> wedge(count);
            case CIRCLE -> circle(count);
            case LOOSE -> loose(count);
        };
        double right = 0;
        double forward = 0;
        for (double[] slot : slots)
        {
            right += slot[0] / count;
            forward += slot[1] / count;
        }
        for (double[] slot : slots)
        {
            slot[0] = (slot[0] - right) * spacing;
            slot[1] = (slot[1] - forward) * spacing;
        }
        return slots;
    }

    private static double[][] ranks(int count, int width)
    {
        double[][] slots = new double[count][];
        for (int index = 0; index < count; index++)
        {
            int rank = index / width;
            // The last rank may be shorter; it stands in the middle.
            int inRank = Math.min(width, count - rank * width);
            slots[index] = new double[]{index % width - (inRank - 1) / 2.0, -rank};
        }
        return slots;
    }

    private static double[][] wedge(int count)
    {
        double[][] slots = new double[count][];
        for (int index = 0, rank = 0; index < count; rank++)
            for (int place = 0; place <= rank && index < count; place++, index++)
                slots[index] = new double[]{place - rank / 2.0, -rank};
        return slots;
    }

    private static double[][] circle(int count)
    {
        double[][] slots = new double[count][];
        double radius = count == 1 ? 0 : 0.5 / Math.sin(Math.PI / count);
        for (int index = 0; index < count; index++)
        {
            double angle = 2 * Math.PI * index / count;
            slots[index] = new double[]{radius * Math.sin(angle), radius * Math.cos(angle)};
        }
        return slots;
    }

    /** A sunflower's pattern: even, but without rows. */
    private static double[][] loose(int count)
    {
        double[][] slots = new double[count][];
        for (int index = 0; index < count; index++)
        {
            double radius = Math.sqrt(index + 0.5) * 0.9;
            slots[index] = new double[]{radius * Math.sin(index * GOLDEN_ANGLE), radius * Math.cos(index * GOLDEN_ANGLE)};
        }
        return slots;
    }
}
