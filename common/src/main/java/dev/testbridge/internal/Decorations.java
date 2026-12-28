package dev.testbridge.internal;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

import dev.testbridge.api.StateBuilder;

/** Paintings, item frames and the like: part of a build, but entities to the game. */
final class Decorations
{
    private Decorations()
    {}

    static boolean isDecoration(Entity entity)
    {
        return entity instanceof HangingEntity || entity instanceof ArmorStand || entity instanceof Display;
    }

    static List<Entity> in(ServerLevel level, Shape box)
    {
        AABB area = new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
        // By where it is, not by what it touches: a painting on the outside belongs to the outside.
        return level.getEntitiesOfClass(Entity.class, area.inflate(1), entity -> isDecoration(entity) && area.contains(center(entity)));
    }

    /**
     * Everything that is saved with the world, except players. What rides on something else counts as
     * part of it and is not listed.
     */
    static List<Entity> everything(ServerLevel level, Shape box)
    {
        AABB area = new AABB(box.minX(), box.minY(), box.minZ(), box.maxX() + 1, box.maxY() + 1, box.maxZ() + 1);
        return level.getEntitiesOfClass(Entity.class, area.inflate(1),
            entity -> !entity.isPassenger() && entity.shouldBeSaved() && entity.getSelfAndPassengers().noneMatch(Player.class::isInstance) && area.contains(center(entity)));
    }

    /** With whatever rides on it. @return {@code null} if the game cannot */
    static Entity create(CompoundTag tag, ServerLevel level)
    {
        return EntityType.loadEntityRecursive(tag, level, entity -> entity);
    }

    private static Vec3 center(Entity entity)
    {
        return entity instanceof HangingEntity hanging ? hanging.getPos().getCenter() : entity.position();
    }

    static CompoundTag save(Entity entity)
    {
        CompoundTag tag = new CompoundTag();
        // Unlike save, it does not refuse one that rides on something.
        entity.saveAsPassenger(tag);
        // Only hanging ones have it by themselves.
        BlockPos block = BlockPos.containing(center(entity));
        tag.putInt("TileX", block.getX());
        tag.putInt("TileY", block.getY());
        tag.putInt("TileZ", block.getZ());
        return tag;
    }

    static void place(CompoundTag tag, double x, double y, double z)
    {
        ListTag position = new ListTag();
        position.add(DoubleTag.valueOf(x));
        position.add(DoubleTag.valueOf(y));
        position.add(DoubleTag.valueOf(z));
        tag.put("Pos", position);
        BlockPos block = BlockPos.containing(x, y, z);
        tag.putInt("TileX", block.getX());
        tag.putInt("TileY", block.getY());
        tag.putInt("TileZ", block.getZ());
    }

    /** Paintings, item frames and everything else each store this in their own way. */
    static void face(CompoundTag tag, Direction direction)
    {
        tag.putByte("Facing", (byte) direction.get3DDataValue());
        if (direction.getAxis().isHorizontal())
        {
            tag.putByte("facing", (byte) direction.get2DDataValue());
            turn(tag, direction.toYRot(), 0);
        }
    }

    private static void turn(CompoundTag tag, float yaw, float pitch)
    {
        ListTag rotation = new ListTag();
        rotation.add(FloatTag.valueOf(yaw));
        rotation.add(FloatTag.valueOf(pitch));
        tag.put("Rotation", rotation);
    }

    /** A copy of the entity for the place its surroundings are copied to. */
    static CompoundTag copy(Entity entity, Shape source, Shape target, Mirror mirror, Rotation rotation)
    {
        CompoundTag tag = save(entity);
        tag.remove("UUID");
        var position = center(entity);
        double[] turned = source.turnPoint(position.x, position.z, mirror == Mirror.FRONT_BACK, mirror == Mirror.LEFT_RIGHT, rotation.ordinal());
        double x = target.minX() + turned[0];
        double z = target.minZ() + turned[1];
        if (entity instanceof HangingEntity)
        {
            Direction facing = rotation.rotate(mirror.mirror(entity.getDirection()));
            // A painting of even width hangs half a block to one side of its own position, always
            // the same side, so its mirror image belongs to the next block.
            if (mirror != Mirror.NONE && facing.getAxis().isHorizontal() && Math.round(width(entity)) % 2 == 0)
            {
                x += facing.getClockWise().getStepX();
                z += facing.getClockWise().getStepZ();
            }
            face(tag, facing);
        }
        else
            turn(tag, entity.mirror(mirror) + 90F * rotation.ordinal(), entity.getXRot());
        place(tag, x, target.minY() + position.y - source.minY(), z);
        return tag;
    }

    private static double width(Entity entity)
    {
        return Math.max(entity.getBoundingBox().getXsize(), entity.getBoundingBox().getZsize());
    }

    /** @return why it could not be placed, or {@code null} */
    static String problem(Entity entity, CompoundTag tag)
    {
        String name = tag.getString("id") + " at " + tag.getInt("TileX") + " " + tag.getInt("TileY") + " " + tag.getInt("TileZ");
        if (entity == null)
            return name + ": the game cannot create it";
        if (entity instanceof HangingEntity hanging && !hanging.survives())
            return name + ": no room, or no solid wall behind it";
        return null;
    }

    static void write(Entity entity, StateBuilder json)
    {
        json.put("entity", String.valueOf(EntityType.getKey(entity.getType())));
        BlockPos block = BlockPos.containing(center(entity));
        json.array("position", position ->
        {
            position.add(block.getX());
            position.add(block.getY());
            position.add(block.getZ());
        });
        json.put("facing", entity.getDirection().getName());
    }
}
