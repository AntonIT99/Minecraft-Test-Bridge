package dev.testbridge.internal;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import dev.testbridge.api.VehicleProvider;

/**
 * One run of a {@link Scene}, on the server thread: moves the actors and gives the cues. The camera
 * is the client's, which reads the volatile fields here; neither thread ever waits for the other.
 */
final class Performance
{
    /** By this tag the actors of a game that crashed are found again. */
    static final String TAG = "scene.actor";
    private static final double SECONDS_PER_TICK = 0.05;
    private static final float BODY_TURN = 18;
    private static final float HEAD_TURN = 30;
    private static final float VEHICLE_TURN = 6;
    private static final double MAX_STEP = 0.35;
    private static final int MAX_PROBLEMS = 20;

    private static final class Player
    {
        private final Scene.Actor actor;
        /** The mob, or the vehicle. */
        private Entity entity;
        /** {@code null} for a vehicle. */
        private Mob mob;
        /** {@code null} for a mob. */
        private VehicleProvider provider;
        private int done;
        private Scene.Action look;
        private boolean snap = true;
        private boolean rode;
        private boolean fires;
        /** Only kept for vehicles, whose own may be anything after their tick. */
        private double yaw;
        private double height;

        private Player(Scene.Actor actor)
        {
            this.actor = actor;
        }
    }

    final Scene scene;
    final ServerLevel level;
    /** A still one only shows moments, for pictures: it gives no cues and time stands. */
    final boolean still;
    /** What went wrong on the way. A scene goes on after a cue that failed. */
    final List<String> problems = new CopyOnWriteArrayList<>();

    volatile double time;
    volatile boolean started;
    volatile boolean stopRequested;
    volatile boolean over;
    /** Written by the client, which records what it shows. {@code null} if it does not. */
    volatile VideoFile video;
    /** Closes what the player sees of it, on the client thread. Kept as such, because a server has no such class. */
    volatile Runnable leaveView = () ->
    {
    };
    private volatile int ticks;
    private final Map<String, Entity> onStage = new ConcurrentHashMap<>();
    private volatile Map<String, Vec3> squadPlaces = Map.of();

    private final SquadTools squads;
    private final List<Player> players = new ArrayList<>();
    private final Set<String> raised = new HashSet<>();
    private int cuesGiven;

    Performance(Scene scene, ServerLevel level, SquadTools squads, boolean still, double from)
    {
        this.scene = scene;
        this.level = level;
        this.squads = squads;
        this.still = still;
        run(scene.before(), "before");
        for (Scene.Actor actor : scene.actors())
            players.add(new Player(actor));
        while (cuesGiven < scene.cues().size() && scene.cues().get(cuesGiven).at() < from)
            cuesGiven++;
        try
        {
            seek(from);
        }
        catch (RuntimeException failure)
        {
            end();
            throw failure;
        }
    }

    MinecraftServer server()
    {
        return level.getServer();
    }

    /** Goes to a later moment at once. */
    void seek(double to)
    {
        players.forEach(player -> player.snap = true);
        time = to;
        squadPlaces = squads.places(server());
        act();
    }

    /** How often the server has come by here, for a recording to keep in step with it. */
    int ticks()
    {
        return ticks;
    }

    void leaveView()
    {
        leaveView.run();
    }

    void tick()
    {
        ticks++;
        if (over)
            return;
        if (stopRequested || started && !still && time >= scene.duration())
        {
            end();
            return;
        }
        if (started && !still)
        {
            time = Math.min(scene.duration(), time + SECONDS_PER_TICK);
            while (cuesGiven < scene.cues().size() && scene.cues().get(cuesGiven).at() <= time)
                give(scene.cues().get(cuesGiven++));
        }
        squadPlaces = squads.places(server());
        act();
    }

    void end()
    {
        if (over)
            return;
        for (Player player : players)
            leave(player);
        if (!scene.keepSquads())
            for (String squad : raised)
                if (squads.places(server()).containsKey(squad))
                    use("remove_squads", squad(squad));
        run(scene.after(), "after");
        over = true;
    }

    private static JsonObject squad(String name)
    {
        JsonObject arguments = new JsonObject();
        JsonArray names = new JsonArray();
        names.add(name);
        arguments.add("squads", names);
        return arguments;
    }

    private void give(Scene.Cue cue)
    {
        if (cue.tool() == null)
        {
            run(cue.commands(), "at " + cue.at());
            return;
        }
        String name = cue.tool().equals("spawn_squad") && cue.arguments().has("squad") ? cue.arguments().get("squad").getAsString() : null;
        // Only those the scene raised itself go with it.
        if (name != null && !squads.places(server()).containsKey(name))
            raised.add(name);
        use(cue.tool(), cue.arguments());
    }

    private void use(String tool, JsonObject arguments)
    {
        try
        {
            squads.use(tool, arguments);
        }
        catch (RuntimeException failure)
        {
            problem(tool + ": " + failure.getMessage());
        }
    }

    private void run(List<String> commands, String when)
    {
        for (String command : commands)
        {
            String failure = CommandTool.failure(server(), command);
            if (failure != null)
                problem(when + ": " + command + ": " + failure);
        }
    }

    void problem(String text)
    {
        if (problems.size() < MAX_PROBLEMS)
            problems.add(text);
    }

    /** Where someone of this name is, for the client too. {@code null} if there is nobody. */
    Vec3 place(String name)
    {
        Entity entity = onStage.get(name);
        if (entity != null)
            return entity.position();
        return absent(name, time);
    }

    /** Where someone will be, as far as that can be told beforehand. */
    Vec3 absent(String name, double at)
    {
        for (Scene.Actor actor : scene.actors())
            if (actor.name().equals(name))
            {
                ActorTrack.Place place = actor.track().at(at);
                return new Vec3(place.x(), place.y(), place.z());
            }
        Vec3 squad = squadPlaces.get(name);
        if (squad != null)
            return squad;
        for (Scene.Cue cue : scene.cues())
            if ("spawn_squad".equals(cue.tool()) && cue.arguments().has("squad") && cue.arguments().get("squad").getAsString().equals(name))
            {
                double[] point = new ToolArguments(cue.arguments()).point("position");
                return new Vec3(point[0], point[1], point[2]);
            }
        return null;
    }

    /** The network id of an actor, or -1. */
    int id(String name)
    {
        Entity entity = onStage.get(name);
        return entity == null ? -1 : entity.getId();
    }

    private void act()
    {
        for (Player player : players)
        {
            boolean wanted = time >= player.actor.enter() && time < player.actor.leave();
            if (wanted && player.entity == null && !hasLeft(player))
                enter(player);
            else if (!wanted)
                leave(player);
        }
        // Everyone is there by now, for those who ride on one another.
        for (Player player : players)
            if (player.entity != null)
            {
                while (player.done < player.actor.actions().size() && player.actor.actions().get(player.done).at() <= time)
                    act(player, player.actor.actions().get(player.done++));
                if (player.entity.isRemoved())
                    leave(player);
                else if (player.mob == null)
                    drive(player);
                else if (!player.mob.isDeadOrDying())
                    move(player);
            }
    }

    private boolean hasLeft(Player player)
    {
        return player.actor.actions().stream().anyMatch(action -> action.act() == Scene.Act.DIE && time - action.at() > 1);
    }

    private void enter(Player player)
    {
        ActorTrack.Place place = player.actor.track().at(time);
        Vec3 position = new Vec3(place.x(), place.y(), place.z());
        level.getChunk(Mth.floor(place.x()) >> 4, Mth.floor(place.z()) >> 4);
        String id = player.actor.mob().string("entity");
        player.provider = Vehicles.find(id);
        if (player.provider != null)
        {
            player.height = player.actor.flies() ? position.y : Squad.surface(level, position).y;
            player.yaw = player.actor.yaw();
            player.entity = Vehicles.spawn(player.provider, id, level, new Vec3(position.x, player.height, position.z), player.yaw);
            player.entity.addTag(TAG);
            player.entity.setInvulnerable(true);
            player.snap = true;
            onStage.put(player.actor.name(), player.entity);
            drive(player);
            return;
        }
        Mob mob = SquadTools.mob(level, player.actor.mob(), position, false);
        mob.addTag(TAG);
        // Without a mind of its own it stays on its track, and still walks its legs.
        mob.setNoAi(true);
        mob.setInvulnerable(true);
        player.mob = mob;
        player.entity = mob;
        player.snap = true;
        move(player);
        if (!level.addFreshEntity(mob))
        {
            player.mob = null;
            player.entity = null;
            throw new BridgeException(409, "Another mod or the game refused the actor " + player.actor.name());
        }
        onStage.put(player.actor.name(), mob);
    }

    private void leave(Player player)
    {
        if (player.entity == null)
            return;
        onStage.remove(player.actor.name());
        player.entity.ejectPassengers();
        if (!player.entity.isRemoved())
            player.entity.discard();
        player.entity = null;
        player.mob = null;
    }

    private void act(Player player, Scene.Action action)
    {
        Mob mob = player.mob;
        if (mob == null && action.act() != Scene.Act.LOOK)
        {
            problem(player.actor.name() + " is a vehicle and cannot " + action.act().name().toLowerCase(Locale.ROOT));
            return;
        }
        switch (action.act())
        {
            case LOOK -> player.look = action.point() == null && action.target() == null ? null : action;
            case SWING -> mob.swing(InteractionHand.MAIN_HAND);
            case HURT -> level.broadcastDamageEvent(mob, level.damageSources().generic());
            case DIE -> {
                level.broadcastEntityEvent(mob, (byte) 3);
                mob.setHealth(0);
            }
            case LIE_DOWN -> mob.setPose(Pose.SLEEPING);
            case STAND_UP -> mob.setPose(Pose.STANDING);
            case THREATEN -> mob.setAggressive(true);
            case RELAX -> mob.setAggressive(false);
            case HOLD -> {
                try
                {
                    mob.setItemSlot(EquipmentSlot.byName(action.slot()), SquadTools.item(server(), action.slot(), action.target()));
                }
                catch (BridgeException failure)
                {
                    problem(player.actor.name() + ": " + failure.getMessage());
                }
            }
            case RIDE -> {
                Player mount = players.stream().filter(other -> other.entity != null && other.actor.name().equals(action.target())).findFirst().orElse(null);
                if (mount == null || !mount(mob, mount))
                    problem(player.actor.name() + " could not mount " + action.target() + " at " + action.at());
            }
            case DISMOUNT -> {
                mob.stopRiding();
                player.snap = true;
            }
            case FIRE -> player.fires = true;
            case CEASE_FIRE -> player.fires = false;
        }
    }

    private static boolean mount(Mob mob, Player mount)
    {
        if (mount.provider == null)
            return mob.startRiding(mount.entity, true);
        int seats = Vehicles.seats(mount.provider, mount.entity);
        for (int seat = 0; seat < seats; seat++)
            if (Vehicles.board(mount.provider, mob, mount.entity.getUUID(), seat))
                return true;
        return false;
    }

    private void drive(Player player)
    {
        ActorTrack track = player.actor.track();
        ActorTrack.Place place = track.at(time);
        boolean snap = player.snap || track.cuts(time - SECONDS_PER_TICK, time);
        player.snap = false;
        double ground = player.actor.flies() ? place.y() : Squad.surface(level, new Vec3(place.x(), place.y(), place.z())).y;
        player.height = snap || player.actor.flies() ? ground : player.height + Mth.clamp(ground - player.height, -MAX_STEP, MAX_STEP);
        if (snap)
        {
            double[] heading = track.heading(time);
            player.yaw = heading == null ? player.actor.yaw() : yaw(heading[0], heading[1]);
        }
        double pitch = 0;
        if (place.isMoving())
        {
            player.yaw = turn((float) player.yaw, yaw(place.directionX(), place.directionZ()), snap ? 360 : VEHICLE_TURN);
            if (player.actor.flies() && !snap)
            {
                ActorTrack.Place before = track.at(time - SECONDS_PER_TICK);
                pitch = -Math.toDegrees(Math.atan2(place.y() - before.y(), Math.hypot(place.x() - before.x(), place.z() - before.z())));
            }
        }
        Vehicles.pose(player.provider, player.entity, level, new Vec3(place.x(), player.height, place.z()), player.yaw, pitch);
    }

    private void move(Player player)
    {
        Mob mob = player.mob;
        ActorTrack track = player.actor.track();
        ActorTrack.Place place = track.at(time);
        boolean snap = player.snap || track.cuts(time - SECONDS_PER_TICK, time);
        player.snap = false;
        // It would catch fire in daylight, where its place is.
        mob.clearFire();
        mob.setDeltaMovement(Vec3.ZERO);
        // Otherwise clients hear of it only every third tick, and a camera that follows would jerk.
        mob.hasImpulse = true;
        // Its mount is gone, and it has to get back to its own place.
        snap |= player.rode && !mob.isPassenger();
        player.rode = mob.isPassenger();
        if (!mob.isPassenger())
        {
            double height = track.height(time);
            double y = place.y();
            if (!player.actor.flies())
            {
                y = Squad.stand(level, new Vec3(place.x(), place.y(), place.z())).y;
                double standing = mob.getY() - track.height(time - SECONDS_PER_TICK);
                if (!snap)
                    y = standing + Mth.clamp(y - standing, -MAX_STEP, MAX_STEP);
            }
            mob.setPos(place.x(), y + height, place.z());
            mob.setOnGround(height == 0 && !player.actor.flies());
        }

        Vec3 target = target(player);
        Vec3 eyes = mob.getEyePosition();
        float body = mob.yBodyRot;
        if (snap)
        {
            double[] heading = track.heading(time);
            body = heading == null ? (float) player.actor.yaw() : yaw(heading[0], heading[1]);
        }
        if (place.isMoving())
            body = turn(body, yaw(place.directionX(), place.directionZ()), snap ? 360 : BODY_TURN);
        else if (mob.getVehicle() instanceof Mob mount)
            body = mount.yBodyRot;
        else if (target != null)
            body = turn(body, yaw(target.x - eyes.x, target.z - eyes.z), snap ? 360 : BODY_TURN);
        float head = body;
        float pitch = 0;
        if (target != null)
        {
            Vec3 way = target.subtract(eyes);
            head = body + Mth.clamp(Mth.wrapDegrees(yaw(way.x, way.z) - body), -75, 75);
            pitch = Mth.clamp((float) -Math.toDegrees(Math.atan2(way.y, way.horizontalDistance())), -60, 60);
        }
        mob.setYBodyRot(body);
        mob.setYRot(body);
        mob.setYHeadRot(snap ? head : turn(mob.getYHeadRot(), head, HEAD_TURN));
        Vehicles.Ride ride = Vehicles.of(mob);
        if (ride != null && ride.hasWork())
            Vehicles.operate(ride, mob, null, 1, gunTarget(player, target), player.fires && target != null && started && !still);
        mob.setXRot(snap ? pitch : mob.getXRot() + Mth.clamp(pitch - mob.getXRot(), -HEAD_TURN, HEAD_TURN));
    }

    private Vec3 target(Player player)
    {
        Scene.Action look = player.look;
        if (look == null)
            return null;
        if (look.point() != null)
            return new Vec3(look.point()[0], look.point()[1], look.point()[2]);
        if (look.target().equals(Scene.CAMERA))
        {
            Scene.Shot shot = scene.shotAt(time);
            double[] point = shot.at(time).position();
            Vec3 base = shot.follow() == null ? Vec3.ZERO : place(shot.follow());
            return new Vec3(point[0], point[1], point[2]).add(base == null ? Vec3.ZERO : base);
        }
        Entity other = onStage.get(look.target());
        return other == null ? null : other.getEyePosition();
    }

    /** A look goes to the eyes, but a vehicle's gun goes for the hull. */
    private Vec3 gunTarget(Player player, Vec3 target)
    {
        Entity other = target == null || player.look.target() == null ? null : onStage.get(player.look.target());
        return other == null ? target : Vehicles.aimAt(other);
    }

    private static float yaw(double x, double z)
    {
        return (float) Math.toDegrees(Math.atan2(-x, z));
    }

    private static float turn(float from, float to, float most)
    {
        return from + Mth.clamp(Mth.wrapDegrees(to - from), -most, most);
    }
}
