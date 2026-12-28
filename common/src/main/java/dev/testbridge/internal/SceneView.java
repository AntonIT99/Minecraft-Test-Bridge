package dev.testbridge.internal;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.CameraType;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * What the player sees of a {@link Performance}. It is a screen, because that keeps the game from
 * pausing when its window loses focus, keeps the player's hands off, and gives them Escape as the
 * way out. Whatever closes it, {@link #removed()} hands the player's own view back.
 *
 * <p>
 * The game looks through an entity that exists only here and moves once a tick; the game itself
 * smooths that out for the frames in between, as it does for everything that moves.
 */
final class SceneView extends Screen
{
    private static final double SECONDS_PER_TICK = 0.05;
    private static final double TICK_NOISE = 0.1;
    private static final double BAR = 0.12;
    private static final double TEXT_FADE = 0.25;
    /** Of the way to someone who moves, per tick. Mobs arrive in small jerks. */
    private static final double FOLLOWING = 0.4;

    private static SceneView current;
    private static boolean listening;

    private final Performance performance;
    private final Minecraft game = Minecraft.getInstance();
    private final ClientLevel level = game.level;
    private final LocalPlayer player = game.player;
    private final Screen previousScreen = game.screen;
    private final CameraType previousType = game.options.getCameraType();
    private final boolean previousHideGui = game.options.hideGui;
    private final boolean previousInvisible = player.isInvisible();
    private final Entity eye;

    /** While not negative, the camera stands at this moment, in the dark, to have the terrain drawn. */
    private double rehearsed = -1;
    private int ticks;
    private double time;
    private Scene.Shot shot;
    private Vec3 base;
    private Vec3 target;
    private double fov = 70;
    private double fovBefore = 70;
    private double roll;
    private double rollBefore;
    private SceneRecorder recorder;

    private SceneView(Performance performance)
    {
        super(GameNarrator.NO_TITLE);
        this.performance = performance;
        eye = EntityType.MARKER.create(level);
        time = performance.time;
    }

    /** All static methods are for the client thread. */
    static SceneView open(Performance performance)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || minecraft.player == null)
            throw new BridgeException(409, "No world is loaded");
        if (minecraft.screen != null && !(minecraft.screen instanceof PauseScreen))
            throw new BridgeException(409, "The player has " + minecraft.screen.getClass().getSimpleName() + " open. Ask them to close it first");
        if (!minecraft.level.dimension().equals(performance.level.dimension()))
            throw new BridgeException(409, "The scene is in " + performance.scene.dimension() + ", the player in " + minecraft.level.dimension().location());
        requireNear(minecraft, performance);
        if (!listening)
        {
            GameVersion.listenForCamera();
            listening = true;
        }
        SceneView view = new SceneView(performance);
        view.aim();
        minecraft.setScreen(view);
        current = view;
        minecraft.options.hideGui = true;
        minecraft.options.setCameraType(CameraType.FIRST_PERSON);
        minecraft.setCameraEntity(view.eye);
        GLFW.glfwSetInputMode(minecraft.getWindow().getWindow(), GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_HIDDEN);
        return view;
    }

    /** Terrain exists only around the player, so a camera further away would film the void. */
    private static void requireNear(Minecraft minecraft, Performance performance)
    {
        int reach = minecraft.options.getEffectiveRenderDistance() * 16;
        Vec3 here = minecraft.player.position();
        for (Scene.Shot shot : performance.scene.shots())
            for (CameraPath.Point point : shot.path().points())
            {
                Vec3 base = shot.follow() == null ? Vec3.ZERO : performance.absent(shot.follow(), shot.start());
                double x = point.position()[0] + (base == null ? 0 : base.x);
                double z = point.position()[2] + (base == null ? 0 : base.z);
                if (Math.max(Math.abs(here.x - x), Math.abs(here.z - z)) > reach)
                    throw new BridgeException(409, "The camera must stay within " + reach + " blocks of the player, who is at " + minecraft.player.blockPosition().toShortString() + "; the shot at "
                        + shot.start() + " goes to " + Math.round(x) + " " + Math.round(z) + ". Bring the player closer first, with their consent");
            }
    }

    /** For the loader's events: how the camera is turned and zoomed beyond what an entity can do. */
    static boolean isFilming()
    {
        return current != null;
    }

    static double fov(double partialTick)
    {
        return Mth.lerp(partialTick, current.fovBefore, current.fov);
    }

    static float roll(double partialTick)
    {
        return (float) Mth.lerp(partialTick, current.rollBefore, current.roll);
    }

    static boolean hides(Entity entity)
    {
        return current != null && entity == current.player && !current.performance.scene.showPlayer();
    }

    boolean isOpen()
    {
        return current == this;
    }

    /** @return whether the camera has settled there and no terrain waits to be drawn */
    boolean isDrawn()
    {
        return ticks > 2 && GameVersion.isTerrainDrawn(game);
    }

    void rehearse(double at)
    {
        rehearsed = at;
        ticks = 0;
    }

    /** To be called before the performance starts. The game stands still until then. */
    void record(SceneRecorder with)
    {
        recorder = with;
        performance.leaveView = this::close;
    }

    /** Back to the menu that was open before. */
    void close()
    {
        if (isOpen())
            game.setScreen(performance.still ? previousScreen : null);
    }

    @Override
    public void tick()
    {
        ticks++;
        if (performance.over || game.level != level || game.player != player)
        {
            close();
            return;
        }
        // Without a view of themselves they could not defend themselves.
        if (player.hurtTime > 0 && performance.started)
        {
            performance.problem("Ended because the player was hurt");
            close();
            return;
        }
        if (!performance.scene.showPlayer())
            player.setInvisible(true);
        if (performance.still || !performance.started)
            time = performance.time;
        else
        {
            // Client and server tick apart, and a server under load ticks slower.
            double ahead = time + SECONDS_PER_TICK;
            double behind = performance.time - ahead;
            // Which of the two ticks first varies by a tick or two, and must not show in the camera's speed.
            double drift = behind - Mth.clamp(behind, -TICK_NOISE, TICK_NOISE);
            time = Math.abs(behind) > 0.5 ? performance.time : ahead + drift * 0.1;
            for (Scene.Actor actor : performance.scene.actors())
                if (actor.track().cuts(time - 0.3, time))
                    snap(actor.name());
        }
        aim();
    }

    /** Mobs glide to a new place within some ticks, which would show as a streak after a cut. */
    private void snap(String actor)
    {
        Entity entity = level.getEntity(performance.id(actor));
        Vec3 place = performance.place(actor);
        if (entity != null && place != null && entity.position().distanceToSqr(place) > 2)
            entity.moveTo(place.x, place.y, place.z, entity.getYRot(), entity.getXRot());
    }

    private void aim()
    {
        double at = rehearsed < 0 ? time : rehearsed;
        Scene.Shot now = performance.scene.shotAt(at);
        boolean cut = now != shot || rehearsed >= 0 || performance.still || !performance.started;
        shot = now;
        CameraPath.Point point = now.at(at);
        base = now.follow() == null ? Vec3.ZERO : towards(cut ? null : base, someone(now.follow(), at, false));
        Vec3 position = new Vec3(point.position()[0], point.position()[1], point.position()[2]).add(base);
        if (now.target() == null)
            target = new Vec3(point.lookAt()[0], point.lookAt()[1], point.lookAt()[2]).add(base);
        else
            target = towards(cut ? null : target, someone(now.target(), at, true));

        Vec3 way = target.subtract(position);
        float yaw = eye.getYRot();
        float pitch = eye.getXRot();
        if (way.lengthSqr() > 1.0E-6)
        {
            // From straight above every direction is as good, and the last one does not spin.
            if (way.horizontalDistanceSqr() > 1.0E-6)
                yaw = (float) Math.toDegrees(Math.atan2(-way.x, way.z));
            pitch = (float) -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance()));
        }
        if (now.shake() > 0)
        {
            yaw += (float) (now.shake() * 1.5 * (Math.sin(at * 7.3) + 0.6 * Math.sin(at * 13.1 + 1)));
            pitch += (float) (now.shake() * 1.2 * (Math.sin(at * 8.9 + 2) + 0.6 * Math.sin(at * 15.7)));
        }

        Vec3 before = cut ? position : eye.position();
        float yawBefore = eye.getYRot();
        yaw = cut ? yaw : yawBefore + Mth.wrapDegrees(yaw - yawBefore);
        float pitchBefore = cut ? pitch : eye.getXRot();
        eye.setPos(position.x, position.y, position.z);
        eye.setYRot(yaw);
        eye.setXRot(pitch);
        eye.xo = eye.xOld = before.x;
        eye.yo = eye.yOld = before.y;
        eye.zo = eye.zOld = before.z;
        eye.yRotO = cut ? yaw : yawBefore;
        eye.xRotO = pitchBefore;
        fovBefore = cut ? point.fov() : fov;
        fov = point.fov();
        rollBefore = cut ? point.roll() : roll;
        roll = point.roll();
    }

    private static Vec3 towards(Vec3 from, Vec3 to)
    {
        if (to == null)
            return from == null ? Vec3.ZERO : from;
        return from == null || from.distanceToSqr(to) > 64 ? to : from.lerp(to, FOLLOWING);
    }

    private Vec3 someone(String name, double at, boolean head)
    {
        Entity entity = rehearsed >= 0 ? null : level.getEntity(performance.id(name));
        if (entity != null)
            return entity.position().add(0, head ? entity.getEyeHeight() : 0, 0);
        Vec3 place = rehearsed >= 0 ? performance.absent(name, at) : performance.place(name);
        return place == null ? null : place.add(0, head ? 1.2 : 0, 0);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick)
    {
        boolean dark = rehearsed >= 0 || !performance.still && !performance.started;
        double shown = time;
        double black = dark ? 1 : performance.scene.blackness(shown);
        if (black > 0.004)
            graphics.fill(0, 0, width, height, (int) Math.round(black * 255) << 24);
        if (dark)
            return;
        int bar = performance.scene.letterbox() ? (int) (height * BAR) : 0;
        graphics.fill(0, 0, width, bar, 0xFF000000);
        graphics.fill(0, height - bar, width, height, 0xFF000000);
        for (Scene.Caption caption : performance.scene.captions())
            if (shown >= caption.start() && shown < caption.end())
                draw(graphics, caption, performance.still ? 1 : Math.min(1, Math.min(shown - caption.start(), caption.end() - shown) / TEXT_FADE), bar);
        if (recorder != null)
        {
            // Here the picture is complete, and what the game still draws on top is not wanted in it.
            graphics.flush();
            recorder.drawn();
        }
    }

    private void draw(GuiGraphics graphics, Scene.Caption caption, double opacity, int bar)
    {
        int alpha = (int) (opacity * 255);
        // The font draws anything fainter than this as fully opaque.
        if (alpha < 8)
            return;
        int color = alpha << 24 | 0xFFFFFF;
        Component text = Component.literal(caption.speaker() == null ? caption.text() : caption.speaker() + ": " + caption.text());
        float scale = caption.title() ? 3 : 1;
        List<FormattedCharSequence> lines = font.split(text, (int) (width * 0.8 / scale));
        int tall = lines.size() * (font.lineHeight + 2);
        graphics.pose().pushPose();
        graphics.pose().translate(width / 2f, caption.title() ? height / 2f - tall * scale / 2 : height - Math.max(bar, 24) - tall - 4, 0);
        graphics.pose().scale(scale, scale, 1);
        for (int line = 0; line < lines.size(); line++)
            graphics.drawCenteredString(font, lines.get(line), 0, line * (font.lineHeight + 2), color);
        graphics.pose().popPose();
    }

    @Override
    public boolean isPauseScreen()
    {
        return false;
    }

    @Override
    public void removed()
    {
        if (current != this)
            return;
        current = null;
        performance.stopRequested = true;
        if (recorder != null)
            recorder.end();
        game.options.hideGui = previousHideGui;
        game.options.setCameraType(previousType);
        player.setInvisible(previousInvisible);
        if (game.player != null && game.getCameraEntity() == eye)
            game.setCameraEntity(game.player);
        GLFW.glfwSetInputMode(game.getWindow().getWindow(), GLFW.GLFW_CURSOR, GLFW.GLFW_CURSOR_NORMAL);
    }
}
