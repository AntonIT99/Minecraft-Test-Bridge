package dev.testbridge.internal;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.opengl.GL11;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.WorldOptions;

import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * What the shared code needs from Forge 1.20.1 and cannot spell the same way on every version.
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
        // 1.21.1 has openWorld(name, onFail); 1.20.1 only has loadLevel(lastScreen, name), where
        // lastScreen is where the client lands if the world cannot be opened. The current screen is
        // the honest answer: on a driven run that is the title screen.
        minecraft.createWorldOpenFlows().loadLevel(minecraft.screen, name);
    }

    static void createWorld(Minecraft minecraft, String name, LevelSettings settings, WorldOptions options, Function<RegistryAccess, WorldDimensions> dimensions)
    {
        // No trailing screen argument on 1.20.1.
        minecraft.createWorldOpenFlows().createFreshLevel(name, settings, options, dimensions);
    }

    /** Leaves the loaded world, waiting for the integrated server to save it. */
    static void leaveWorld(Minecraft minecraft)
    {
        minecraft.level.disconnect();
        // 1.20.1 has no Minecraft.disconnect(). clearLevel is what that method calls underneath,
        // and the dirt screen is the one the pause menu hands it, so the integrated server has
        // somewhere to render while it finishes saving.
        minecraft.clearLevel(new GenericDirtMessageScreen(Component.translatable("menu.savingLevel")));
        minecraft.setScreen(new TitleScreen());
    }

    // FLUID_TYPES is a Supplier here because Forge 1.20.1 builds that registry late.

    static ResourceLocation eyeFluid(Player player)
    {
        return ForgeRegistries.FLUID_TYPES.get().getKey(player.getEyeInFluidType());
    }

    static ResourceLocation deepestFluid(Player player)
    {
        return ForgeRegistries.FLUID_TYPES.get().getKey(player.getMaxHeightFluidType());
    }

    /** Hands over the id and the version of every loaded mod. */
    static void forEachMod(BiConsumer<String, Object> consumer)
    {
        ModList.get().getMods().forEach(mod -> consumer.accept(mod.getModId(), mod.getVersion()));
    }

    /** Turns the mouse wheel over a screen; up is positive. */
    static boolean scroll(Screen screen, double x, double y, double notches)
    {
        return screen.mouseScrolled(x, y, notches);
    }

    /** Whether no part of the terrain in view still waits to be meshed. */
    static boolean isTerrainDrawn(Minecraft minecraft)
    {
        return minecraft.levelRenderer.hasRenderedAllChunks();
    }

    /** Lets {@link SceneView} turn and zoom the camera, and leave the player out of the picture. */
    static void listenForCamera()
    {
        MinecraftForge.EVENT_BUS.addListener((ViewportEvent.ComputeFov event) ->
        {
            if (SceneView.isFilming())
                event.setFOV(SceneView.fov(event.getPartialTick()));
        });
        MinecraftForge.EVENT_BUS.addListener((ViewportEvent.ComputeCameraAngles event) ->
        {
            if (SceneView.isFilming())
                event.setRoll(SceneView.roll(event.getPartialTick()));
        });
        // hideGui is not enough: 1.20.1 draws the chat all the same while a screen is open.
        MinecraftForge.EVENT_BUS.addListener((RenderGuiEvent.Pre event) ->
        {
            if (SceneView.isFilming())
                event.setCanceled(true);
        });
        MinecraftForge.EVENT_BUS.addListener((RenderPlayerEvent.Pre event) ->
        {
            if (SceneView.hides(event.getEntity()))
                event.setCanceled(true);
        });
    }

    /** Draws one more frame into the main render target, as {@code Minecraft.runTick} does. */
    static void drawFrame(Minecraft minecraft)
    {
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
        minecraft.getMainRenderTarget().bindWrite(true);
        minecraft.gameRenderer.render(minecraft.getFrameTime(), Util.getNanos(), true);
        minecraft.getMainRenderTarget().unbindWrite();
    }
}
