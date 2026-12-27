package dev.testbridge.internal;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * The server-side counterpart of {@link GameVersion}: what the versions spell differently and a
 * dedicated server needs too. It must not name a client class.
 */
final class ServerVersion
{
    private ServerVersion()
    {}

    static CompoundTag save(BlockEntity entity)
    {
        return entity.saveWithFullMetadata(entity.getLevel().registryAccess());
    }

    static void load(BlockEntity entity, CompoundTag tag)
    {
        entity.loadWithComponents(tag, entity.getLevel().registryAccess());
    }

    static CommandSourceStack withListener(CommandSourceStack source, CommandTool.ResultListener listener)
    {
        return source.withCallback(listener::ended);
    }
}
