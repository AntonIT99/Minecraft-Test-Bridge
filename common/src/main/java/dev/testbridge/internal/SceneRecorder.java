package dev.testbridge.internal;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * Films a scene frame by frame instead of as it plays: the {@link GameClock} moves on by one frame of
 * the video only once the last one is in the file and the server has done its ticks. So the video
 * runs smoothly even where the game cannot, and nothing in it depends on how fast the computer is.
 *
 * <p>
 * Everything here runs on the client thread, which draws the frames.
 */
final class SceneRecorder
{
    private static final long TICK_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    /** For terrain that changed, such as by an explosion. In a battle some part always waits. */
    private static final long TERRAIN_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(100);
    private static final long STUCK_NANOS = TimeUnit.SECONDS.toNanos(30);
    private static final int UNLIMITED = 260;

    private final Minecraft game = Minecraft.getInstance();
    private final Performance performance;
    private final VideoFile video;
    private final int width;
    private final int height;
    private final int framesPerSecond;
    private final long frames;
    private final double guiScale;
    private final long began;
    private final int firstTick;
    private long frame;
    private long lastFrame = System.nanoTime();
    private boolean ended;

    SceneRecorder(Performance performance, VideoFile video, int width, int height, int framesPerSecond, long frames)
    {
        this.performance = performance;
        this.video = video;
        this.width = width;
        this.height = height;
        this.framesPerSecond = framesPerSecond;
        this.frames = frames;
        Window window = game.getWindow();
        // Subtitles take up as much of the picture as they do in the window.
        guiScale = Math.max(1, Math.round(window.getGuiScale() * height / Math.max(1, window.getHeight())));
        window.setFramerateLimit(UNLIMITED);
        window.updateVsync(false);
        // Sounds would play at their own speed, to a picture that does not.
        game.getSoundManager().updateSourceVolume(SoundSource.MASTER, 0);
        applySize();
        firstTick = performance.ticks();
        began = GameClock.hold();
    }

    private void applySize()
    {
        if (ended)
            return;
        Window window = game.getWindow();
        window.setWidth(width);
        window.setHeight(height);
        game.resizeDisplay();
        window.setGuiScale(guiScale);
        if (game.screen != null)
            game.screen.resize(game, window.getGuiScaledWidth(), window.getGuiScaledHeight());
    }

    /** With a frame of the scene complete in the main render target. */
    void drawn()
    {
        if (ended)
            return;
        RenderTarget target = game.getMainRenderTarget();
        if (target.width != width || target.height != height)
        {
            // The window was resized. Not from in here, where it is being drawn.
            game.tell(this::applySize);
            return;
        }
        long now = System.nanoTime();
        if (video.hasFailed() || now - lastFrame > STUCK_NANOS)
        {
            performance.problem(video.hasFailed() ? "The video could not be written" : "Recording ended: the server did not go on for 30 s");
            game.tell(performance::leaveView);
            return;
        }
        long passed = frame * 1_000_000_000L / framesPerSecond;
        boolean ready = performance.ticks() - firstTick >= passed / TICK_NANOS && (GameVersion.isTerrainDrawn(game) || now - lastFrame > TERRAIN_WAIT_NANOS);
        ByteBuffer picture = ready && frame < frames ? video.poll() : null;
        if (!ready || frame < frames && picture == null)
        {
            // The same moment is drawn again until everyone is there; leave the processor to them.
            LockSupport.parkNanos(500_000);
            return;
        }
        if (picture != null)
        {
            read(target, picture);
            video.add(picture);
        }
        frame++;
        lastFrame = now;
        GameClock.set(began + frame * 1_000_000_000L / framesPerSecond);
        // It sleeps until its next tick by a clock it does not know to stand still.
        LockSupport.unpark(performance.server().getRunningThread());
    }

    private static void read(RenderTarget target, ByteBuffer picture)
    {
        RenderSystem.bindTexture(target.getColorTextureId());
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
        GL11.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 0);
        GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, picture);
    }

    void end()
    {
        if (ended)
            return;
        ended = true;
        GameClock.release();
        video.close();
        Window window = game.getWindow();
        window.setFramerateLimit(game.options.framerateLimit().get());
        window.updateVsync(game.options.enableVsync().get());
        game.getSoundManager().updateSourceVolume(SoundSource.MASTER, game.options.getSoundSourceVolume(SoundSource.MASTER));
        // Later, because this is called while the screens change.
        game.tell(() ->
        {
            int[] realWidth = new int[1];
            int[] realHeight = new int[1];
            GLFW.glfwGetFramebufferSize(window.getWindow(), realWidth, realHeight);
            // Both are 0 while it is minimized; the game hears of its size when it comes back.
            window.setWidth(Math.max(1, realWidth[0]));
            window.setHeight(Math.max(1, realHeight[0]));
            game.resizeDisplay();
        });
    }
}
