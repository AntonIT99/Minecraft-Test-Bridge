package dev.testbridge.internal;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.neoforged.neoforge.event.EventHooks;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.item.ItemStack;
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

    static ItemStack item(MinecraftServer server, StringReader reader) throws CommandSyntaxException
    {
        ItemParser.ItemResult result = new ItemParser(server.registryAccess()).parse(reader);
        return new ItemStack(result.item(), 1, result.components());
    }

    static void finalizeSpawn(Mob mob, ServerLevel level)
    {
        EventHooks.finalizeMobSpawn(mob, level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.COMMAND, null);
    }
}
