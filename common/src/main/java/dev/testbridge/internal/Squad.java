package dev.testbridge.internal;

import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Ghast;
import net.minecraft.world.entity.monster.RangedAttackMob;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import dev.testbridge.api.StateBuilder;

/** Mobs under one command. Only touched on the server thread. */
final class Squad
{
    enum Kind
    {
        MOVE, ADVANCE, HOLD, ATTACK, FOLLOW, FREE
    }

    /**
     * @param position
     *            where to go, or {@code null} for the kinds that have no place
     * @param engage
     *            how close an enemy has to come to be fought, in blocks
     * @param enemySquads
     *            who to fight, or {@code null} for every other side
     * @param enemies
     *            who to fight that is in no squad, or {@code null}
     * @param facing
     *            a direction on the ground
     * @param leader
     *            the player or squad to follow, or {@code null}
     */
    record Order(Kind kind, Vec3 position, double engage, Set<String> enemySquads, EntitySelector enemies, Formation formation, double spacing, Vec3 facing, double speed, String leader)
    {}

    static final class Member
    {
        final UUID id;
        final Squad squad;
        /** {@code null} while its chunk is not loaded. */
        Mob mob;
        Vec3 lastSeen;
        /** Its own place under the current order. */
        Vec3 post;

        Member(Squad squad, Mob mob)
        {
            this.squad = squad;
            this.id = mob.getUUID();
            this.mob = mob;
            this.lastSeen = mob.position();
        }

        boolean isRanged()
        {
            return mob instanceof RangedAttackMob;
        }
    }

    final String name;
    final String side;
    final ServerLevel level;
    final List<Member> members = new ArrayList<>();
    int lost;
    Order order;
    /** Everyone this squad may fight now, wherever they are. */
    List<LivingEntity> enemies = List.of();

    Squad(String name, String side, ServerLevel level, Order order)
    {
        this.name = name;
        this.side = side;
        this.level = level;
        this.order = order;
    }

    List<Mob> present()
    {
        return members.stream().filter(member -> member.mob != null).map(member -> member.mob).toList();
    }

    /** @return the middle, or {@code null} when nobody is there */
    Vec3 center()
    {
        List<Mob> mobs = present();
        Vec3 sum = Vec3.ZERO;
        for (Mob mob : mobs)
            sum = sum.add(mob.position());
        return mobs.isEmpty() ? null : sum.scale(1.0 / mobs.size());
    }

    /** Gives everyone a place around a point, archers in the rear. */
    void form(Vec3 middle, Vec3 facing)
    {
        // Stable, so that nobody changes places when a comrade falls or the leader takes a step.
        List<Member> ordered = members.stream().filter(member -> member.mob != null).sorted(Comparator.comparing(Member::isRanged)).toList();
        if (ordered.isEmpty())
            return;
        double[][] slots = order.formation().slots(ordered.size(), order.spacing());
        for (int index = 0; index < slots.length; index++)
            ordered.get(index).post = stand(level, at(middle, facing, slots[index]));
    }

    static Vec3 at(Vec3 middle, Vec3 facing, double[] slot)
    {
        return middle.add(-facing.z * slot[0] + facing.x * slot[1], 0, facing.x * slot[0] + facing.z * slot[1]);
    }

    /** The nearest ground above or below, or the place itself where there is none. */
    static Vec3 stand(ServerLevel level, Vec3 place)
    {
        Vec3 ground = ground(level, place);
        return ground == null ? place : ground;
    }

    static Vec3 ground(ServerLevel level, Vec3 place)
    {
        BlockPos start = BlockPos.containing(place.x, place.y + 0.01, place.z);
        if (!level.isLoaded(start))
            return null;
        for (int distance = 0; distance <= 12; distance++)
            for (int sign = 1; sign >= (distance == 0 ? 1 : -1); sign -= 2)
            {
                BlockPos feet = start.offset(0, sign * distance, 0);
                VoxelShape below = level.getBlockState(feet.below()).getCollisionShape(level, feet.below());
                if (!below.isEmpty() && isFree(level, feet) && isFree(level, feet.above()))
                    return new Vec3(place.x, feet.getY() - 1 + below.max(Direction.Axis.Y), place.z);
            }
        return null;
    }

    private static boolean isFree(ServerLevel level, BlockPos pos)
    {
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty() && !level.getBlockState(pos).getFluidState().is(FluidTags.LAVA);
    }

    static boolean canFight(Mob mob)
    {
        return mob instanceof RangedAttackMob || mob.getAttribute(Attributes.ATTACK_DAMAGE) != null || mob instanceof Creeper || mob instanceof Ghast;
    }

    private String situation()
    {
        List<Mob> mobs = present();
        if (members.isEmpty())
            return "destroyed";
        if (mobs.isEmpty())
            return "not loaded";
        if (order.kind() == Kind.FREE)
            return "free";
        if (mobs.stream().anyMatch(mob -> mob.getTarget() != null && mob.getTarget().isAlive()))
            return "fighting";
        if (order.kind() == Kind.ATTACK)
            return enemies.isEmpty() ? "no enemies left" : "marching";
        return members.stream().anyMatch(member -> member.mob != null && member.post != null && !SquadGoals.isNear(member.mob, member.post, SquadGoals.NEARLY)) ? "marching" : "in position";
    }

    void write(StateBuilder json)
    {
        List<Mob> mobs = present();
        json.put("squad", name);
        json.put("side", side);
        json.put("dimension", level.dimension().location().toString());
        json.put("order", order.kind().name().toLowerCase(Locale.ROOT));
        json.put("situation", situation());
        json.put("alive", members.size());
        json.put("lost", lost);
        if (mobs.size() < members.size())
        {
            json.put("notLoaded", members.size() - mobs.size());
            Vec3 place = members.stream().filter(member -> member.mob == null).findFirst().orElseThrow().lastSeen;
            json.array("notLoadedNear", array ->
            {
                array.add(Math.round(place.x));
                array.add(Math.round(place.y));
                array.add(Math.round(place.z));
            });
        }
        long still = mobs.stream().filter(mob -> !level.isPositionEntityTicking(mob.blockPosition())).count();
        if (still > 0)
            json.put("standingStillTooFarFromPlayers", still);
        Vec3 center = center();
        if (center == null)
            return;
        json.array("center", array ->
        {
            array.add(Math.round(center.x));
            array.add(Math.round(center.y));
            array.add(Math.round(center.z));
        });
        double health = mobs.stream().mapToDouble(Mob::getHealth).sum();
        double most = mobs.stream().mapToDouble(Mob::getMaxHealth).sum();
        json.put("healthPercent", Math.round(100 * health / most));
        long arrived = members.stream().filter(member -> member.mob != null && member.post != null && SquadGoals.isNear(member.mob, member.post, SquadGoals.NEARLY)).count();
        if (order.kind() != Kind.FREE && order.kind() != Kind.ATTACK)
            json.put("inPosition", arrived);
    }
}
