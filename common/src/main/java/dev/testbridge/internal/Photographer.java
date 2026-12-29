package dev.testbridge.internal;

import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;

/**
 * Takes pictures from anywhere near the player, without moving the player: for a moment the game
 * looks through an entity that exists only here. Names client classes, so a dedicated server must
 * not reach it.
 */
final class Photographer
{
    private static final long POLL_MILLIS = 50;
    /** Just placed blocks take a moment to arrive from the server and to be meshed. */
    private static final int MIN_POLLS = 10;
    private static final int MAX_POLLS = 200;
    private static final int SETTLED_POLLS = 5;

    private final long timeoutMillis;

    Photographer(long timeoutMillis)
    {
        this.timeoutMillis = timeoutMillis;
    }

    /** What the player sees right now, menus included. */
    McpTool.Picture playerView(int width)
    {
        NativeImage image = ClientThread.call(() -> Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget()), timeoutMillis);
        return picture(image, width, "The player's view");
    }

    McpTool.Picture take(double[] from, double[] lookAt, int width)
    {
        Viewpoint viewpoint = ClientThread.call(() -> new Viewpoint(from, lookAt), timeoutMillis);
        NativeImage image;
        boolean settled;
        try
        {
            settled = waitUntilDrawn(viewpoint);
            image = ClientThread.call(viewpoint::capture, timeoutMillis);
        }
        finally
        {
            ClientThread.run(viewpoint::release, timeoutMillis);
        }
        return picture(image, width, settled ? "Taken" : "Taken while parts of the terrain were still loading");
    }

    private boolean waitUntilDrawn(Viewpoint viewpoint)
    {
        int settled = 0;
        for (int poll = 0; poll < MAX_POLLS; poll++)
        {
            pause();
            settled = ClientThread.call(viewpoint::isDrawn, timeoutMillis) ? settled + 1 : 0;
            if (poll >= MIN_POLLS && settled >= SETTLED_POLLS)
                return true;
        }
        return false;
    }

    private static void pause()
    {
        try
        {
            Thread.sleep(POLL_MILLIS);
        }
        catch (InterruptedException exception)
        {
            Thread.currentThread().interrupt();
            throw new BridgeException(503, "Interrupted while taking a picture");
        }
    }

    /** Scales the image down if it is wider, and closes it. */
    static McpTool.Picture picture(NativeImage image, int width, String text)
    {
        try (image)
        {
            if (image.getWidth() <= width)
                return new McpTool.Picture(text, image.asByteArray());
            int height = Math.max(1, Math.round((float) image.getHeight() * width / image.getWidth()));
            try (NativeImage smaller = new NativeImage(width, height, false))
            {
                image.resizeSubRectTo(0, 0, image.getWidth(), image.getHeight(), smaller);
                return new McpTool.Picture(text, smaller.asByteArray());
            }
        }
        catch (IOException failure)
        {
            throw new BridgeException(500, "Could not encode the picture: " + failure.getMessage(), failure);
        }
    }

    /** Everything here runs on the client thread. */
    private static final class Viewpoint
    {
        private final Minecraft minecraft = Minecraft.getInstance();
        private final Vec3 wanted;
        private final Entity eye;
        private final Entity previousEye;
        private final CameraType previousType;
        private final float yaw;
        private final float pitch;

        private Viewpoint(double[] from, double[] lookAt)
        {
            if (minecraft.level == null || minecraft.player == null)
                throw new BridgeException(409, "No world is loaded");
            wanted = new Vec3(from[0], from[1], from[2]);
            int reach = minecraft.options.getEffectiveRenderDistance() * 16;
            Vec3 player = minecraft.player.position();
            if (Math.max(Math.abs(player.x - wanted.x), Math.abs(player.z - wanted.z)) > reach || !minecraft.level.isLoaded(BlockPos.containing(wanted)))
                throw new BridgeException(409, "The camera must be within " + reach + " blocks of the player, who is at " + minecraft.player.blockPosition().toShortString() + " in "
                    + minecraft.level.dimension().location() + ". Bring the player closer first, with their consent");

            Vec3 direction = new Vec3(lookAt[0], lookAt[1], lookAt[2]).subtract(wanted);
            if (direction.lengthSqr() < 1.0E-6)
                throw new BridgeException(400, "look_at must differ from from");
            yaw = (float) Math.toDegrees(Math.atan2(-direction.x, direction.z));
            pitch = (float) -Math.toDegrees(Math.atan2(direction.y, direction.horizontalDistance()));

            eye = EntityType.MARKER.create(minecraft.level);
            eye.moveTo(wanted.x, wanted.y, wanted.z, yaw, pitch);
            previousEye = minecraft.getCameraEntity();
            previousType = minecraft.options.getCameraType();
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            minecraft.setCameraEntity(eye);
        }

        private boolean isDrawn()
        {
            if (minecraft.level == null)
                throw new BridgeException(409, "The world was closed");
            // The camera keeps an eye height of its own, which starts at the player's and only
            // changes with ticks. Measuring the error is simpler than predicting it.
            double error = wanted.y - minecraft.gameRenderer.getMainCamera().getPosition().y;
            boolean inPlace = Math.abs(error) < 0.01;
            if (!inPlace)
                eye.moveTo(wanted.x, eye.getY() + error, wanted.z, yaw, pitch);
            return inPlace && GameVersion.isTerrainDrawn(minecraft);
        }

        /** Draws a frame of its own, so that a pause menu can be left out without unpausing the game. */
        private NativeImage capture()
        {
            Screen screen = minecraft.screen;
            boolean hideGui = minecraft.options.hideGui;
            boolean pauseOnLostFocus = minecraft.options.pauseOnLostFocus;
            try
            {
                minecraft.screen = null;
                minecraft.options.hideGui = true;
                minecraft.options.pauseOnLostFocus = false;
                GameVersion.drawFrame(minecraft);
                return Screenshot.takeScreenshot(minecraft.getMainRenderTarget());
            }
            finally
            {
                minecraft.screen = screen;
                minecraft.options.hideGui = hideGui;
                minecraft.options.pauseOnLostFocus = pauseOnLostFocus;
            }
        }

        private void release()
        {
            minecraft.options.setCameraType(previousType);
            if (minecraft.getCameraEntity() == eye && minecraft.player != null)
                minecraft.setCameraEntity(previousEye == null || previousEye.isRemoved() ? minecraft.player : previousEye);
        }
    }
}
