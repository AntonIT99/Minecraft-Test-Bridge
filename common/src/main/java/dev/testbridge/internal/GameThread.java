package dev.testbridge.internal;

import net.minecraft.util.thread.BlockableEventLoop;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs work on a game thread and waits for it. Both {@code Minecraft} and {@code MinecraftServer}
 * are event loops, so one method serves either.
 */
public final class GameThread
{
    private GameThread()
    {}

    /**
     * @param name
     *            which thread this is, for the error message
     * @throws BridgeException
     *             when the task throws, or does not finish in time
     */
    public static <T> T call(BlockableEventLoop<?> loop, String name, Supplier<T> task, long timeoutMillis)
    {
        // A loop that is busy with a task queues another one even from its own thread, which would
        // then wait for itself.
        if (loop.isSameThread())
            return task.get();
        CompletableFuture<T> future = loop.submit(task);
        try
        {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException exception)
        {
            future.cancel(false);
            throw new BridgeException(504, "The " + name + " thread did not answer within " + timeoutMillis + " ms");
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while waiting for the " + name + " thread");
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
}
