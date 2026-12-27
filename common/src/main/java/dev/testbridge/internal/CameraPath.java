package dev.testbridge.internal;

import java.util.List;

/** A smooth way through points, along with where the camera looks, its field of view and its roll. */
final class CameraPath
{
    /**
     * @param lookAt
     *            {@code null} where the camera follows something that moves
     */
    record Point(double[] position, double[] lookAt, double fov, double roll)
    {}

    private static final int SAMPLES = 40;

    private final List<Point> points;
    /** How far along the way each sample is, from 0 to 1. */
    private final double[] progress;

    CameraPath(List<Point> points)
    {
        this.points = List.copyOf(points);
        progress = new double[(points.size() - 1) * SAMPLES + 1];
        Point before = at(0);
        for (int index = 1; index < progress.length; index++)
        {
            Point here = at((double) index / SAMPLES);
            // A camera that stays in one place still takes its time to turn and zoom. The larger one
            // counts, not the sum, or it would slow down wherever a zoom sets in.
            double turn = 0.1 * Math.abs(here.fov() - before.fov()) + 0.1 * Math.abs(here.roll() - before.roll());
            if (here.lookAt() != null)
                turn += 0.25 * distance(before.lookAt(), here.lookAt());
            double step = Math.max(distance(before.position(), here.position()), turn);
            progress[index] = progress[index - 1] + step;
            before = here;
        }
        double length = progress[progress.length - 1];
        for (int index = 0; index < progress.length; index++)
            progress[index] = length < 1.0E-9 ? 0 : progress[index] / length;
    }

    List<Point> points()
    {
        return points;
    }

    /**
     * @param share
     *            how much of the way is behind, from 0 to 1; equal shares are equally long
     */
    Point along(double share)
    {
        double wanted = Math.max(0, Math.min(1, share));
        int low = 0;
        int high = progress.length - 1;
        while (high - low > 1)
        {
            int middle = (low + high) / 2;
            if (progress[middle] <= wanted)
                low = middle;
            else
                high = middle;
        }
        double width = high == low ? 0 : progress[high] - progress[low];
        return at((low + (width < 1.0E-12 ? 0 : (wanted - progress[low]) / width)) / SAMPLES);
    }

    private Point at(double place)
    {
        int last = points.size() - 1;
        if (last == 0)
            return points.get(0);
        int index = (int) Math.min(Math.floor(place), last - 1);
        double share = place - index;
        Point from = points.get(index);
        Point to = points.get(index + 1);
        Point before = points.get(Math.max(index - 1, 0));
        Point after = points.get(Math.min(index + 2, last));
        double[] lookAt = from.lookAt() == null || to.lookAt() == null
            ? null
            : curve(before.lookAt() == null ? from.lookAt() : before.lookAt(), from.lookAt(), to.lookAt(), after.lookAt() == null ? to.lookAt() : after.lookAt(), share);
        return new Point(curve(before.position(), from.position(), to.position(), after.position(), share), lookAt, from.fov() + (to.fov() - from.fov()) * share,
            from.roll() + (to.roll() - from.roll()) * share);
    }

    /**
     * Catmull-Rom with tangents fitted to the distances between the points. With equal tangents a
     * short step after a long one makes the camera shoot past and come back.
     */
    private static double[] curve(double[] before, double[] from, double[] to, double[] after, double share)
    {
        double here = Math.sqrt(distance(from, to));
        double[] result = new double[3];
        if (here < 1.0E-6)
            return from.clone();
        double earlier = Math.sqrt(distance(before, from));
        double later = Math.sqrt(distance(to, after));
        double square = share * share;
        double cube = square * share;
        for (int axis = 0; axis < 3; axis++)
        {
            double chord = to[axis] - from[axis];
            double start = earlier < 1.0E-6 ? chord : here * ((from[axis] - before[axis]) / earlier - (to[axis] - before[axis]) / (earlier + here) + chord / here);
            double end = later < 1.0E-6 ? chord : here * (chord / here - (after[axis] - from[axis]) / (here + later) + (after[axis] - to[axis]) / later);
            result[axis] = (2 * cube - 3 * square + 1) * from[axis] + (cube - 2 * square + share) * start + (3 * square - 2 * cube) * to[axis] + (cube - square) * end;
        }
        return result;
    }

    static double distance(double[] from, double[] to)
    {
        return Math.sqrt((from[0] - to[0]) * (from[0] - to[0]) + (from[1] - to[1]) * (from[1] - to[1]) + (from[2] - to[2]) * (from[2] - to[2]));
    }
}
