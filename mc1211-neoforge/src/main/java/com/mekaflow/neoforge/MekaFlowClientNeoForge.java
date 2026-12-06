package com.mekaflow.neoforge;

import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.client.ClientStockCache;
import com.mekaflow.neoforge.client.ClientStockEvents;
import com.mekaflow.neoforge.client.RecipeDumpCommand;
import com.mekaflow.neoforge.client.ui.ChartSessionState;
import com.mekaflow.neoforge.client.ui.FlowChartScreen;
import com.mekaflow.neoforge.client.ui.ResourceIconRenderer;
import com.mekaflow.neoforge.extract.JeiRecipeScreenOverlay;
import com.mekaflow.neoforge.extract.UnifiedRecipeCollector;
import com.mekaflow.neoforge.extract.ViewerHoverBridge;
import com.mekaflow.neoforge.net.ClientPacketHooks;
import com.mekaflow.neoforge.net.QueryMeStockPacket;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.util.Optional;

/**
 * Client-only initialization, key mappings, and the global T / Y chart shortcut.
 */
public final class MekaFlowClientNeoForge {

    public static final KeyMapping OPEN_UPSTREAM = new KeyMapping(
            "key.mekaflow.open_upstream",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_T,
            "key.categories.mekaflow"
    );

    public static final KeyMapping OPEN_DOWNSTREAM = new KeyMapping(
            "key.mekaflow.open_downstream",
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_Y,
            "key.categories.mekaflow"
    );

    @FunctionalInterface
    public interface ChartScreenOpener {
        void open(ChartSessionState state, Screen parent);
    }

    private static volatile ChartScreenOpener chartScreenOpener =
            (state, parent) -> MekaFlowNeoForge.LOGGER.debug(
                    "MekaFlow chart ready for {} but no FlowChartScreen opener is registered",
                    state.rootResource());

    private MekaFlowClientNeoForge() {
    }

    public static void register(IEventBus modBus) {
        modBus.addListener(MekaFlowClientNeoForge::onRegisterKeyMappings);
        modBus.addListener(MekaFlowClientNeoForge::onRegisterReloadListeners);
        NeoForge.EVENT_BUS.addListener(MekaFlowClientNeoForge::onKeyPressedPre);
        NeoForge.EVENT_BUS.addListener(MekaFlowClientNeoForge::onLoggingOut);
        ClientStockEvents.register();
        RecipeDumpCommand.register();
        ClientPacketHooks.install(
                protocolVersion -> ClientStockCache.setServerModPresent(true),
                ClientStockCache::applyServerSnapshot,
                MekaFlowClientNeoForge::isServerChannelAvailable
        );
        setChartScreenOpener((state, parent) ->
                Minecraft.getInstance().setScreen(new FlowChartScreen(parent)));
        UnifiedRecipeCollector.setIndexRebuiltListener(() -> ChartSessionState.getInstance().onIndexRebuilt());
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            JeiRecipeScreenOverlay.register();
        }
    }

    public static void openChart(ResourceKey resource, ChartDirection direction, Screen parent) {
        if (resource == null) {
            return;
        }
        try {
            ChartSessionState state = ChartSessionState.getInstance();
            state.openFor(resource, direction);
            chartScreenOpener.open(state, parent);
        } catch (RuntimeException | LinkageError exception) {
            MekaFlowNeoForge.LOGGER.warn("Unable to open the MekaFlow chart for {}: {}",
                    resource, exception.getMessage());
        }
    }

    /**
     * Installs the factory that opens the chart screen. Called once from {@link #register}; kept
     * public so a future client bootstrap can replace it without touching the input hook.
     */
    public static void setChartScreenOpener(ChartScreenOpener opener) {
        chartScreenOpener = opener != null
                ? opener
                : (state, parent) -> MekaFlowNeoForge.LOGGER.debug(
                        "MekaFlow chart ready for {} but no FlowChartScreen opener is registered",
                        state.rootResource());
    }

    private static void onRegisterKeyMappings(RegisterKeyMappingsEvent event) {
        event.register(OPEN_UPSTREAM);
        event.register(OPEN_DOWNSTREAM);
    }

    private static void onKeyPressedPre(ScreenEvent.KeyPressed.Pre event) {
        int keyCode = event.getKeyCode();
        int scanCode = event.getScanCode();
        boolean upstream = !OPEN_UPSTREAM.isUnbound() && OPEN_UPSTREAM.matches(keyCode, scanCode);
        boolean downstream = !OPEN_DOWNSTREAM.isUnbound() && OPEN_DOWNSTREAM.matches(keyCode, scanCode);
        if (!upstream && !downstream) {
            return;
        }
        Screen screen = event.getScreen();
        if (screen == null || isChartScreen(screen)) {
            return;
        }
        if (ViewerHoverBridge.isViewerSearchFocused()) {
            return;
        }
        if (screen.getFocused() instanceof EditBox editBox && editBox.canConsumeInput()) {
            return;
        }

        Optional<ResourceKey> hovered = ViewerHoverBridge.getHoveredResource(
                screen, guiMouseX(), guiMouseY());
        if (hovered.isEmpty()) {
            return;
        }

        ChartDirection direction;
        if (downstream && !upstream) {
            direction = ChartDirection.DOWNSTREAM;
        } else if (Screen.hasShiftDown()) {
            direction = ChartDirection.BIDIRECTIONAL;
        } else {
            direction = ChartDirection.UPSTREAM;
        }

        openChart(hovered.get(), direction, screen);
        event.setCanceled(true);
    }

    private static boolean isChartScreen(Screen screen) {
        return screen instanceof FlowChartScreen;
    }

    private static boolean isServerChannelAvailable() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return false;
        }
        ClientPacketListener connection = minecraft.getConnection();
        return connection != null && connection.hasChannel(QueryMeStockPacket.TYPE);
    }

    private static double guiMouseX() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null) {
            return 0.0d;
        }
        int screenWidth = minecraft.getWindow().getScreenWidth();
        if (screenWidth <= 0) {
            return 0.0d;
        }
        return minecraft.mouseHandler.xpos()
                * minecraft.getWindow().getGuiScaledWidth() / (double) screenWidth;
    }

    private static double guiMouseY() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null) {
            return 0.0d;
        }
        int screenHeight = minecraft.getWindow().getScreenHeight();
        if (screenHeight <= 0) {
            return 0.0d;
        }
        return minecraft.mouseHandler.ypos()
                * minecraft.getWindow().getGuiScaledHeight() / (double) screenHeight;
    }

    private static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> ResourceIconRenderer.clearCache());
    }

    private static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientStockCache.clearOnDisconnect();
        UnifiedRecipeCollector.resetOnDisconnect();
        ChartSessionState.getInstance().clearOnDisconnect();
    }
}
