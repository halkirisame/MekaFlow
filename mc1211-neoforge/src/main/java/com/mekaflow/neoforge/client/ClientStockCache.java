package com.mekaflow.neoforge.client;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.extract.IngredientKeyMapper;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import java.math.BigInteger;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Client-side merge of the three possible stock sources.
 *
 * <ul>
 *   <li>{@link StockSource#SERVER_LIVE}: exact snapshot returned by a MekaFlow server.</li>
 *   <li>{@link StockSource#CLIENT_TERMINAL_CACHE}: last ME terminal repository seen locally.</li>
 *   <li>{@link StockSource#INVENTORY_ONLY}: no ME data available at all.</li>
 * </ul>
 *
 * <p>The class itself contains no AE2 imports. The optional AE2 terminal capture happens in
 * {@code Ae2ClientStockCapture}, which is only invoked after the runtime AE2 check.</p>
 */
public final class ClientStockCache {

    public enum StockSource {
        SERVER_LIVE,
        CLIENT_TERMINAL_CACHE,
        INVENTORY_ONLY
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object LOCK = new Object();
    private static final CopyOnWriteArrayList<Runnable> LISTENERS = new CopyOnWriteArrayList<>();

    private static volatile boolean serverModPresent;
    private static volatile StockSource source = StockSource.INVENTORY_ONLY;
    private static volatile long lastUpdatedEpochMs;
    private static volatile long clientTerminalUpdatedEpochMs;
    private static volatile int lastServerRequestId;
    private static volatile Map<ResourceKey, BigRational> serverSnapshot = Map.of();
    private static volatile Map<ResourceKey, BigRational> clientTerminalSnapshot = Map.of();

    private ClientStockCache() {
    }

    /**
     * Called by {@code ServerHelloPacket} after a compatible server hello.
     */
    public static void setServerModPresent(boolean present) {
        synchronized (LOCK) {
            serverModPresent = present;
            if (!present) {
                serverSnapshot = Map.of();
                lastServerRequestId = 0;
                source = clientTerminalSnapshot.isEmpty()
                        ? StockSource.INVENTORY_ONLY
                        : StockSource.CLIENT_TERMINAL_CACHE;
                lastUpdatedEpochMs = clientTerminalSnapshot.isEmpty()
                        ? 0L
                        : clientTerminalUpdatedEpochMs;
            }
        }
        notifyListeners();
    }

    public static boolean isServerModPresent() {
        return serverModPresent;
    }

    public static StockSource source() {
        return source;
    }

    public static long lastUpdatedEpochMs() {
        return lastUpdatedEpochMs;
    }

    public static int lastServerRequestId() {
        return lastServerRequestId;
    }

    public static Map<ResourceKey, BigRational> serverSnapshot() {
        return serverSnapshot;
    }

    public static Map<ResourceKey, BigRational> clientTerminalSnapshot() {
        return clientTerminalSnapshot;
    }

    /**
     * Applies an exact S2C snapshot. Only non-zero, correctly formed entries are kept.
     */
    public static void applyServerSnapshot(int requestId,
                                           boolean gridAvailable,
                                           long serverTimeMillis,
                                           Map<String, String> exactAmounts) {
        Map<ResourceKey, BigRational> parsed = gridAvailable
                ? parseExactAmounts(exactAmounts)
                : Map.of();
        long timestamp = serverTimeMillis > 0L
                ? serverTimeMillis
                : System.currentTimeMillis();

        synchronized (LOCK) {
            lastServerRequestId = requestId;
            if (gridAvailable) {
                serverSnapshot = parsed;
                source = StockSource.SERVER_LIVE;
                lastUpdatedEpochMs = timestamp;
            } else {
                serverSnapshot = Map.of();
                source = clientTerminalSnapshot.isEmpty()
                        ? StockSource.INVENTORY_ONLY
                        : StockSource.CLIENT_TERMINAL_CACHE;
                lastUpdatedEpochMs = clientTerminalSnapshot.isEmpty()
                        ? 0L
                        : clientTerminalUpdatedEpochMs;
            }
        }
        notifyListeners();
    }

    /**
     * Replaces the Mode B cache from the last opened ME terminal.
     *
     * <p>This is always kept fresh, even in Mode A, so a server that disappears or reports an
     * unavailable grid still has a recent fallback.</p>
     */
    public static void updateClientTerminalSnapshot(Map<ResourceKey, BigRational> snapshot,
                                                    long capturedAtEpochMs) {
        Map<ResourceKey, BigRational> copy = copySnapshot(snapshot);
        long timestamp = capturedAtEpochMs > 0L
                ? capturedAtEpochMs
                : System.currentTimeMillis();

        boolean changed;
        boolean sourceChanged;
        synchronized (LOCK) {
            changed = !copy.equals(clientTerminalSnapshot);
            clientTerminalSnapshot = copy;
            clientTerminalUpdatedEpochMs = timestamp;
            sourceChanged = false;
            if (!serverModPresent || source != StockSource.SERVER_LIVE) {
                sourceChanged = source != StockSource.CLIENT_TERMINAL_CACHE;
                source = StockSource.CLIENT_TERMINAL_CACHE;
                lastUpdatedEpochMs = timestamp;
            }
        }
        if (changed || sourceChanged) {
            notifyListeners();
        }
    }

    /**
     * Builds the final stock pool passed to the core solver.
     */
    public static Map<ResourceKey, BigRational> buildEffectiveStock(boolean includeInventory,
                                                                    boolean includeMe) {
        Map<ResourceKey, BigRational> result = new HashMap<>();
        if (includeInventory) {
            addPlayerInventory(result);
        }
        if (includeMe) {
            synchronized (LOCK) {
                mergeInto(result, effectiveMeStockLocked());
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Currently effective ME snapshot, according to the active source.
     */
    public static Map<ResourceKey, BigRational> effectiveMeStock() {
        synchronized (LOCK) {
            return effectiveMeStockLocked();
        }
    }

    /**
     * Alias matching the specification's {@code meStockSnapshot} field name.
     */
    public static Map<ResourceKey, BigRational> meStockSnapshot() {
        return effectiveMeStock();
    }

    public static void clearOnDisconnect() {
        synchronized (LOCK) {
            serverModPresent = false;
            serverSnapshot = Map.of();
            clientTerminalSnapshot = Map.of();
            source = StockSource.INVENTORY_ONLY;
            lastUpdatedEpochMs = 0L;
            clientTerminalUpdatedEpochMs = 0L;
            lastServerRequestId = 0;
        }
        notifyListeners();
    }

    public static void addListener(Runnable listener) {
        if (listener != null) {
            LISTENERS.addIfAbsent(listener);
        }
    }

    public static void removeListener(Runnable listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    private static Map<ResourceKey, BigRational> effectiveMeStockLocked() {
        return switch (source) {
            case SERVER_LIVE -> serverSnapshot;
            case CLIENT_TERMINAL_CACHE -> clientTerminalSnapshot;
            case INVENTORY_ONLY -> Map.of();
        };
    }

    private static Map<ResourceKey, BigRational> parseExactAmounts(
            Map<String, String> exactAmounts) {
        if (exactAmounts == null || exactAmounts.isEmpty()) {
            return Map.of();
        }

        Map<String, ResourceKey> knownByCanonical = new HashMap<>();
        for (ResourceKey key : serverSnapshot.keySet()) {
            knownByCanonical.put(key.canonicalId(), key);
        }
        for (ResourceKey key : clientTerminalSnapshot.keySet()) {
            knownByCanonical.put(key.canonicalId(), key);
        }

        Map<ResourceKey, BigRational> parsed = new HashMap<>();
        int invalid = 0;
        for (Map.Entry<String, String> entry : exactAmounts.entrySet()) {
            String canonical = entry.getKey();
            String amountText = entry.getValue();
            if (canonical == null || amountText == null) {
                invalid++;
                continue;
            }
            canonical = canonical.trim();
            amountText = amountText.trim();
            if (canonical.isEmpty() || amountText.isEmpty()) {
                invalid++;
                continue;
            }

            try {
                BigInteger amount = new BigInteger(amountText);
                if (amount.signum() <= 0) {
                    continue;
                }
                ResourceKey parsedKey = ResourceKey.parseCanonical(canonical, "");
                ResourceKey known = knownByCanonical.get(parsedKey.canonicalId());
                if (known != null) {
                    parsedKey = new ResourceKey(
                            parsedKey.kind(),
                            parsedKey.id(),
                            parsedKey.variantHash(),
                            known.displayName()
                    );
                }
                parsed.merge(parsedKey, BigRational.of(amount), BigRational::add);
            } catch (RuntimeException exception) {
                invalid++;
            }
        }

        if (invalid > 0) {
            LOGGER.warn("Ignored {} invalid ME stock snapshot entries", invalid);
        }
        return Map.copyOf(parsed);
    }

    private static Map<ResourceKey, BigRational> copySnapshot(
            Map<ResourceKey, BigRational> snapshot) {
        if (snapshot == null || snapshot.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<ResourceKey, BigRational> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, BigRational> entry : snapshot.entrySet()) {
            ResourceKey key = entry.getKey();
            BigRational amount = entry.getValue();
            if (key == null || amount == null || !amount.isPositive()) {
                continue;
            }
            copy.merge(key, amount, BigRational::add);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void addPlayerInventory(Map<ResourceKey, BigRational> result) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        Inventory inventory = minecraft.player.getInventory();
        for (ItemStack stack : inventory.items) {
            addStack(result, stack);
        }
        for (ItemStack stack : inventory.offhand) {
            addStack(result, stack);
        }
    }

    private static void addStack(Map<ResourceKey, BigRational> result, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return;
        }
        IngredientKeyMapper.fromItemStack(stack).ifPresent(conversion ->
                result.merge(conversion.key(), conversion.amount(), BigRational::add));
    }

    private static void mergeInto(Map<ResourceKey, BigRational> target,
                                  Map<ResourceKey, BigRational> sourceMap) {
        for (Map.Entry<ResourceKey, BigRational> entry : sourceMap.entrySet()) {
            target.merge(entry.getKey(), entry.getValue(), BigRational::add);
        }
    }

    private static void notifyListeners() {
        List<Runnable> listeners = List.copyOf(LISTENERS);
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException exception) {
                LOGGER.warn("A ME stock cache listener failed: {}", exception.getMessage());
            }
        }
    }
}
