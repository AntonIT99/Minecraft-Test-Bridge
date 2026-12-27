package dev.testbridge;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLLoader;

import dev.testbridge.api.TestBridge;
import dev.testbridge.internal.BridgeLifecycle;
import dev.testbridge.internal.SceneTools;

/**
 * The Forge 1.20.1 entry point.
 *
 * <p>
 * Three gates decide whether the bridge runs at all, in order:
 * <ol>
 * <li>{@link Dist#CLIENT}, so nothing is registered on a dedicated server. On 1.21.1 the
 * {@code @Mod} annotation carries a {@code dist} attribute that stops the class being constructed
 * at all; Forge 1.20.1 has no such attribute, so the check is spelled out here. It is the same
 * gate, in the only place this version offers.</li>
 * <li>{@link FMLLoader#isProduction()}, so a jar that reached a real installation by accident opens
 * no socket. There is no property that overrides this.</li>
 * <li>{@code testbridge.port}, so even in development only a run that asks for the bridge gets it.
 * This is why a consuming project can leave the bridge in its development classpath and still have
 * exactly one driven run.</li>
 * </ol>
 */
@Mod(TestBridge.MOD_ID)
public final class TestBridgeMod
{
    public TestBridgeMod(FMLJavaModLoadingContext context)
    {
        if (FMLEnvironment.dist != Dist.CLIENT)
            return;

        String version = context.getContainer().getModInfo().getVersion().toString();
        BridgeLifecycle.requestedPort(FMLLoader.isProduction()).ifPresent(port ->
        {
            // The lambda parameters are typed because Forge's bus has no (Class, Consumer) overload.
            context.getModEventBus().addListener((FMLClientSetupEvent event) -> event.enqueueWork(() -> BridgeLifecycle.start(port, version)));
            MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) ->
            {
                // One tick event with a phase, where 1.21.1 has two event classes. END fires after
                // the tick body and still inside Minecraft.tick(), like ClientTickEvent.Post.
                if (event.phase == TickEvent.Phase.END)
                    BridgeLifecycle.endClientTick();
            });
            MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> BridgeLifecycle.stop());
            MinecraftForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> SceneTools.serverStopping());
        });
    }
}
