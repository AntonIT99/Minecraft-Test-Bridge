package dev.testbridge;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import dev.testbridge.api.TestBridge;
import dev.testbridge.internal.BridgeLifecycle;
import dev.testbridge.internal.SceneTools;

/**
 * The NeoForge 1.21.1 entry point.
 *
 * <p>
 * Three gates decide whether the bridge runs at all, in order:
 * <ol>
 * <li>{@code dist = Dist.CLIENT}, so the class is never constructed on a dedicated server.</li>
 * <li>{@link FMLLoader#isProduction()}, so a jar that reached a real installation by accident opens
 * no socket. There is no property that overrides this.</li>
 * <li>{@code testbridge.port}, so even in development only a run that asks for the bridge gets it.
 * This is why a consuming project can leave the bridge in its development classpath and still have
 * exactly one driven run.</li>
 * </ol>
 */
@Mod(value = TestBridge.MOD_ID, dist = Dist.CLIENT)
public final class TestBridgeMod
{
    public TestBridgeMod(IEventBus modBus, ModContainer container)
    {
        String version = container.getModInfo().getVersion().toString();
        BridgeLifecycle.requestedPort(FMLLoader.isProduction()).ifPresent(port ->
        {
            modBus.addListener(FMLClientSetupEvent.class, event -> event.enqueueWork(() -> BridgeLifecycle.start(port, version)));
            NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> BridgeLifecycle.endClientTick());
            NeoForge.EVENT_BUS.addListener(GameShuttingDownEvent.class, event -> BridgeLifecycle.stop());
            NeoForge.EVENT_BUS.addListener(ServerStoppingEvent.class, event -> SceneTools.serverStopping());
        });
    }
}
