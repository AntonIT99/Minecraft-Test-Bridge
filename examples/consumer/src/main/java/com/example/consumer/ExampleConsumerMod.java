package com.example.consumer;

import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A mod that exists only to show how a real one hooks into the Test Bridge.
 *
 * <p>
 * The pattern to copy is the presence check below. The bridge is on this project's compile
 * classpath but is present at runtime in one development run only, so a class that mentions
 * {@code dev.testbridge} must not be loaded unless the mod is there. Keeping every such mention
 * inside {@link ExampleBridgeHooks} means the JVM only loads that class after the check passes.
 */
@Mod(ExampleConsumerMod.MOD_ID)
public final class ExampleConsumerMod
{
    public static final String MOD_ID = "bridgeexample";

    private static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public ExampleConsumerMod(FMLJavaModLoadingContext context)
    {
        IEventBus modBus = context.getModEventBus();
        modBus.addListener((FMLClientSetupEvent event) -> event.enqueueWork(this::registerBridgeHooks));
    }

    private void registerBridgeHooks()
    {
        // "testbridge" rather than TestBridge.MOD_ID: naming the constant would load the class.
        if (!ModList.get().isLoaded("testbridge"))
        {
            LOGGER.debug("Test Bridge is not in this run; nothing to register");
            return;
        }
        ExampleBridgeHooks.register();
        LOGGER.info("Registered this mod's state with the Test Bridge");
    }
}
