package dev.testbridge.internal;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

/**
 * The camera of a scene as the thread that answers a tool call uses it. Names client classes, so a
 * dedicated server must not reach it.
 */
final class SceneCamera
{
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final long POLL_MILLIS = 50;
    private static final int SETTLED_POLLS = 3;
    /** The game's camera takes that long to give up the player's eye height. */
    private static final long MIN_REHEARSAL_MILLIS = 800;
    private static final long MAX_REHEARSAL_MILLIS = 12_000;
    private static final long MAX_PLACE_MILLIS = 3_000;
    private static final long STILL_MILLIS = 600;

    private SceneCamera()
    {}

    /**
     * Takes the player's view, and has the camera visit all shots in the dark. Terrain is only
     * prepared for drawing once it has been in view, so without this it would pop up after each cut.
     */
    static void rehearse(Performance performance, long timeoutMillis)
    {
        SceneView view = ClientThread.call(() -> SceneView.open(performance), timeoutMillis);
        long began = System.nanoTime();
        List<Double> places = new ArrayList<>();
        for (Scene.Shot shot : performance.scene.shots())
            if (shot.end() >= performance.time)
            {
                places.add(shot.start());
                if (shot.path().points().size() > 1)
                {
                    places.add((shot.start() + shot.end()) / 2);
                    places.add(shot.end() - 0.01);
                }
            }
        for (double place : places)
            if (millisSince(began) < MAX_REHEARSAL_MILLIS)
            {
                ClientThread.run(() -> view.rehearse(place), timeoutMillis);
                waitUntilDrawn(view, timeoutMillis);
            }
        ClientThread.run(() -> view.rehearse(performance.time), timeoutMillis);
        waitUntilDrawn(view, timeoutMillis);
        while (millisSince(began) < MIN_REHEARSAL_MILLIS)
            pause();
        ClientThread.run(() -> view.rehearse(-1), timeoutMillis);
    }

    /** After {@link #rehearse}, and before the performance starts. */
    static void record(Performance performance, String format, int height, int framesPerSecond, long timeoutMillis)
    {
        // Encoders want even numbers.
        int width = Math.round(height * 16F / 9) / 2 * 2;
        Path ffmpeg = format.equals("avi") ? null : VideoFile.ffmpeg();
        if (format.equals("mp4") && ffmpeg == null)
            throw new BridgeException(409, "mp4 needs ffmpeg, and it is not in this computer's PATH. Record as avi, or ask the player to install it");
        String name = performance.scene.name() + "-" + LocalDateTime.now().format(FILE_TIME) + (ffmpeg == null ? ".avi" : ".mp4");
        int frames = (int) Math.ceil((performance.scene.duration() - performance.time) * framesPerSecond);
        ClientThread.run(() ->
        {
            Minecraft game = Minecraft.getInstance();
            if (!(game.screen instanceof SceneView view))
                throw new BridgeException(409, "The player ended the scene");
            if (Math.max(width, height) > RenderSystem.maxSupportedTextureSize())
                throw new BridgeException(409, "This computer's graphics cannot draw pictures " + width + " wide");
            VideoFile video = new VideoFile(game.gameDirectory.toPath().toAbsolutePath().normalize().resolve("promptbridge").resolve("videos").resolve(name), ffmpeg, width, height, framesPerSecond,
                frames);
            performance.video = video;
            view.record(new SceneRecorder(performance, video, width, height, framesPerSecond, frames));
        }, timeoutMillis);
    }

    static void close(long timeoutMillis)
    {
        ClientThread.run(() ->
        {
            if (Minecraft.getInstance().screen instanceof SceneView view)
                view.close();
        }, timeoutMillis);
    }

    /**
     * @param seek
     *            brings the performance to a moment, and returns when it is there
     */
    static McpTool.Picture stills(Performance performance, List<Double> times, int width, DoubleConsumer seek, long timeoutMillis)
    {
        int columns = times.size() == 1 ? 1 : times.size() <= 4 ? 2 : 3;
        int rows = (times.size() + columns - 1) / columns;
        NativeImage sheet = null;
        try
        {
            for (int index = 0; index < times.size(); index++)
            {
                seek.accept(times.get(index));
                pause(STILL_MILLIS);
                SceneView view = ClientThread.call(() -> Minecraft.getInstance().screen instanceof SceneView open ? open : null, timeoutMillis);
                if (view == null)
                    throw new BridgeException(409, "The player ended the preview");
                waitUntilDrawn(view, timeoutMillis);
                NativeImage frame = ClientThread.call(() ->
                {
                    GameVersion.drawFrame(Minecraft.getInstance());
                    return Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget());
                }, timeoutMillis);
                try (frame)
                {
                    int cellWidth = Math.min(width, frame.getWidth() * columns) / columns;
                    int cellHeight = Math.max(1, Math.round((float) frame.getHeight() * cellWidth / frame.getWidth()));
                    if (sheet == null)
                        sheet = new NativeImage(cellWidth * columns, cellHeight * rows, true);
                    try (NativeImage cell = new NativeImage(cellWidth, cellHeight, false))
                    {
                        frame.resizeSubRectTo(0, 0, frame.getWidth(), frame.getHeight(), cell);
                        // The window may have been resized since the first one.
                        for (int y = 0; y < Math.min(cellHeight, sheet.getHeight() / rows); y++)
                            for (int x = 0; x < Math.min(cellWidth, sheet.getWidth() / columns); x++)
                                sheet.setPixelRGBA(index % columns * (sheet.getWidth() / columns) + x, index / columns * (sheet.getHeight() / rows) + y, cell.getPixelRGBA(x, y));
                    }
                }
            }
            StringBuilder text = new StringBuilder("At ").append(String.join(", ", times.stream().map(String::valueOf).toList())).append(" s");
            if (times.size() > 1)
                text.append(", row by row");
            if (!performance.problems.isEmpty())
                text.append(". Problems: ").append(String.join("; ", performance.problems));
            return new McpTool.Picture(text.toString(), sheet.asByteArray());
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not encode the picture: " + failure.getMessage(), failure);
        }
        finally
        {
            if (sheet != null)
                sheet.close();
        }
    }

    private static void waitUntilDrawn(SceneView view, long timeoutMillis)
    {
        long began = System.nanoTime();
        int settled = 0;
        while (settled < SETTLED_POLLS && millisSince(began) < MAX_PLACE_MILLIS)
        {
            pause();
            settled = ClientThread.call(() -> !view.isOpen() || view.isDrawn(), timeoutMillis) ? settled + 1 : 0;
        }
    }

    private static long millisSince(long nanos)
    {
        return (System.nanoTime() - nanos) / 1_000_000;
    }

    private static void pause()
    {
        pause(POLL_MILLIS);
    }

    private static void pause(long millis)
    {
        try
        {
            Thread.sleep(millis);
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while preparing the camera");
        }
    }
}
