package dev.testbridge.internal;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import dev.testbridge.api.StateBuilder;

/**
 * A video that is being written, on a thread of its own. The mp4 comes from ffmpeg, if the player has
 * it installed; an encoder of our own would be a library in everyone's game.
 */
final class VideoFile
{
    /** Pictures come as OpenGL gives them: RGBA, the bottom row first. */
    interface Encoder
    {
        void add(byte[] rgba) throws IOException;

        void finish() throws IOException;
    }

    /** Enough to keep drawing and encoding busy at once, and no more, at up to 33 MB each. */
    private static final int BUFFERS = 3;
    private static final ByteBuffer END = ByteBuffer.allocate(0);
    private static final long FINISH_SECONDS = 120;

    private final Path file;
    private final int framesPerSecond;
    private final int frameBytes;
    private final int expectedFrames;
    private final Encoder encoder;
    private final BlockingQueue<ByteBuffer> empty = new ArrayBlockingQueue<>(BUFFERS);
    private final BlockingQueue<ByteBuffer> full = new ArrayBlockingQueue<>(BUFFERS + 1);
    private volatile int written;
    private volatile String error;
    private volatile boolean closed;
    private volatile boolean done;

    /**
     * @param ffmpeg
     *            from {@link #ffmpeg()}, or {@code null} to write an avi
     */
    VideoFile(Path file, Path ffmpeg, int width, int height, int framesPerSecond, int expectedFrames)
    {
        this.file = file;
        this.framesPerSecond = framesPerSecond;
        this.expectedFrames = expectedFrames;
        frameBytes = width * height * 4;
        try
        {
            Files.createDirectories(file.getParent());
            encoder = ffmpeg == null ? new AviFile(file, width, height, framesPerSecond) : new Ffmpeg(ffmpeg, file, width, height, framesPerSecond);
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not start the video: " + failure.getMessage(), failure);
        }
        for (int count = 0; count < BUFFERS; count++)
            empty.add(ByteBuffer.allocateDirect(frameBytes));
        Thread thread = new Thread(this::write, "testbridge-video");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Only where the player's PATH says. Left to itself, Windows would look in the game's folder first.
     *
     * @return {@code null} if it is not installed
     */
    static Path ffmpeg()
    {
        String path = System.getenv("PATH");
        if (path == null)
            return null;
        String name = File.separatorChar == '\\' ? "ffmpeg.exe" : "ffmpeg";
        for (String folder : path.split(File.pathSeparator))
            try
            {
                Path candidate = Path.of(folder.replace("\"", "")).resolve(name);
                if (candidate.isAbsolute() && Files.isRegularFile(candidate) && Files.isExecutable(candidate))
                    return candidate;
            }
            catch (RuntimeException notAPath)
            {
                // A broken entry in PATH is not ours to report.
            }
        return null;
    }

    /** @return a buffer for the next picture, or {@code null} while all are still being encoded */
    ByteBuffer poll()
    {
        ByteBuffer buffer = empty.poll();
        if (buffer != null)
            buffer.clear();
        return buffer;
    }

    void add(ByteBuffer picture)
    {
        full.add(picture);
    }

    /** No more pictures will come. What is there is still written. */
    void close()
    {
        if (!closed)
        {
            closed = true;
            full.add(END);
        }
    }

    boolean hasFailed()
    {
        return error != null;
    }

    private void write()
    {
        byte[] bytes = new byte[frameBytes];
        try
        {
            try
            {
                for (ByteBuffer picture = full.take(); picture != END; picture = full.take())
                {
                    picture.rewind();
                    picture.get(bytes);
                    empty.add(picture);
                    encoder.add(bytes);
                    written++;
                }
            }
            finally
            {
                encoder.finish();
            }
        }
        catch (IOException | RuntimeException failure)
        {
            error = String.valueOf(failure.getMessage());
        }
        catch (InterruptedException interrupted)
        {
            Thread.currentThread().interrupt();
            error = "Interrupted";
        }
        done = true;
    }

    void write(StateBuilder json)
    {
        json.put("file", file.toString());
        json.put("status", error != null ? "failed" : done ? written < expectedFrames ? "saved, but not to the end" : "saved" : closed ? "finishing" : "recording");
        json.put("secondsWritten", Math.round(100.0 * written / framesPerSecond) / 100.0);
        if (!closed && error == null)
            json.put("percent", Math.min(100, 100L * written / Math.max(1, expectedFrames)));
        if (error != null)
            json.put("error", error);
    }

    private static final class Ffmpeg implements Encoder
    {
        private final Process process;
        private final OutputStream pictures;
        private final Path log;

        private Ffmpeg(Path program, Path file, int width, int height, int framesPerSecond) throws IOException
        {
            log = Files.createTempFile("testbridge-ffmpeg", ".log");
            process = new ProcessBuilder(List.of(program.toString(), "-hide_banner", "-loglevel", "error", "-y", "-f", "rawvideo", "-pix_fmt", "rgb0", "-s", width + "x" + height, "-r",
                String.valueOf(framesPerSecond), "-i", "-", "-vf", "vflip,scale=out_color_matrix=bt709:out_range=tv,format=yuv420p", "-c:v", "libx264", "-preset", "fast", "-crf", "17", "-colorspace",
                "bt709", "-color_primaries", "bt709", "-color_trc", "bt709", "-movflags", "+faststart", file.toString())).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(log.toFile())
                .start();
            pictures = process.getOutputStream();
        }

        @Override
        public void add(byte[] rgba) throws IOException
        {
            pictures.write(rgba);
        }

        @Override
        public void finish() throws IOException
        {
            try
            {
                try
                {
                    pictures.close();
                }
                catch (IOException gone)
                {
                    // It has ended by itself, and its log says why.
                }
                if (!process.waitFor(FINISH_SECONDS, TimeUnit.SECONDS))
                {
                    process.destroyForcibly();
                    throw new IOException("ffmpeg did not finish");
                }
                if (process.exitValue() != 0)
                    throw new IOException("ffmpeg failed: " + Files.readString(log).strip());
            }
            catch (InterruptedException interrupted)
            {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Interrupted");
            }
            finally
            {
                Files.deleteIfExists(log);
            }
        }
    }
}
