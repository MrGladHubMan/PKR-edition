package com.pkr.pkredition;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

public final class PkrClientSetup {
    private PkrClientSetup() {
    }

    public static void init() {
        FMLJavaModLoadingContext.get().getModEventBus().addListener(PkrClientSetup::onClientSetup);
        MinecraftForge.EVENT_BUS.register(new AutoSwapHandler());
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(PkrKeyBindings::register);
        UpdateChecker.startAsyncCheckIfEnabled();
        PkrEditionMod.LOGGER.info("{} {} loaded.", PkrEditionMod.DISPLAY_NAME, PkrEditionMod.VERSION);
    }
}
