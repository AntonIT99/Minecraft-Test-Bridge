package dev.testbridge.internal;

import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The squads of one running server, and what keeps their view of the battle up to date. Members
 * carry a tag and are in a scoreboard team, so that they are found again when a world was closed.
 */
final class Squads
{
    /** Without characters that would need quotes in a selector such as {@code @e[tag=squad.red]}. */
    static final String TAG = "squad.";
    /** Not the same, because a vehicle may be a mob too. */
    private static final String VEHICLE_TAG = "squadvehicle.";
    private static final int UPDATE_TICKS = 10;
    /** A single-player game that is paused does not tick. */
    private static final long PAUSED_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static Map<LivingEntity, Integer> attackers = Map.of();

    final Map<String, Squad> byName = new LinkedHashMap<>();
    private final MinecraftServer server;
    private long lastTick = System.nanoTime();
    private int ticks;

    Squads(MinecraftServer server)
    {
        this.server = server;
        server.addTickable(this::tick);
    }

    /** How many squad members fight this one already. */
    static int attackers(LivingEntity target)
    {
        return attackers.getOrDefault(target, 0);
    }

    MinecraftServer server()
    {
        return server;
    }

    boolean isPaused()
    {
        return System.nanoTime() - lastTick > PAUSED_NANOS;
    }

    private void tick()
    {
        lastTick = System.nanoTime();
        if (++ticks % UPDATE_TICKS == 0 && !byName.isEmpty())
            update();
    }

    void update()
    {
        Map<LivingEntity, Integer> counted = new HashMap<>();
        for (Squad squad : byName.values())
        {
            findMembers(squad);
            findRides(squad);
            for (Mob mob : squad.present())
                if (mob.getTarget() != null)
                    counted.merge(mob.getTarget(), 1, Integer::sum);
        }
        attackers = counted;
        for (Squad squad : byName.values())
        {
            squad.enemies = enemies(squad);
            if (squad.order.kind() == Squad.Kind.FOLLOW)
                follow(squad);
        }
    }

    private static void findMembers(Squad squad)
    {
        for (var each = squad.members.iterator(); each.hasNext();)
        {
            Squad.Member member = each.next();
            Mob mob = member.mob;
            if (mob != null && (mob.isDeadOrDying() || mob.isRemoved() && mob.getRemovalReason().shouldDestroy()))
            {
                squad.lost++;
                each.remove();
                continue;
            }
            if (mob == null || mob.isRemoved())
            {
                member.mob = squad.level.getEntity(member.id) instanceof Mob found && found.isAlive() ? found : null;
                if (member.mob != null)
                    SquadGoals.install(member);
            }
            if (member.mob != null)
                member.lastSeen = member.mob.position();
        }
    }

    private static void findRides(Squad squad)
    {
        for (var each = squad.vehicles.entrySet().iterator(); each.hasNext();)
        {
            Map.Entry<UUID, Entity> vehicle = each.next();
            Entity entity = vehicle.getValue();
            if (entity != null && entity.isRemoved())
            {
                if (entity.getRemovalReason().shouldDestroy())
                {
                    each.remove();
                    continue;
                }
                entity = null;
            }
            vehicle.setValue(entity == null ? squad.level.getEntity(vehicle.getKey()) : entity);
        }
        Set<UUID> driven = new HashSet<>();
        for (Squad.Member member : squad.members)
        {
            member.ride = member.mob == null ? null : Vehicles.of(member.mob);
            if (member.ride != null && member.ride.isDriver())
                driven.add(member.ride.seat().vehicle());
        }
        // Someone takes over from a driver who fell. A player at the wheel is left there.
        for (Squad.Member member : squad.members)
            if (member.ride != null && !driven.contains(member.ride.seat().vehicle()) && Vehicles.board(member.ride.provider(), member.mob, member.ride.seat().vehicle(), 0))
            {
                driven.add(member.ride.seat().vehicle());
                member.ride = Vehicles.of(member.mob);
            }
    }

    private List<LivingEntity> enemies(Squad squad)
    {
        Squad.Order order = squad.order;
        List<LivingEntity> enemies = new ArrayList<>();
        if (order.kind() == Squad.Kind.FREE || order.engage() <= 0)
            return enemies;
        if (order.enemies() == null || order.enemySquads() != null)
            for (Squad other : byName.values())
                if (!other.side.equals(squad.side) && other.level == squad.level && (order.enemySquads() == null || order.enemySquads().contains(other.name)))
                    enemies.addAll(other.present());
        if (order.enemies() != null)
            try
            {
                for (Entity entity : order.enemies().findEntities(server.createCommandSourceStack().withLevel(squad.level).withPosition(squad.center() == null ? Vec3.ZERO : squad.center())))
                    if (entity instanceof LivingEntity living && living.level() == squad.level && !isOnSide(living, squad.side))
                        enemies.add(living);
            }
            catch (CommandSyntaxException nobody)
            {
                // A selector that finds nothing right now.
            }
        return enemies;
    }

    private static boolean isOnSide(LivingEntity entity, String side)
    {
        return entity.getTeam() != null && entity.getTeam().getName().equals(TAG + side);
    }

    private void follow(Squad squad)
    {
        String leader = squad.order.leader();
        ServerPlayer player = server.getPlayerList().getPlayerByName(leader);
        Squad led = byName.get(leader);
        Vec3 place = player != null && player.serverLevel() == squad.level ? player.position() : led != null && led.level == squad.level ? led.center() : null;
        Vec3 center = squad.center();
        if (place == null || center == null)
            return;
        Vec3 way = new Vec3(place.x - center.x, 0, place.z - center.z);
        // Close by they stay where they are, instead of dancing around every step of the leader.
        double distance = way.length();
        double behind = 2.5 + squad.order.spacing() * Math.sqrt(squad.members.size()) / 2;
        if (distance > behind + 2.5)
            squad.form(place.subtract(way.scale(behind / distance)), way.scale(1 / distance));
    }

    /** Takes back the mobs of an earlier session. They have no order any more. */
    void adopt()
    {
        for (ServerLevel level : server.getAllLevels())
            for (Entity entity : level.getAllEntities())
            {
                adoptVehicle(entity, level);
                if (!(entity instanceof Mob mob) || !mob.isAlive())
                    continue;
                String name = mob.getTags().stream().filter(tag -> tag.startsWith(TAG)).map(tag -> tag.substring(TAG.length())).findFirst().orElse(null);
                if (name == null)
                    continue;
                Squad squad = byName.get(name);
                if (squad == null || squad.members.isEmpty() && squad.order.kind() == Squad.Kind.FREE)
                {
                    String side = mob.getTeam() != null && mob.getTeam().getName().startsWith(TAG) ? mob.getTeam().getName().substring(TAG.length()) : name;
                    Squad found = new Squad(name, side, level, free());
                    // Its vehicle may have been found first, which does not know the side.
                    if (squad != null && squad.level == level)
                        found.vehicles.putAll(squad.vehicles);
                    squad = found;
                    byName.put(name, squad);
                }
                Squad known = squad;
                if (known.level == level && known.members.stream().noneMatch(member -> member.id.equals(mob.getUUID())))
                    add(known, mob);
            }
    }

    private void adoptVehicle(Entity entity, ServerLevel level)
    {
        if (entity.isRemoved())
            return;
        String name = entity.getTags().stream().filter(tag -> tag.startsWith(VEHICLE_TAG)).map(tag -> tag.substring(VEHICLE_TAG.length())).findFirst().orElse(null);
        if (name == null)
            return;
        Squad squad = byName.computeIfAbsent(name, unknown -> new Squad(unknown, unknown, level, free()));
        if (squad.level == level)
            squad.vehicles.put(entity.getUUID(), entity);
    }

    void add(Squad squad, Entity vehicle)
    {
        vehicle.addTag(VEHICLE_TAG + squad.name);
        squad.vehicles.put(vehicle.getUUID(), vehicle);
    }

    static Squad.Order free()
    {
        return new Squad.Order(Squad.Kind.FREE, null, 0, null, null, Formation.LOOSE, 2, null, 1, null);
    }

    void add(Squad squad, Mob mob)
    {
        mob.addTag(TAG + squad.name);
        Squad.Member member = new Squad.Member(squad, mob);
        squad.members.add(member);
        SquadGoals.install(member);
    }

    PlayerTeam team(String side)
    {
        PlayerTeam team = server.getScoreboard().getPlayerTeam(TAG + side);
        if (team == null)
        {
            team = server.getScoreboard().addPlayerTeam(TAG + side);
            team.setAllowFriendlyFire(false);
        }
        return team;
    }

    /** @return how many could not be removed because they are not loaded */
    int remove(Squad squad)
    {
        findMembers(squad);
        findRides(squad);
        for (var each = squad.members.iterator(); each.hasNext();)
        {
            Mob mob = each.next().mob;
            if (mob == null)
                continue;
            each.remove();
            mob.discard();
        }
        for (var each = squad.vehicles.values().iterator(); each.hasNext();)
        {
            Entity vehicle = each.next();
            if (vehicle == null)
                continue;
            each.remove();
            vehicle.discard();
        }
        if (!squad.members.isEmpty() || !squad.vehicles.isEmpty())
            return squad.members.size() + squad.vehicles.size();
        byName.remove(squad.name);
        dropTeams();
        return 0;
    }

    /** Removes the teams nobody is in, also those left over from an earlier session. Members that are not loaded still count. */
    void dropTeams()
    {
        for (PlayerTeam team : List.copyOf(server.getScoreboard().getPlayerTeams()))
            if (team.getName().startsWith(TAG) && team.getPlayers().isEmpty() && byName.values().stream().noneMatch(squad -> team.getName().equals(TAG + squad.side)))
                server.getScoreboard().removePlayerTeam(team);
    }
}
