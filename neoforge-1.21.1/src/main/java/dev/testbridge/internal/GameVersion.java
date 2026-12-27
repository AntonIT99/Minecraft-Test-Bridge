package dev.testbridge.internal;

import com.mojang.blaze3d.systems.RenderSystem;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.lwjgl.opengl.GL11;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;

import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * What the shared code needs from NeoForge 1.21.1 and cannot spell the same way on every version.
 *
 * <p>
 * Each version module has a class of this name with the same methods, and the shared code is
 * compiled against whichever module it is built into. No interface and no lookup: a method missing
 * from one version is a compile error in that version's build.
 */
final class GameVersion
{
    private GameVersion()
    {}

    static void openWorld(Minecraft minecraft, String name)
    {
        minecraft.createWorldOpenFlows().openWorld(name, () ->
        {
        });
    }

    static void createWorld(Minecraft minecraft, String name, LevelSettings settings, WorldOptions options, Function<RegistryAccess, WorldDimensions> dimensions)
    {
        minecraft.createWorldOpenFlows().createFreshLevel(name, settings, options, dimensions, null);
    }

    /** Leaves the loaded world, waiting for the integrated server to save it. */
    static void leaveWorld(Minecraft minecraft)
    {
        minecraft.level.disconnect();
        minecraft.disconnect();
        // disconnect() leaves its progress screen up. Measured: the client stayed on it after /leave
        // until a world was opened again, where the caller was promised the title screen.
        minecraft.setScreen(new TitleScreen());
    }

    static ResourceLocation eyeFluid(Player player)
    {
        return NeoForgeRegistries.FLUID_TYPES.getKey(player.getEyeInFluidType());
    }

    static ResourceLocation deepestFluid(Player player)
    {
        return NeoForgeRegistries.FLUID_TYPES.getKey(player.getMaxHeightFluidType());
    }

    /** Hands over the id and the version of every loaded mod. */
    static void forEachMod(BiConsumer<String, Object> consumer)
    {
        ModList.get().getMods().forEach(mod -> consumer.accept(mod.getModId(), mod.getVersion()));
    }

    /** Whether no part of the terrain in view still waits to be meshed. */
    static boolean isTerrainDrawn(Minecraft minecraft)
    {
        return minecraft.levelRenderer.hasRenderedAllSections();
    }

    /** Draws one more frame into the main render target, as {@code Minecraft.runTick} does. */
    static void drawFrame(Minecraft minecraft)
    {
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
        minecraft.getMainRenderTarget().bindWrite(true);
        minecraft.gameRenderer.render(minecraft.getTimer(), true);
        minecraft.getMainRenderTarget().unbindWrite();
    }
}
