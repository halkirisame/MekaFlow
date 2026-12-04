package com.mekaflow.forge.client;

import com.mekaflow.forge.ModIntegrations;
import com.mojang.logging.LogUtils;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.slf4j.Logger;

import java.lang.reflect.Method;

/**
 * Registers the client hooks that keep the Mode B ME terminal cache fresh.
 *
 * <p>The AE2 capture class is resolved reflectively after checking
 * {@link ModIntegrations#AE2}, so this always-loaded client class never links against AE2.</p>
 */
public final class ClientStockEvents {

    private static final String CAPTURE_CLASS = "com.mekaflow.forge.client.Ae2ClientStockCapture";
    private static final int CAPTURE_INTERVAL_TICKS = 20;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object CAPTURE_LOCK = new Object();

    private static volatile Method captureMethod;
    private static volatile boolean captureUnavailable;
    private static int tickCounter;

    private ClientStockEvents() {
    }

    public static void register() {
        MinecraftForge.EVENT_BUS.addListener(ClientStockEvents::onClientTick);
        MinecraftForge.EVENT_BUS.addListener(ClientStockEvents::onScreenClosing);
    }

    private static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        tickCounter++;
        if (tickCounter % CAPTURE_INTERVAL_TICKS != 0) {
            return;
        }
        captureNow();
    }

    private static void onScreenClosing(ScreenEvent.Closing event) {
        captureNow();
    }

    private static void captureNow() {
        if (!ModIntegrations.isLoaded(ModIntegrations.AE2)) {
            return;
        }
        Method method = captureMethod();
        if (method == null) {
            return;
        }
        try {
            method.invoke(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to capture the AE2 ME terminal stock: {}",
                    exception.getMessage());
        }
    }

    private static Method captureMethod() {
        Method known = captureMethod;
        if (known != null) {
            return known;
        }
        if (captureUnavailable) {
            return null;
        }

        synchronized (CAPTURE_LOCK) {
            if (captureMethod != null) {
                return captureMethod;
            }
            if (captureUnavailable) {
                return null;
            }
            try {
                Class<?> captureClass = Class.forName(CAPTURE_CLASS);
                captureMethod = captureClass.getMethod("captureNow");
                return captureMethod;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                captureUnavailable = true;
                LOGGER.warn("AE2 client terminal capture is unavailable: {}",
                        exception.getMessage());
                return null;
            }
        }
    }
}
