package com.pkr.pkredition;

import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.network.FMLNetworkConstants;

@Mod(PkrEditionMod.MOD_ID)
public final class PkrEditionMod {
    public static final String MOD_ID = "pkredition";
    public static final String DISPLAY_NAME = "PKR edition";
    public static final String VERSION = "1.0.3";
    public static final Logger LOGGER = LogManager.getLogger(MOD_ID);

    public PkrEditionMod() {
        // Client-only mod: tell Forge not to require this mod on servers
        ModLoadingContext.get().registerExtensionPoint(
                ExtensionPoint.DISPLAYTEST,
                () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remoteVersion, isServer) -> true)
        );

        ModLoadingContext.get().registerConfig(
                ModConfig.Type.CLIENT,
                PkrConfig.CLIENT_SPEC,
                "pkredition-client.toml"
        );

        DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> PkrClientSetup::init);
    }
}
