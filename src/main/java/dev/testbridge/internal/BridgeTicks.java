package dev.testbridge.internal;

import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Counts client ticks, so {@code POST /wait} can mean "let the game run twenty ticks" instead of
 * "sleep a second and hope".
 *
 * <p>
 * This is what makes a screenshot reproducible: after loading a world, a driving script waits for a
 * known number of ticks rather than for a wall-clock guess that is too short on a cold run and
 * wasteful on a warm one.
 */
public final class BridgeTicks
{
    private static final AtomicLong TICKS = new AtomicLong();

    private BridgeTicks()
    {}

    public static long count()
    {
        return TICKS.get();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event)
    {
        // Forge 1.20.1 has one tick event with a phase where 1.21.1 has two event classes. END is
        // the one that fires after the tick, so a tick is counted once it has happened.
        if (event.phase == TickEvent.Phase.END)
            TICKS.incrementAndGet();
    }

    /**
     * Blocks the calling thread until {@code ticks} further client ticks have happened.
     *
     * <p>
     * Must not be called from the client thread, which is why no handler does: it waits for that
     * thread to make progress.
     *
     * @throws BridgeException
     *             on timeout, or when the wait is interrupted
     */
    public static long await(long ticks, long timeoutMillis)
    {
        long target = TICKS.get() + Math.max(0L, ticks);
        long deadline = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (TICKS.get() < target)
        {
            if (System.nanoTime() > deadline)
                throw new BridgeException(504, "Waited " + timeoutMillis + " ms for " + ticks + " ticks; the client reached " + (TICKS.get() - target + ticks));
            try
            {
                Thread.sleep(2L);
            }
            catch (InterruptedException exception)
            {
                Thread.currentThread().interrupt();
                throw new BridgeException(503, "Interrupted while waiting for client ticks");
            }
        }
        return TICKS.get();
    }
}
