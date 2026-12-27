package dev.testbridge.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Runs {@link WorldJob}s one after the other, in short slices on the server thread with pauses in
 * between, so the game keeps ticking during a large edit.
 *
 * <p>
 * The slices are ordinary server tasks rather than a tick listener. A single-player game pauses as
 * soon as the player switches to the window the agent is in; it stops ticking then, but still runs
 * its tasks.
 */
final class WorldJobs
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");
    /** A tick has 50 ms for everything. */
    private static final long SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(20);
    private static final long PAUSE_MILLIS = 30;
    /** Generous, because a single cell can make the server generate a chunk. */
    private static final long SLICE_TIMEOUT_MILLIS = 60_000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(task ->
    {
        Thread thread = new Thread(task, "testbridge-world");
        thread.setDaemon(true);
        return thread;
    });

    void submit(WorldJob job)
    {
        worker.execute(() -> run(job));
    }

    private static void run(WorldJob job)
    {
        if (!job.isCancelled())
            job.started();
        try
        {
            while (!job.isCancelled())
            {
                if (GameThread.call(job.server, "server", () -> slice(job), SLICE_TIMEOUT_MILLIS))
                {
                    job.finish(WorldJob.Status.DONE, null);
                    return;
                }
                Thread.sleep(PAUSE_MILLIS);
            }
            job.finish(WorldJob.Status.CANCELLED, null);
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            job.finish(WorldJob.Status.FAILED, "Interrupted");
        }
        catch (RuntimeException failure)
        {
            // A slice that timed out may still be waiting for its turn; this makes it do nothing.
            job.cancel();
            if (!(failure instanceof BridgeException expected) || expected.status() >= 500)
                LOGGER.warn("Work on the world failed", failure);
            job.finish(WorldJob.Status.FAILED, failure.getMessage());
        }
    }

    private static boolean slice(WorldJob job)
    {
        // A stopped server runs its tasks on the calling thread, where touching the world is unsafe.
        if (!job.server.isRunning() || !job.server.isSameThread())
            throw new BridgeException(409, "The world was closed");
        job.renewHold();
        return !job.isCancelled() && job.step(System.nanoTime() + SLICE_NANOS);
    }
}
