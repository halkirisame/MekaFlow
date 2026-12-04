package com.mekaflow.neoforge;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.neoforge.ae2.Ae2ServerBridge;
import com.mekaflow.neoforge.net.MekaFlowNetwork;
import com.mekaflow.neoforge.provider.ProcessProviderRegistry;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;

import java.util.concurrent.atomic.AtomicReference;

@Mod(MekaFlowNeoForge.MOD_ID)
public final class MekaFlowNeoForge {

    public static final String MOD_ID = "mekaflow";
    public static final Logger LOGGER = LogUtils.getLogger();

    private static final AtomicReference<RecipeGraphIndex> LIVE_INDEX =
            new AtomicReference<>(RecipeGraphIndex.empty());

    public MekaFlowNeoForge(IEventBus modEventBus, ModContainer modContainer) {
        LOGGER.info("Initializing MekaFlow (1.21.1 NeoForge). Detected optional integrations: {}",
                ModIntegrations.detectSummary());
        ProcessProviderRegistry.initialize();
        modEventBus.addListener(MekaFlowNetwork::register);
        registerServerEvents();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            MekaFlowClientNeoForge.register(modEventBus);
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
        NeoForge.EVENT_BUS.addListener(MekaFlowNeoForge::onPlayerLoggedIn);
        NeoForge.EVENT_BUS.addListener(MekaFlowNeoForge::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener(MekaFlowNeoForge::onContainerOpen);
        NeoForge.EVENT_BUS.addListener(MekaFlowNeoForge::onServerStopped);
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
