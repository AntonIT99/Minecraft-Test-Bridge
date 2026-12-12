package dev.testbridge.internal;

import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LightLayer;

import java.util.Map;

import dev.testbridge.api.StateBuilder;
import dev.testbridge.api.StateSource;
import dev.testbridge.api.TestBridge;

/**
 * The part of the state response that needs no consuming mod: what the client is showing, where the
 * player is, what the world is doing.
 *
 * <p>
 * Kept deliberately small. Anything mod-specific belongs in a {@link StateSource} of that mod's
 * own, which is why this class is not the interesting half of the project.
 *
 * <p>
 * Every method here runs on the client thread.
 */
public final class VanillaState
{
    private VanillaState()
    {}

    /**
     * @param wanted
     *            the source names the caller asked for, or {@code null} for all of them
     */
    public static void write(StateBuilder state, boolean includeVanilla, java.util.Set<String> wanted)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (includeVanilla)
        {
            writeClient(state, minecraft);
            writeWorld(state, minecraft);
            writePlayer(state, minecraft);
            writeMods(state);
        }
        writeSources(state, wanted);
    }

    private static void writeClient(StateBuilder state, Minecraft minecraft)
    {
        state.object("client", client ->
        {
            client.put("fps", minecraft.getFps());
            client.put("paused", minecraft.isPaused());
            client.put("windowActive", minecraft.isWindowActive());
            client.put("singleplayer", minecraft.hasSingleplayerServer());
            client.put("gameDirectory", minecraft.gameDirectory.getAbsolutePath());
            // The screen class is the most reliable way for a script to tell "in a world" from
            // "sitting on the title screen" or "stuck on a dialog it did not expect".
            client.put("screen", minecraft.screen == null ? null : minecraft.screen.getClass().getName());
            client.put("screenTitle", minecraft.screen == null ? null : minecraft.screen.getTitle().getString());
            client.object("window", window ->
            {
                window.put("width", minecraft.getWindow().getWidth());
                window.put("height", minecraft.getWindow().getHeight());
                window.put("guiScale", minecraft.getWindow().getGuiScale());
            });
            client.object("options", options ->
            {
                options.put("renderDistance", (long) (int) minecraft.options.renderDistance().get());
                options.put("fov", (long) (int) minecraft.options.fov().get());
                options.putString("graphicsMode", minecraft.options.graphicsMode().get());
                options.put("pauseOnLostFocus", minecraft.options.pauseOnLostFocus);
            });
        });
    }

    private static void writeWorld(StateBuilder state, Minecraft minecraft)
    {
        ClientLevel level = minecraft.level;
        if (level == null)
        {
            state.putNull("world");
            return;
        }
        state.object("world", world ->
        {
            world.putString("dimension", level.dimension().location());
            world.put("dayTime", level.getDayTime());
            world.put("gameTime", level.getGameTime());
            world.put("raining", level.isRaining());
            world.put("thundering", level.isThundering());
            world.putString("difficulty", level.getDifficulty());
            world.put("loadedEntities", level.getEntityCount());
        });
    }

    private static void writePlayer(StateBuilder state, Minecraft minecraft)
    {
        LocalPlayer player = minecraft.player;
        if (player == null)
        {
            state.putNull("player");
            return;
        }
        ClientLevel level = minecraft.level;
        BlockPos position = player.blockPosition();
        state.object("player", entry ->
        {
            entry.put("name", player.getName().getString());
            entry.putString("uuid", player.getUUID());
            entry.putVector("position", player.getX(), player.getY(), player.getZ());
            entry.object("rotation", rotation ->
            {
                rotation.put("yaw", player.getYRot());
                rotation.put("pitch", player.getXRot());
            });
            entry.putString("gameMode", minecraft.gameMode == null ? null : minecraft.gameMode.getPlayerMode());
            entry.put("health", player.getHealth());
            entry.put("maxHealth", player.getMaxHealth());
            entry.put("food", player.getFoodData().getFoodLevel());
            // Vanilla breath, which is not the same thing as a diving mod's own air supply; a mod
            // that models its own should report it through a state source of its own.
            entry.put("airSupply", player.getAirSupply());
            entry.put("maxAirSupply", player.getMaxAirSupply());
            entry.put("onGround", player.onGround());
            entry.object("fluid", fluid ->
            {
                fluid.put("inWater", player.isInWater());
                fluid.put("underWater", player.isUnderWater());
                fluid.put("swimming", player.isSwimming());
                // Forge's fluid types rather than the deprecated vanilla fluid tags, which also
                // means a mod's own fluid shows up here by name instead of as "not water".
                // FLUID_TYPES is a Supplier here because Forge 1.20.1 builds that registry late.
                fluid.putString("eyeIn", ForgeRegistries.FLUID_TYPES.get().getKey(player.getEyeInFluidType()));
                fluid.putString("deepestAround", ForgeRegistries.FLUID_TYPES.get().getKey(player.getMaxHeightFluidType()));
                fluid.put("eyeHeight", player.getEyeY() - player.getY());
            });
            if (level == null)
            {
                entry.putNull("biome");
                entry.putNull("light");
                return;
            }
            entry.putString("biome", level.getBiome(position).unwrapKey().map(key -> key.location().toString()).orElse(null));
            entry.object("light", light ->
            {
                light.put("block", level.getBrightness(LightLayer.BLOCK, position));
                light.put("sky", level.getBrightness(LightLayer.SKY, position));
            });
        });
    }

    private static void writeMods(StateBuilder state)
    {
        state.array("mods", mods -> ModList.get().getMods().forEach(mod -> mods.object(entry ->
        {
            entry.put("id", mod.getModId());
            entry.putString("version", mod.getVersion());
        })));
    }

    private static void writeSources(StateBuilder state, java.util.Set<String> wanted)
    {
        Map<String, StateSource> sources = TestBridge.stateSources();
        state.object("sources", container -> sources.forEach((name, source) ->
        {
            if (wanted != null && !wanted.contains(name))
                return;
            container.object(name, entry ->
            {
                // One broken source must not cost the caller the whole response: that is exactly
                // the moment a test run needs to see the rest of the numbers.
                try
                {
                    source.writeState(entry);
                }
                catch (RuntimeException | LinkageError failure)
                {
                    entry.put("error", failure.getClass().getSimpleName() + ": " + failure.getMessage());
                }
            });
        }));
    }
}
