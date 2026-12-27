package com.example.consumer;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A mod that exists only to show how a real one hooks into the Test Bridge.
 *
 * <p>
 * The pattern to copy is the presence check below. The bridge is on this project's compile
 * classpath but is present at runtime in one development run only, so a class that mentions
 * {@code dev.testbridge} must not be loaded unless the mod is there. Keeping every such mention
 * inside {@link ExampleBridgeHooks} and {@link ExampleAgentHooks} means the JVM only loads that class after the check passes.
 */
@Mod(ExampleConsumerMod.MOD_ID)
public final class ExampleConsumerMod
{
    public static final String MOD_ID = "bridgeexample";

    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public ExampleConsumerMod(FMLJavaModLoadingContext context)
    {
        IEventBus modBus = context.getModEventBus();
        modBus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(this::registerAgentHooks));
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(this::registerBridgeHooks));
    }

    private static boolean isBridgeThere()
    {
        // By their ids rather than TestBridge.MOD_ID: naming the constant would load the class.
        // PromptBridge is the edition for real games, with the same API.
        return ModList.get().isLoaded("testbridge") || ModList.get().isLoaded("promptbridge");
    }

    private void registerAgentHooks()
    {
        if (isBridgeThere())
            ExampleAgentHooks.register(ServerLifecycleHooks::getCurrentServer);
    }

    private void registerBridgeHooks()
    {
        if (!isBridgeThere())
        {
            LOGGER.debug("Test Bridge is not in this run; nothing to register");
            return;
        }
        ExampleBridgeHooks.register();
        LOGGER.info("Registered this mod's state with the Test Bridge");
    }
}
