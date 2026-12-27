package dev.promptbridge;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLPaths;

import dev.promptbridge.internal.PromptLifecycle;

/** The Forge 1.20.1 entry point: only what this loader spells its own way. */
@Mod(PromptLifecycle.MOD_ID)
public final class PromptBridgeMod
{
    public PromptBridgeMod(FMLJavaModLoadingContext context)
    {
        String version = context.getContainer().getModInfo().getVersion().toString();
        boolean client = FMLEnvironment.dist.isClient();
        if (!PromptLifecycle.configure(FMLPaths.CONFIGDIR.get(), version, client))
            return;

        // The lambda parameters are typed because Forge's bus has no (Class, Consumer) overload.
        if (client)
        {
            context.getModEventBus().addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> PromptLifecycle.start()));
            MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) ->
            {
                if (event.phase == TickEvent.Phase.END)
                    PromptLifecycle.endClientTick();
            });
            MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> PromptLifecycle.stop());
        }
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event) -> PromptLifecycle.serverStarted(event.getServer()));
        MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> PromptLifecycle.serverStopping());
    }
}
