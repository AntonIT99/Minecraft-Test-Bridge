package dev.testbridge.internal;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

import java.util.Comparator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Work on a world that is too long for one tick. {@link WorldJobs} runs it in slices. */
abstract class WorldJob
{
    enum Status
    {
        WAITING, RUNNING, DONE, FAILED, CANCELLED
    }

    /**
     * Keeps a chunk loaded for ten seconds after it was last worked on. Without it, a chunk no player
     * is near is saved, unloaded and loaded again between two slices. Measured on 1.20.1: 13 blocks a
     * second.
     */
    private static final TicketType<ChunkPos> TICKET = TicketType.create("testbridge", Comparator.comparingLong(ChunkPos::toLong), 200);

    final MinecraftServer server;
    private long heldChunk = ChunkPos.INVALID_CHUNK_POS;
    private final CountDownLatch finished = new CountDownLatch(1);
    private volatile Status status = Status.WAITING;
    private volatile String error;
    private volatile boolean cancelled;

    WorldJob(MinecraftServer server)
    {
        this.server = server;
    }

    /**
     * Works until the deadline, on the server thread. Whatever it does at once may take longer, such
     * as generating a chunk.
     *
     * @return whether everything is done
     */
    abstract boolean step(long deadlineNanos);

    /** To be called before touching a block. */
    final void hold(ServerLevel level, int x, int z)
    {
        long chunk = ChunkPos.asLong(x >> 4, z >> 4);
        if (chunk == heldChunk)
            return;
        heldChunk = chunk;
        // The neighbours as well, for the blocks along the edge that get joined up.
        ChunkPos pos = new ChunkPos(chunk);
        level.getChunkSource().addRegionTicket(TICKET, pos, 1, pos);
    }

    /** Called before every slice, so that the chunk a long job lingers in is held again. */
    final void renewHold()
    {
        heldChunk = ChunkPos.INVALID_CHUNK_POS;
    }

    static boolean timeLeft(long deadlineNanos)
    {
        return System.nanoTime() - deadlineNanos < 0;
    }

    void started()
    {
        status = Status.RUNNING;
    }

    void finish(Status outcome, String message)
    {
        error = message;
        status = outcome;
        finished.countDown();
    }

    void cancel()
    {
        cancelled = true;
    }

    boolean isCancelled()
    {
        return cancelled;
    }

    Status status()
    {
        return status;
    }

    String error()
    {
        return error;
    }

    /** @return whether it has ended, however it did */
    boolean await(long millis)
    {
        try
        {
            return finished.await(millis, TimeUnit.MILLISECONDS);
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while waiting for the world");
        }
    }
}
