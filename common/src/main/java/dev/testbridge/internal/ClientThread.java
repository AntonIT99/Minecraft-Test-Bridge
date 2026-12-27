package dev.testbridge.internal;

import net.minecraft.client.Minecraft;

import java.util.function.Supplier;

/**
 * Runs work on the client thread and waits for it.
 *
 * <p>
 * Every handler that touches the game goes through here. Reading {@code Minecraft.player} straight
 * from an HTTP thread is the mistake that makes a bridge like this flaky rather than broken: it
 * usually works, and tears on the frames where it matters.
 */
public final class ClientThread
{
    private ClientThread()
    {}

    /**
     * Hands {@code task} to the client thread and waits for its result.
     *
     * <p>
     * The task is queued and runs between two frames. The client drains its task queue even while
     * a single-player game is paused, so an unfocused window slows a call down but does not hang
     * it — a driven development client turns that pause off for this reason.
     *
     * @throws BridgeException
     *             when the task throws, or does not finish in time
     */
    public static <T> T call(Supplier<T> task, long timeoutMillis)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null)
            throw new BridgeException(503, "The client is not up yet");

        return GameThread.call(minecraft, "client", task, timeoutMillis);
    }

    /**
     * As {@link #call}, for work with no result.
     */
    public static void run(Runnable task, long timeoutMillis)
    {
        call(() ->
        {
            task.run();
            return Boolean.TRUE;
        }, timeoutMillis);
    }
}
