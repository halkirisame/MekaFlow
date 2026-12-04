package com.mekaflow.forge;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.forge.ae2.Ae2ServerBridge;
import com.mekaflow.forge.net.MekaFlowNetwork;
import com.mekaflow.forge.provider.ProcessProviderRegistry;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

import java.util.concurrent.atomic.AtomicReference;

@Mod(MekaFlowForge.MOD_ID)
public final class MekaFlowForge {

    public static final String MOD_ID = "mekaflow";
    public static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicReference<RecipeGraphIndex> LIVE_INDEX =
            new AtomicReference<>(RecipeGraphIndex.empty());

    public MekaFlowForge(FMLJavaModLoadingContext context) {
        IEventBus modBus = context.getModEventBus();
        LOGGER.info("Initializing MekaFlow (1.20.1 Forge). Detected optional integrations: {}",
                ModIntegrations.detectSummary());
        ProcessProviderRegistry.initialize();
        MekaFlowNetwork.register();
        registerServerEvents();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            MekaFlowClientForge.register(modBus);
        }
    }

    public static RecipeGraphIndex liveIndex() {
        return LIVE_INDEX.get();
    }

    public static void updateLiveIndex(RecipeGraphIndex index) {
        if (index != null) {
            LIVE_INDEX.set(index);
        }
    }

    private static void registerServerEvents() {
        MinecraftForge.EVENT_BUS.addListener(MekaFlowForge::onPlayerLoggedIn);
        MinecraftForge.EVENT_BUS.addListener(MekaFlowForge::onPlayerLoggedOut);
        MinecraftForge.EVENT_BUS.addListener(MekaFlowForge::onContainerOpen);
        MinecraftForge.EVENT_BUS.addListener(MekaFlowForge::onServerStopped);
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            MekaFlowNetwork.sendServerHello(player);
        }
    }

    private static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Ae2ServerBridge.forget(player.getUUID());
        }
    }

    private static void onContainerOpen(PlayerContainerEvent.Open event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            AbstractContainerMenu menu = event.getContainer();
            Ae2ServerBridge.track(player, menu);
        }
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        Ae2ServerBridge.clear();
    }
}
