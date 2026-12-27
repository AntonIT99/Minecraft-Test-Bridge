package dev.testbridge.internal;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * What makes a mob follow its squad's order. The goals go in front of the mob's own: one decides
 * whom it fights, the other walks it to its place while there is nobody to fight. The fighting
 * itself is left to the mob, so that archers shoot and creepers explode.
 */
final class SquadGoals
{
    /** Goals of a lower number win, and Minecraft's own begin at 0. */
    private static final int FIRST = -1;
    private static final double THERE = 0.8;
    /** Comrades push; not everyone who is shoved a little should start walking again. */
    static final double NEARLY = 2;
    static final double VEHICLE_NEARLY = 7;
    /** Looking for allies in the line of fire is not for every tick. */
    private static final int AIM_TICKS = 5;
    private static final int REPATH_TICKS = 40;
    /** Path finding gives up on long ways, so those are walked in stages. */
    private static final double STAGE = 20;

    private SquadGoals()
    {}

    static void install(Squad.Member member)
    {
        Mob mob = member.mob;
        // The mob is new, or was loaded again and lost them.
        if (mob.goalSelector.getAvailableGoals().stream().noneMatch(goal -> goal.getGoal() instanceof March))
        {
            mob.goalSelector.addGoal(FIRST, new March(member, mob));
            mob.goalSelector.addGoal(FIRST, new Crew(member, mob));
            mob.targetSelector.addGoal(FIRST, new PickTarget(member, mob));
        }
    }

    static void remove(Mob mob)
    {
        mob.goalSelector.getAvailableGoals().stream().map(goal -> goal.getGoal()).filter(goal -> goal instanceof March || goal instanceof Crew).toList().forEach(mob.goalSelector::removeGoal);
        mob.targetSelector.getAvailableGoals().stream().map(goal -> goal.getGoal()).filter(PickTarget.class::isInstance).toList().forEach(mob.targetSelector::removeGoal);
    }

    static boolean isNear(Mob mob, Vec3 place, double distance)
    {
        double x = mob.getX() - place.x;
        double z = mob.getZ() - place.z;
        double reach = distance + mob.getBbWidth() / 2;
        return x * x + z * z <= reach * reach && Math.abs(mob.getY() - place.y) < Math.max(3, distance);
    }

    private static boolean isObeying(Squad.Member member)
    {
        return member.squad.order.kind() != Squad.Kind.FREE;
    }

    private static final class PickTarget extends Goal
    {
        private final Squad.Member member;
        private final Mob mob;
        private int next;

        private PickTarget(Squad.Member member, Mob mob)
        {
            this.member = member;
            this.mob = mob;
            setFlags(EnumSet.of(Flag.TARGET));
        }

        @Override
        public boolean canUse()
        {
            return isObeying(member);
        }

        @Override
        public boolean requiresUpdateEveryTick()
        {
            return true;
        }

        @Override
        public void start()
        {
            next = 0;
        }

        @Override
        public void stop()
        {
            aim(null);
        }

        @Override
        public void tick()
        {
            LivingEntity current = mob.getTarget();
            if (--next <= 0 || current != null && !current.isAlive())
            {
                next = 10;
                current = choose(current);
            }
            // Every tick, because the mob's own ideas, such as hitting back, would replace it.
            aim(current);
        }

        private LivingEntity choose(LivingEntity current)
        {
            Squad.Order order = member.squad.order;
            // Someone holding a place is drawn out only as far as the order allows.
            Vec3 from = order.kind() == Squad.Kind.HOLD && member.post != null ? member.post : mob.position();
            LivingEntity best = null;
            double least = Double.MAX_VALUE;
            for (LivingEntity enemy : member.squad.enemies)
            {
                if (!enemy.isAlive() || enemy == mob || enemy.position().distanceTo(from) > order.engage())
                    continue;
                // Not always the nearest: a little order in the melee, and no changing back and forth.
                double cost = enemy.distanceTo(mob) + 1.5 * Squads.attackers(enemy) - (enemy == current ? 5.5 : 0);
                if (cost < least)
                {
                    least = cost;
                    best = enemy;
                }
            }
            return best;
        }

        private void aim(LivingEntity target)
        {
            if (mob.getTarget() != target)
                mob.setTarget(target);
            // Piglins and others that think with a brain instead of goals.
            Brain<?> brain = mob.getBrain();
            if (brain.checkMemory(MemoryModuleType.ATTACK_TARGET, MemoryStatus.REGISTERED))
            {
                if (target == null)
                    brain.eraseMemory(MemoryModuleType.ATTACK_TARGET);
                else if (brain.getMemory(MemoryModuleType.ATTACK_TARGET).orElse(null) != target)
                    brain.setMemory(MemoryModuleType.ATTACK_TARGET, target);
            }
            if (brain.checkMemory(MemoryModuleType.ANGRY_AT, MemoryStatus.REGISTERED))
            {
                if (target == null)
                    brain.eraseMemory(MemoryModuleType.ANGRY_AT);
                else
                    brain.setMemory(MemoryModuleType.ANGRY_AT, target.getUUID());
            }
        }
    }

    private static Vec3 nearestEnemy(Squad.Member member)
    {
        Mob mob = member.mob;
        LivingEntity nearest = null;
        for (LivingEntity enemy : member.squad.enemies)
            if (enemy.isAlive() && enemy != mob && (nearest == null || mob.distanceToSqr(enemy) < mob.distanceToSqr(nearest)))
                nearest = enemy;
        return nearest == null ? null : nearest.position();
    }

    /** Drives and mans the guns of a mod's vehicle. Its flags keep the mob's own ways of fighting out. */
    private static final class Crew extends Goal
    {
        private final Squad.Member member;
        private final Mob mob;
        private Vehicles.Ride ride;
        private int next;
        private boolean clear;

        private Crew(Squad.Member member, Mob mob)
        {
            this.member = member;
            this.mob = mob;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
        }

        @Override
        public boolean canUse()
        {
            return isObeying(member) && member.ride != null && member.ride.hasWork() && mob.isPassenger();
        }

        @Override
        public boolean requiresUpdateEveryTick()
        {
            return true;
        }

        @Override
        public void start()
        {
            next = 0;
            clear = false;
        }

        @Override
        public void stop()
        {
            // An order holds until the next one, so the last has to be to do nothing.
            if (ride != null && mob.isPassenger())
                Vehicles.operate(ride, mob, null, 1, null, false);
            ride = null;
        }

        @Override
        public void tick()
        {
            ride = member.ride;
            Squad.Order order = member.squad.order;
            LivingEntity target = mob.getTarget() != null && mob.getTarget().isAlive() ? mob.getTarget() : null;
            Vec3 aim = target == null ? null : target.getBoundingBox().getCenter();
            if (--next <= 0)
            {
                next = AIM_TICKS;
                clear = target != null && mob.hasLineOfSight(target) && !isAllyBetween(aim);
            }
            Vec3 destination = null;
            if (ride.isDriver())
                if (order.kind() == Squad.Kind.ATTACK || order.kind() == Squad.Kind.ADVANCE && target != null)
                    destination = target != null ? aim : nearestEnemy(member);
                else if (member.post != null && !isNear(mob, member.post, THERE + 1))
                    destination = member.post;
            Vehicles.operate(ride, mob, destination, order.speed(), aim, clear && target != null);
            if (target != null)
                mob.getLookControl().setLookAt(target);
        }

        private boolean isAllyBetween(Vec3 aim)
        {
            Vec3 eyes = mob.getEyePosition();
            double reach = eyes.distanceTo(aim) + 8;
            for (Mob ally : mob.level().getEntitiesOfClass(Mob.class, mob.getBoundingBox().inflate(reach), other -> other != mob && mob.isAlliedTo(other)))
            {
                Vehicles.Ride other = Vehicles.of(ally);
                if (other != null && other.seat().vehicle().equals(ride.seat().vehicle()))
                    continue;
                if (ally.getBoundingBox().inflate(other == null ? 0.3 : 1.5).clip(eyes, aim).isPresent())
                    return true;
            }
            return false;
        }
    }

    private static final class March extends Goal
    {
        private final Squad.Member member;
        private final Mob mob;
        private Vec3 goingTo;
        private int next;
        private boolean arrived;

        private March(Squad.Member member, Mob mob)
        {
            this.member = member;
            this.mob = mob;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override
        public boolean canUse()
        {
            return isObeying(member) && member.ride == null && (mob.getTarget() == null || !mob.getTarget().isAlive());
        }

        @Override
        public boolean requiresUpdateEveryTick()
        {
            return true;
        }

        @Override
        public void start()
        {
            goingTo = null;
            arrived = false;
        }

        @Override
        public void stop()
        {
            mob.getNavigation().stop();
            forgetWalk();
        }

        @Override
        public void tick()
        {
            Squad.Order order = member.squad.order;
            Vec3 place = order.kind() == Squad.Kind.ATTACK ? nearestEnemy(member) : member.post;
            if (place == null || isNear(mob, place, arrived ? NEARLY : THERE))
            {
                if (!arrived)
                    mob.getNavigation().stop();
                forgetWalk();
                arrived = true;
                goingTo = null;
                Vec3 facing = order.facing();
                if (facing != null)
                    mob.getLookControl().setLookAt(mob.getX() + facing.x * 16, mob.getEyeY(), mob.getZ() + facing.z * 16);
                return;
            }
            arrived = false;
            boolean moved = goingTo == null || goingTo.distanceToSqr(place) > 2;
            if (--next <= 0 || moved || mob.getNavigation().isDone())
            {
                // Not all in the same tick, and not each tick where there is no way.
                next = REPATH_TICKS + mob.getRandom().nextInt(10);
                goingTo = place;
                go(place, order.speed());
            }
        }

        private void go(Vec3 place, double speed)
        {
            Vec3 way = place.subtract(mob.position());
            double distance = way.horizontalDistance();
            Vec3 stage = distance <= STAGE * 1.2 ? place : Squad.stand(member.squad.level, mob.position().add(way.scale(STAGE / distance)));
            Brain<?> brain = mob.getBrain();
            if (brain.checkMemory(MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED))
                brain.setMemory(MemoryModuleType.WALK_TARGET, new WalkTarget(stage, (float) speed, 0));
            PathNavigation navigation = mob.getNavigation();
            Path path = navigation.createPath(stage.x, stage.y, stage.z, 0);
            if (path == null && stage != place)
                path = navigation.createPath(place.x, place.y, place.z, 0);
            if (path != null)
                navigation.moveTo(path, speed);
            else
                // Ghasts and the like fly without finding a path.
                mob.getMoveControl().setWantedPosition(place.x, place.y, place.z, speed);
        }

        private void forgetWalk()
        {
            if (mob.getBrain().checkMemory(MemoryModuleType.WALK_TARGET, MemoryStatus.REGISTERED))
                mob.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        }
    }
}
