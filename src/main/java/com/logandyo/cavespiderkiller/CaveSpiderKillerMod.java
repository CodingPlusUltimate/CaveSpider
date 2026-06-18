package com.logandyo.cavespiderkiller;

import com.logandyo.cavespiderkiller.client.ClientSetup;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod(CaveSpiderKillerMod.MOD_ID)
public class CaveSpiderKillerMod {

    public static final String MOD_ID = "litematica";

    public CaveSpiderKillerMod(FMLJavaModLoadingContext context) {
        IEventBus modBus = context.getModEventBus();

        if (FMLEnvironment.dist == Dist.CLIENT) {
            modBus.addListener(this::clientSetup);
            modBus.addListener(ClientSetup::onRegisterKeyMappings);
        }
    }

    private void clientSetup(final FMLClientSetupEvent event) {
        event.enqueueWork(ClientSetup::init);
    }
}
