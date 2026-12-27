package com.example.consumer;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.projectile.SmallFireball;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

import dev.testbridge.api.BridgeTool;
import dev.testbridge.api.TestBridge;
import dev.testbridge.api.VehicleProvider;

/**
 * What this mod offers an AI agent. Unlike {@link ExampleBridgeHooks} it also works on a dedicated
 * server, so it is registered in common setup and names no client class.
 */
final class ExampleAgentHooks
{
    private ExampleAgentHooks()
    {
    }

    /**
     * @param server
     *            the running one, whose accessor is a loader's class
     */
    static void register(Supplier<MinecraftServer> server)
    {
        TestBridge.registerTool(BridgeTool.onServer("bridgeexample_strike", "Lets lightning strike a place in the overworld several times. It is only for show and burns nothing.")
            .position("position", "Where it strikes.").required()
            .integer("count", "Default: 1.", 1, 20)
            .run((request, result) ->
            {
                double[] at = request.position("position");
                int count = request.integer("count", 1);
                ServerLevel level = server.get().overworld();
                for (int each = 0; each < count; each++)
                {
                    LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
                    bolt.moveTo(at[0], at[1], at[2]);
                    bolt.setVisualOnly(true);
                    level.addFreshEntity(bolt);
                }
                result.put("struck", count);
            }));
        TestBridge.registerVehicles(ExampleConsumerMod.MOD_ID, new WarCamels(server));
    }

    /**
     * Stands in for the vehicles of a real mod, which have engines, seats and guns of their own: a
     * camel for two that throws fire.
     */
    private static final class WarCamels implements VehicleProvider
    {
        private static final String ID = "bridgeexample:war_camel";
        private static final String TAG = "bridgeexample.war_camel";
        private static final double BLOCKS_PER_TICK = 0.25;
        private static final double STANDOFF = 10;
        private static final int RELOAD_TICKS = 30;

        private final Supplier<MinecraftServer> server;

        private WarCamels(Supplier<MinecraftServer> server)
        {
            this.server = server;
        }

        @Override
        public boolean offers(String vehicle)
        {
            return vehicle.equals(ID);
        }

        @Override
        public double size(String vehicle)
        {
            return 2;
        }

        @Override
        public UUID spawn(String vehicle, Place place)
        {
            ServerLevel level = null;
            for (ServerLevel each : server.get().getAllLevels())
                if (each.dimension().location().toString().equals(place.dimension()))
                    level = each;
            if (level == null)
                throw new IllegalArgumentException("No such dimension: " + place.dimension());
            Camel camel = EntityType.CAMEL.create(level);
            // It goes where operate and pose put it, and nowhere else.
            camel.setNoAi(true);
            camel.setPersistenceRequired();
            camel.addTag(TAG);
            put(camel, place.x(), place.y(), place.z(), place.yaw());
            level.addFreshEntity(camel);
            return camel.getUUID();
        }

        @Override
        public int seats(UUID vehicle)
        {
            return 2;
        }

        @Override
        public boolean board(UUID rider, UUID vehicle, int seat)
        {
            Entity mob = find(rider);
            Entity camel = find(vehicle);
            if (mob == null || camel == null)
                return false;
            // They sit in the order they got on, so whoever is left moves up by itself.
            if (mob.getVehicle() != camel && (camel.getPassengers().size() != seat || !mob.startRiding(camel, true)))
                return false;
            return camel.getPassengers().indexOf(mob) == seat;
        }

        @Override
        public Optional<Seat> seatOf(UUID rider)
        {
            Entity mob = find(rider);
            Entity camel = mob == null ? null : mob.getVehicle();
            if (camel == null || !camel.getTags().contains(TAG))
                return Optional.empty();
            return Optional.of(new Seat(camel.getUUID(), camel.getPassengers().indexOf(mob), true));
        }

        @Override
        public void operate(UUID rider, Order order)
        {
            if (!(find(rider) instanceof Mob mob) || !(mob.getVehicle() instanceof Camel camel))
                return;
            if (order.destination() != null && camel.getFirstPassenger() == mob)
                drive(camel, order);
            if (order.fire() && order.aim() != null && mob.level().getGameTime() % RELOAD_TICKS == 0)
                fire(mob, new Vec3(order.aim()[0], order.aim()[1], order.aim()[2]));
        }

        @Override
        public boolean pose(UUID vehicle, Place place)
        {
            if (!(find(vehicle) instanceof Camel camel))
                return false;
            put(camel, place.x(), place.y(), place.z(), place.yaw());
            return true;
        }

        private static void drive(Camel camel, Order order)
        {
            Vec3 way = new Vec3(order.destination()[0] - camel.getX(), 0, order.destination()[2] - camel.getZ());
            double left = way.length() - (order.aim() == null ? 0 : STANDOFF);
            if (left <= 0)
                return;
            Vec3 step = way.normalize().scale(Math.min(left, BLOCKS_PER_TICK * order.speed()));
            double x = camel.getX() + step.x;
            double z = camel.getZ() + step.z;
            int y = camel.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, BlockPos.containing(x, 0, z).getX(), BlockPos.containing(x, 0, z).getZ());
            put(camel, x, y, z, Math.toDegrees(Math.atan2(-step.x, step.z)));
        }

        private static void fire(Mob mob, Vec3 aim)
        {
            SmallFireball ball = EntityType.SMALL_FIREBALL.create(mob.level());
            Vec3 from = mob.getEyePosition();
            Vec3 way = aim.subtract(from).normalize();
            ball.setOwner(mob);
            ball.moveTo(from.x + way.x * 2, from.y + way.y * 2, from.z + way.z * 2);
            ball.setDeltaMovement(way.scale(1.2));
            mob.level().addFreshEntity(ball);
        }

        private static void put(Camel camel, double x, double y, double z, double yaw)
        {
            camel.setPos(x, y, z);
            camel.setYRot((float) yaw);
            camel.setYBodyRot((float) yaw);
            camel.setYHeadRot((float) yaw);
            camel.hasImpulse = true;
        }

        private Entity find(UUID id)
        {
            for (ServerLevel level : server.get().getAllLevels())
            {
                Entity entity = level.getEntity(id);
                if (entity != null)
                    return entity;
            }
            return null;
        }
    }
}
