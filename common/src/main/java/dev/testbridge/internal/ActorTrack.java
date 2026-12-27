package dev.testbridge.internal;

import java.util.ArrayList;
import java.util.List;

/**
 * Where an actor is at any moment. Computed from the time alone rather than walked step by step, so
 * that a scene plays the same each time and can start in the middle.
 */
final class ActorTrack
{
    /**
     * @param directionX
     *            where it is heading, or 0 for both while it stands
     */
    record Place(double x, double y, double z, double directionX, double directionZ)
    {
        boolean isMoving()
        {
            return directionX != 0 || directionZ != 0;
        }
    }

    /** Points passed at a steady speed. A jump to another place is a leg of no duration. */
    private record Leg(double start, double end, List<double[]> points, double length)
    {}

    static final double JUMP_SECONDS = 0.6;
    private static final double JUMP_HEIGHT = 1.2;

    private final double[] first;
    private final List<Leg> legs = new ArrayList<>();
    private final List<Double> jumps = new ArrayList<>();

    ActorTrack(double[] first)
    {
        this.first = first;
    }

    void teleport(double time, double[] to)
    {
        legs.add(new Leg(time, time, List.of(to, to), 0));
    }

    /** @return when it arrives. Walks have to be added in the order of their time. */
    double walk(double time, List<double[]> to, double blocksPerSecond, double seconds)
    {
        Place from = at(time);
        List<double[]> points = new ArrayList<>();
        points.add(new double[]{from.x(), from.y(), from.z()});
        points.addAll(to);
        double length = 0;
        for (int index = 1; index < points.size(); index++)
            length += CameraPath.distance(points.get(index - 1), points.get(index));
        double end = time + (seconds > 0 ? seconds : length / blocksPerSecond);
        legs.add(new Leg(time, end, points, length));
        return end;
    }

    /** Whether it was teleported during this time. */
    boolean cuts(double from, double to)
    {
        return legs.stream().anyMatch(leg -> leg.length() == 0 && leg.start() > from && leg.start() <= to);
    }

    /** Which way it walked last, or {@code null} if it did not since it was put where it is. */
    double[] heading(double time)
    {
        double[] heading = null;
        for (Leg leg : legs)
            if (leg.start() <= time)
            {
                heading = leg.length() == 0 ? null : heading;
                for (int index = 1; index < leg.points().size(); index++)
                {
                    double x = leg.points().get(index)[0] - leg.points().get(index - 1)[0];
                    double z = leg.points().get(index)[2] - leg.points().get(index - 1)[2];
                    if (x != 0 || z != 0)
                        heading = new double[]{x, z};
                }
            }
        return heading;
    }

    void jump(double time)
    {
        jumps.add(time);
    }

    double height(double time)
    {
        for (double start : jumps)
        {
            double share = (time - start) / JUMP_SECONDS;
            if (share > 0 && share < 1)
                return 4 * JUMP_HEIGHT * share * (1 - share);
        }
        return 0;
    }

    /** A new walk begins wherever the one before has got to. */
    Place at(double time)
    {
        Leg leg = null;
        for (Leg next : legs)
            if (next.start() <= time)
                leg = next;
        if (leg == null)
            return new Place(first[0], first[1], first[2], 0, 0);
        double[] last = leg.points().get(leg.points().size() - 1);
        if (time >= leg.end() || leg.length() < 1.0E-9)
            return new Place(last[0], last[1], last[2], 0, 0);
        double left = leg.length() * (time - leg.start()) / (leg.end() - leg.start());
        for (int index = 1; index < leg.points().size(); index++)
        {
            double[] from = leg.points().get(index - 1);
            double[] to = leg.points().get(index);
            double length = CameraPath.distance(from, to);
            if (left <= length && length > 1.0E-9)
            {
                double share = left / length;
                return new Place(from[0] + (to[0] - from[0]) * share, from[1] + (to[1] - from[1]) * share, from[2] + (to[2] - from[2]) * share, to[0] - from[0], to[2] - from[2]);
            }
            left -= length;
        }
        return new Place(last[0], last[1], last[2], 0, 0);
    }
}
