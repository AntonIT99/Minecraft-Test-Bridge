package dev.testbridge.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import dev.testbridge.api.TestBridge;
import dev.testbridge.api.VehicleProvider;

/** The way to the vehicles of installed mods. Only used on the server thread. */
final class Vehicles
{
    private static final Logger LOGGER = LoggerFactory.getLogger("testbridge");
    /** Those that failed, so that a mistake made each tick is reported once. */
    private static final Set<VehicleProvider> FAILED = new HashSet<>();

    /** A mob in a mod's vehicle. */
    record Ride(VehicleProvider provider, VehicleProvider.Seat seat)
    {
        boolean isDriver()
        {
            return seat.index() == 0;
        }

        /** Someone who only rides along keeps fighting with what it has. */
        boolean hasWork()
        {
            return isDriver() || seat.armed();
        }
    }

    private Vehicles()
    {}

    /** @return the mod that has it, or {@code null} */
    static VehicleProvider find(String vehicle)
    {
        for (VehicleProvider provider : TestBridge.vehicles().values())
            if (guarded(provider, () -> provider.offers(vehicle), false))
                return provider;
        return null;
    }

    static VehicleProvider need(String vehicle)
    {
        VehicleProvider provider = find(vehicle);
        if (provider == null)
            throw new BridgeException(400,
                "No such vehicle: " + vehicle + (TestBridge.vehicles().isEmpty() ? ". No installed mod offers any" : ". These mods offer some: " + String.join(", ", TestBridge.vehicles().keySet())));
        return provider;
    }

    /** @return the new vehicle, already in the world */
    static Entity spawn(VehicleProvider provider, String vehicle, ServerLevel level, Vec3 at, double yaw)
    {
        UUID id;
        try
        {
            id = provider.spawn(vehicle, place(level, at, yaw, 0));
        }
        catch (IllegalArgumentException | IllegalStateException refused)
        {
            throw new BridgeException(409, vehicle + ": " + refused.getMessage(), refused);
        }
        catch (RuntimeException failure)
        {
            LOGGER.warn("Could not spawn {}", vehicle, failure);
            throw new BridgeException(500, vehicle + ": " + failure, failure);
        }
        Entity entity = id == null ? null : level.getEntity(id);
        if (entity == null)
            throw new BridgeException(500, vehicle + " did not appear in the world");
        return entity;
    }

    static VehicleProvider.Place place(ServerLevel level, Vec3 at, double yaw, double pitch)
    {
        return new VehicleProvider.Place(level.dimension().location().toString(), at.x, at.y, at.z, yaw, pitch);
    }

    /** @return the ride of a mob or player, or {@code null} if it is in no mod's vehicle */
    static Ride of(Entity mob)
    {
        if (!mob.isPassenger())
            return null;
        for (VehicleProvider provider : TestBridge.vehicles().values())
        {
            Optional<VehicleProvider.Seat> seat = guarded(provider, () -> provider.seatOf(mob.getUUID()), Optional.empty());
            if (seat.isPresent())
                return new Ride(provider, seat.get());
        }
        return null;
    }

    /**
     * Where a vehicle's gun aims to hit someone. A crew may be out of harm's way behind its armour: guns aimed at the
     * men in a closed tank spent every shell on a gunner who could not be hurt.
     */
    static Vec3 aimAt(Entity target)
    {
        Ride ride = of(target);
        Entity vehicle = ride == null || !(target.level() instanceof ServerLevel level) ? null : level.getEntity(ride.seat().vehicle());
        return (vehicle == null ? target : vehicle).getBoundingBox().getCenter();
    }

    static int seats(VehicleProvider provider, Entity vehicle)
    {
        return guarded(provider, () -> provider.seats(vehicle.getUUID()), 0);
    }

    static double size(VehicleProvider provider, String vehicle)
    {
        return Math.max(1, guarded(provider, () -> provider.size(vehicle), 4.0));
    }

    static boolean board(VehicleProvider provider, Mob rider, UUID vehicle, int seat)
    {
        return guarded(provider, () -> provider.board(rider.getUUID(), vehicle, seat), false);
    }

    static void operate(Ride ride, Mob rider, Vec3 destination, double speed, Vec3 aim, boolean fire)
    {
        guarded(ride.provider(), () ->
        {
            ride.provider().operate(rider.getUUID(), new VehicleProvider.Order(array(destination), speed, array(aim), fire));
            return null;
        }, null);
    }

    static void pose(VehicleProvider provider, Entity vehicle, ServerLevel level, Vec3 at, double yaw, double pitch)
    {
        if (guarded(provider, () -> provider.pose(vehicle.getUUID(), place(level, at, yaw, pitch)), false))
            return;
        vehicle.setDeltaMovement(Vec3.ZERO);
        vehicle.hasImpulse = true;
        vehicle.setPos(at.x, at.y, at.z);
        vehicle.setYRot((float) yaw);
        vehicle.setXRot((float) pitch);
    }

    private static double[] array(Vec3 point)
    {
        return point == null ? null : new double[]{point.x, point.y, point.z};
    }

    /** These calls come from within the game's tick, where another mod's mistake would end the game. */
    private static <T> T guarded(VehicleProvider provider, Supplier<T> call, T otherwise)
    {
        try
        {
            return call.get();
        }
        catch (RuntimeException failure)
        {
            if (FAILED.add(provider))
                LOGGER.warn("The vehicles of {} failed; further failures are not reported", provider.getClass().getName(), failure);
            return otherwise;
        }
    }
}
