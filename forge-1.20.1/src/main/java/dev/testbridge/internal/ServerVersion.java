package dev.testbridge.internal;

import com.mojang.brigadier.ResultConsumer;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraftforge.event.ForgeEventFactory;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.item.ItemParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The server-side counterpart of {@link GameVersion}: what the versions spell differently and a
 * dedicated server needs too. It must not name a client class.
 */
final class ServerVersion
{
    private ServerVersion()
    {}

    /** The game's folder. */
    static Path directory(MinecraftServer server)
    {
        return server.getServerDirectory().toPath().toAbsolutePath().normalize();
    }

    static CompoundTag readNbt(Path file) throws IOException
    {
        return NbtIo.readCompressed(file.toFile());
    }

    static void writeNbt(CompoundTag tag, Path file) throws IOException
    {
        NbtIo.writeCompressed(tag, file.toFile());
    }

    static CompoundTag save(BlockEntity entity)
    {
        return entity.saveWithFullMetadata();
    }

    static void load(BlockEntity entity, CompoundTag tag)
    {
        entity.load(tag);
    }

    static CommandSourceStack withListener(CommandSourceStack source, CommandTool.ResultListener listener)
    {
        return source.withCallback(new ResultConsumer<>()
        {
            private CommandContext<CommandSourceStack> last;

            /** Minecraft 1.20.1 reports each result twice in a row; see the consumer set in Commands. */
            @Override
            public void onCommandComplete(CommandContext<CommandSourceStack> context, boolean success, int result)
            {
                if (context == last)
                    return;
                last = context;
                listener.ended(success, result);
            }
        });
    }

    static ItemStack item(MinecraftServer server, StringReader reader) throws CommandSyntaxException
    {
        ItemParser.ItemResult result = ItemParser.parseForItem(BuiltInRegistries.ITEM.asLookup(), reader);
        ItemStack stack = new ItemStack(result.item());
        stack.setTag(result.nbt());
        return stack;
    }

    static void finalizeSpawn(Mob mob, ServerLevel level)
    {
        ForgeEventFactory.onFinalizeSpawn(mob, level, level.getCurrentDifficultyAt(mob.blockPosition()), MobSpawnType.COMMAND, null, null);
    }
}
