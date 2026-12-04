package com.mekaflow.neoforge.ae2;

import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.net.MeStockQueryResult;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Optional-AE2 reflection bridge used by common code and the packet layer.
 *
 * <p>Every AE2 type lives behind {@code ServerMeGridTracker}, which is only touched after
 * {@link ModIntegrations#AE2} has been confirmed present. Keeping this bridge free of AE2 imports
 * means class-loading this class, or a packet that calls it, can never fail on an AE2-less
 * installation.</p>
 */
public final class Ae2ServerBridge {

    private static final String TRACKER_CLASS = "com.mekaflow.neoforge.ae2.ServerMeGridTracker";
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object LOCK = new Object();

    private static volatile boolean unavailable;
    private static volatile Class<?> trackerClass;
    private static volatile Method queryMethod;
    private static volatile Method trackMethod;
    private static volatile Method forgetMethod;
    private static volatile Method clearMethod;

    private Ae2ServerBridge() {
    }

    public static Optional<MeStockQueryResult> query(UUID playerId, List<String> canonicalKeys) {
        long now = System.currentTimeMillis();
        if (playerId == null || !ModIntegrations.isLoaded(ModIntegrations.AE2)) {
            return Optional.of(MeStockQueryResult.unavailable(now));
        }
        if (!ensureTracker()) {
            return Optional.of(MeStockQueryResult.unavailable(now));
        }

        try {
            Object result = queryMethod.invoke(null, playerId,
                    canonicalKeys == null ? List.of() : canonicalKeys);
            if (result instanceof Optional<?> optional) {
                if (optional.isEmpty()) {
                    return Optional.empty();
                }
                Object value = optional.get();
                if (value instanceof MeStockQueryResult stock) {
                    return Optional.of(stock);
                }
            }
            return Optional.of(MeStockQueryResult.unavailable(now));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            LOGGER.warn("ME stock query failed through the AE2 bridge: {}", exception.getMessage());
            return Optional.of(MeStockQueryResult.unavailable(now));
        }
    }

    public static void track(ServerPlayer player, AbstractContainerMenu menu) {
        if (player == null || menu == null || !ModIntegrations.isLoaded(ModIntegrations.AE2)) {
            return;
        }
        if (!ensureTracker()) {
            return;
        }
        invoke(trackMethod, player, menu);
    }

    public static void forget(UUID playerId) {
        if (playerId == null || !ModIntegrations.isLoaded(ModIntegrations.AE2)) {
            return;
        }
        if (!ensureTracker()) {
            return;
        }
        invoke(forgetMethod, playerId);
    }

    public static void clear() {
        if (!ModIntegrations.isLoaded(ModIntegrations.AE2)) {
            return;
        }
        if (!ensureTracker()) {
            return;
        }
        invoke(clearMethod);
    }

    private static boolean ensureTracker() {
        Class<?> known = trackerClass;
        if (known != null) {
            return true;
        }
        if (unavailable) {
            return false;
        }

        synchronized (LOCK) {
            if (trackerClass != null) {
                return true;
            }
            if (unavailable) {
                return false;
            }
            try {
                Class<?> loaded = Class.forName(TRACKER_CLASS);
                queryMethod = loaded.getMethod("query", UUID.class, List.class);
                trackMethod = loaded.getMethod("trackContainer",
                        ServerPlayer.class, AbstractContainerMenu.class);
                forgetMethod = loaded.getMethod("forget", UUID.class);
                clearMethod = loaded.getMethod("clear");
                trackerClass = loaded;
                return true;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                unavailable = true;
                LOGGER.warn("AE2 server stock tracker is unavailable: {}", exception.getMessage());
                return false;
            }
        }
    }

    private static void invoke(Method method, Object... arguments) {
        if (method == null) {
            return;
        }
        try {
            method.invoke(null, arguments);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            LOGGER.warn("AE2 server stock bridge call failed: {}", exception.getMessage());
        }
    }
}
