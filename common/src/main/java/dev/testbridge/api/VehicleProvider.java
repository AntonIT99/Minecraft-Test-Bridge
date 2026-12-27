package dev.testbridge.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Lets squads and scenes use a mod's vehicles. Register one with
 * {@link TestBridge#registerVehicles(String, VehicleProvider)}.
 *
 * <p>
 * Creatures need none of this: any mob works in squads and as an actor. Vehicles do, because each
 * mod has its own idea of seats, engines and guns. The bridge says where to go, what to aim at and
 * when to fire; how to get there is up to the mod.
 *
 * <p>
 * <strong>Called on the server thread.</strong> Entities are named by their UUID, which
 * {@code ServerLevel.getEntity(UUID)} resolves, so that the API stays free of Minecraft types.
 */
public interface VehicleProvider
{
    /**
     * @param dimension
     *            such as {@code minecraft:overworld}
     * @param y
     *            the surface the vehicle stands on
     * @param yaw
     *            where it faces, as Minecraft measures it: 0 is south, 90 west
     * @param pitch
     *            0 is level, and less is nose up
     */
    record Place(String dimension, double x, double y, double z, double yaw, double pitch)
    {}

    /**
     * @param index
     *            0 is the driver's
     * @param armed
     *            whether whoever sits there has a weapon of the vehicle. Those without one, and not
     *            driving, go on fighting with their own
     */
    record Seat(UUID vehicle, int index, boolean armed)
    {}

    /**
     * What someone in a seat should do. It holds until the next call, and calls come each tick.
     *
     * @param destination
     *            where to drive, as x, y and z, or {@code null} to stop. Only for the driver. If it is
     *            also where to aim, that is an enemy: how close to come, or how to fly past, is up to
     *            you
     * @param speed
     *            1 is the vehicle's usual speed
     * @param aim
     *            where to point the weapon of this seat, as x, y and z, or {@code null}
     * @param fire
     *            whether to fire, once the weapon points there. The bridge has checked that neither
     *            blocks nor allies are in between
     */
    record Order(double[] destination, double speed, double[] aim, boolean fire)
    {}

    /**
     * Whether a vehicle of this id is one of yours, such as {@code mymod:tank}. A tool of your own can
     * tell an agent which there are.
     */
    boolean offers(String vehicle);

    /**
     * How much room a vehicle needs around its middle, in blocks from side to side or front to back,
     * whichever is more.
     */
    double size(String vehicle);

    /**
     * Puts a vehicle into the world, ready to go: with fuel and ammunition.
     *
     * @throws IllegalArgumentException
     *             or {@link IllegalStateException} with the reason if that is not possible
     */
    UUID spawn(String vehicle, Place place);

    /** How many can sit in it. */
    int seats(UUID vehicle);

    /**
     * Seats a mob, which is a passenger in Minecraft's sense afterwards. It may sit in another seat
     * of the same vehicle until then.
     *
     * @return whether it sits there now
     */
    boolean board(UUID rider, UUID vehicle, int seat);

    /** Where a mob sits, or empty if it is in none of your vehicles. */
    Optional<Seat> seatOf(UUID rider);

    /** Has a mob in a seat drive, aim and fire. */
    void operate(UUID rider, Order order);

    /**
     * Puts a vehicle exactly there, for a scene, which does so each tick. Physics must not move it in
     * between.
     *
     * @return {@code false} to have the bridge move it as it would any entity
     */
    default boolean pose(UUID vehicle, Place place)
    {
        return false;
    }
}
