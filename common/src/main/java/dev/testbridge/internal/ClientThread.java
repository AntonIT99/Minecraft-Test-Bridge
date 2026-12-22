package dev.testbridge.internal;

import net.minecraft.client.Minecraft;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
     * it — see {@link BridgeLifecycle} for why the bridge still turns the pause off.
     *
     * @throws BridgeException
     *             when the task throws, or does not finish in time
     */
    public static <T> T call(Supplier<T> task, long timeoutMillis)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null)
            throw new BridgeException(503, "The client is not up yet");

        CompletableFuture<T> future = minecraft.submit(task);
        try
        {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException exception)
        {
            future.cancel(false);
            throw new BridgeException(504, "The client thread did not answer within " + timeoutMillis + " ms");
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while waiting for the client thread");
        }
        catch (ExecutionException exception)
        {
            Throwable cause = exception.getCause() == null ? exception : exception.getCause();
            if (cause instanceof BridgeException bridgeException)
                throw bridgeException;
            if (cause instanceof IllegalArgumentException)
                throw new BridgeException(400, cause.getMessage(), cause);
            throw new BridgeException(500, cause.getClass().getSimpleName() + ": " + cause.getMessage(), cause);
        }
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
