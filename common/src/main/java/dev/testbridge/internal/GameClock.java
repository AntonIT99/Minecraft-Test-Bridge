package dev.testbridge.internal;

import net.minecraft.Util;
import net.minecraft.util.TimeSource;

/**
 * The clock Minecraft goes by, taken over while a video is recorded. Client and integrated server
 * both ask {@link Util#timeSource} when their next tick is due, so with this clock standing still
 * the game does too, however long a frame takes to draw and to encode.
 *
 * <p>
 * Afterwards it runs on from where it stands instead of jumping back to the real time. The server
 * would take a jump for lag and hurry through all the ticks it believes to have missed.
 */
final class GameClock
{
    private static TimeSource.NanoTimeSource real;
    private static volatile long offset;
    private static volatile long now;
    private static boolean held;

    private GameClock()
    {}

    /** @return the time at which it stands, in nanoseconds */
    static synchronized long hold()
    {
        if (held)
            throw new IllegalStateException("The clock is held already");
        if (real == null)
            real = Util.timeSource;
        now = real.getAsLong() + offset;
        held = true;
        Util.timeSource = () -> now;
        return now;
    }

    static void set(long nanos)
    {
        now = nanos;
    }

    static synchronized void release()
    {
        if (!held)
            return;
        held = false;
        offset = now - real.getAsLong();
        Util.timeSource = () -> real.getAsLong() + offset;
    }
}
