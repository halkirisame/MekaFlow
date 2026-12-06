package com.mekaflow.neoforge.ae2;

import appeng.api.implementations.blockentities.IMEChest;
import appeng.api.networking.IGrid;
import appeng.api.networking.IGridNode;
import appeng.api.networking.security.IActionHost;
import appeng.api.networking.storage.IStorageService;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.menu.me.common.MEStorageMenu;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.net.MeStockQueryResult;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.slf4j.Logger;

import java.lang.ref.WeakReference;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side tracker of the last authorised ME storage menu each player opened.
 *
 * <p>Tracking the menu, instead of accepting coordinates from the client, guarantees that a
 * player can only query a grid they already proved access to by opening an AE2 terminal. The
 * cached inventory is read strictly read-only as required by the AE2 storage service contract;
 * no {@code KeyCounter} mutation method is ever called.</p>
 *
 * <p>This class references AE2 types directly and is loaded reflectively only after AE2 is
 * confirmed present.</p>
 */
public final class ServerMeGridTracker {

    public static final long MIN_QUERY_INTERVAL_MS = 500L;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object LOCK = new Object();
    private static final Map<UUID, TrackedGrid> TRACKED = new HashMap<>();
    private static final Map<UUID, Long> LAST_QUERY = new HashMap<>();

    private ServerMeGridTracker() {
    }

    /**
     * Records the grid behind a newly opened container if it is an AE2 storage menu.
     */
    public static void trackContainer(ServerPlayer player, AbstractContainerMenu menu) {
        if (player == null || !(menu instanceof MEStorageMenu storageMenu)) {
            return;
        }

        IGridNode node = storageMenu.getGridNode();
        if (node == null) {
            Object host = storageMenu.getHost();
            if (host instanceof IActionHost actionHost && !(host instanceof IMEChest)) {
                node = actionHost.getActionableNode();
            }
        }
        if (node == null) {
            return;
        }
        IGrid grid = node.getGrid();
        if (grid == null || grid.isEmpty()) {
            return;
        }

        synchronized (LOCK) {
            TRACKED.put(player.getUUID(), new TrackedGrid(new WeakReference<>(node)));
        }
    }

    /** Clears only the tracked grid reference while preserving the query rate-limit timestamp. */
    private static void forgetGrid(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (LOCK) {
            TRACKED.remove(playerId);
        }
    }

    public static void forget(UUID playerId) {
        if (playerId == null) {
            return;
        }
        synchronized (LOCK) {
            TRACKED.remove(playerId);
            LAST_QUERY.remove(playerId);
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            TRACKED.clear();
            LAST_QUERY.clear();
        }
    }

    /**
     * Reads the requested subset of the tracked grid's cached inventory.
     *
     * <p>An empty {@link Optional} means the request was throttled. A present result with
     * {@code gridAvailable == false} means the player has no live, authorised grid and the client
     * should fall back to its local terminal cache.</p>
     */
    public static Optional<MeStockQueryResult> query(UUID playerId, List<String> canonicalKeys) {
        if (playerId == null) {
            return Optional.of(MeStockQueryResult.unavailable(System.currentTimeMillis()));
        }

        long now = System.currentTimeMillis();
        TrackedGrid tracked;
        synchronized (LOCK) {
            Long previous = LAST_QUERY.get(playerId);
            if (previous != null && now - previous < MIN_QUERY_INTERVAL_MS) {
                return Optional.empty();
            }
            LAST_QUERY.put(playerId, now);
            tracked = TRACKED.get(playerId);
        }

        if (tracked == null) {
            return Optional.of(MeStockQueryResult.unavailable(now));
        }

        try {
            IGridNode node = tracked.node().get();
            if (node == null || !node.isActive()) {
                forgetGrid(playerId);
                return Optional.of(MeStockQueryResult.unavailable(now));
            }

            IGrid grid = node.getGrid();
            if (grid == null || grid.isEmpty()) {
                forgetGrid(playerId);
                return Optional.of(MeStockQueryResult.unavailable(now));
            }

            IStorageService storageService = grid.getStorageService();
            if (storageService == null) {
                return Optional.of(MeStockQueryResult.unavailable(now));
            }
            KeyCounter cachedInventory = storageService.getCachedInventory();
            if (cachedInventory == null) {
                return Optional.of(MeStockQueryResult.unavailable(now));
            }

            return Optional.of(new MeStockQueryResult(
                    true,
                    now,
                    collect(cachedInventory, canonicalKeys)
            ));
        } catch (RuntimeException exception) {
            LOGGER.warn("Unable to read the AE2 ME grid inventory for {}: {}",
                    playerId, exception.getMessage());
            forgetGrid(playerId);
            return Optional.of(MeStockQueryResult.unavailable(now));
        }
    }

    private static Map<String, String> collect(KeyCounter cachedInventory,
                                               Iterable<String> canonicalKeys) {
        Set<String> requested = new HashSet<>();
        Set<String> requestedIds = new HashSet<>();
        if (canonicalKeys != null) {
            for (String key : canonicalKeys) {
                if (key == null) {
                    continue;
                }
                requested.add(key);
                try {
                    requestedIds.add(ResourceKey.parseCanonical(key, "").id());
                } catch (IllegalArgumentException ignored) {
                    // Unparseable key will never match a mapped ResourceKey
                }
            }
        }
        if (requested.isEmpty()) {
            return Map.of();
        }

        Map<String, BigInteger> totals = new HashMap<>();
        for (AEKey aeKey : cachedInventory.keySet()) {
            long amount = cachedInventory.get(aeKey);
            if (amount <= 0L) {
                continue;
            }
            // Cheap ID pre-filter avoids allocating ItemStack + NBT hash + display name for unrelated ME entries
            var aeId = aeKey.getId();
            if (aeId != null && !requestedIds.contains(aeId.toString())) {
                continue;
            }
            Optional<ResourceKey> mapped = Ae2StockMapper.mapKey(aeKey);
            if (mapped.isEmpty()) {
                continue;
            }
            String canonicalId = mapped.get().canonicalId();
            if (!requested.contains(canonicalId)) {
                continue;
            }
            totals.merge(canonicalId, BigInteger.valueOf(amount), BigInteger::add);
        }

        Map<String, String> exactAmounts = new HashMap<>(totals.size());
        totals.forEach((key, amount) -> exactAmounts.put(key, amount.toString()));
        return Map.copyOf(exactAmounts);
    }

    private record TrackedGrid(WeakReference<IGridNode> node) {
    }
}
