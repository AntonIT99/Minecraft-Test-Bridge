package dev.testbridge.internal;

import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import net.minecraft.client.Minecraft;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs work from inside {@code Minecraft.tick()} rather than from the client's task queue.
 *
 * <p>
 * Almost everything belongs in {@link ClientThread}, which uses {@code Minecraft.submit(...)}. This
 * class exists for the exception: loading or leaving a world.
 *
 * <p>
 * {@code Minecraft.doWorldLoad} does not return until the integrated server is ready, and while it
 * waits it drives its own {@code runTick(false)} loop. Called from a submitted task, that loop was
 * measured to never finish: the integrated server's first tick stopped making progress and the
 * client span in the wait loop until it was killed. Vanilla reaches the same code from a screen's
 * button handler, which runs inside {@code Minecraft.tick()}, and from there it completes normally.
 * So the bridge calls it from the same place vanilla does.
 *
 * <p>
 * Tick events stop firing while the world loads, which is exactly why only world operations use
 * this queue: a second request queued behind one would wait for the first to finish.
 */
public final class ClientTickQueue
{
    private static final Queue<Runnable> PENDING = new ConcurrentLinkedQueue<>();

    private ClientTickQueue()
    {}

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event)
    {
        // END, the phase that fires after the tick body, is still inside Minecraft.tick() - which
        // is the whole point of this class.
        if (event.phase != TickEvent.Phase.END)
            return;
        Runnable task;
        while ((task = PENDING.poll()) != null)
            task.run();
    }

    /**
     * Queues {@code task} for the next client tick and waits for its result.
     *
     * @throws BridgeException
     *             when the task throws, or does not finish in time
     */
    public static <T> T call(Supplier<T> task, long timeoutMillis)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || !minecraft.isRunning())
            throw new BridgeException(503, "The client is not up yet");

        CompletableFuture<T> future = new CompletableFuture<>();
        PENDING.add(() ->
        {
            try
            {
                future.complete(task.get());
            }
            catch (Throwable failure)
            {
                future.completeExceptionally(failure);
            }
        });

        try
        {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException exception)
        {
            future.cancel(false);
            throw new BridgeException(504, "The client did not finish the task within " + timeoutMillis + " ms");
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while waiting for the client");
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
