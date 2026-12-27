package dev.promptbridge;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import dev.promptbridge.internal.PromptLifecycle;

/** The NeoForge 1.21.1 entry point: only what this loader spells its own way. */
@Mod(PromptLifecycle.MOD_ID)
public final class PromptBridgeMod
{
    public PromptBridgeMod(IEventBus modBus, ModContainer container)
    {
        String version = container.getModInfo().getVersion().toString();
        boolean client = FMLEnvironment.dist.isClient();
        if (!PromptLifecycle.configure(FMLPaths.CONFIGDIR.get(), version, client))
            return;

        if (client)
        {
            modBus.addListener(FMLClientSetupEvent.class, event -> event.enqueueWork(() -> PromptLifecycle.start()));
            NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> PromptLifecycle.endClientTick());
            NeoForge.EVENT_BUS.addListener(GameShuttingDownEvent.class, event -> PromptLifecycle.stop());
        }
        NeoForge.EVENT_BUS.addListener(ServerStartedEvent.class, event -> PromptLifecycle.serverStarted(event.getServer()));
        NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, event -> PromptLifecycle.serverStopping());
    }
}
