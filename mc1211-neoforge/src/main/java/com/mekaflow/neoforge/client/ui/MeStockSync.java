package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.client.ClientStockCache;
import com.mekaflow.neoforge.net.MekaFlowNetwork;
import net.minecraft.client.Minecraft;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Sends ME stock queries for the visible chart and re-solves once an updated S2C snapshot
 * arrives. Rapid consecutive queries are coalesced client-side so the server's 500 ms rate
 * limiter never silently drops the latest chart's key set.
 */
final class MeStockSync {

    private static final long CLIENT_COALESCE_INTERVAL_MS = 550L;
    private static final ScheduledExecutorService DEBOUNCE_EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mekaflow-me-stock-debounce");
                thread.setDaemon(true);
                return thread;
            });

    private final Runnable onSnapshot;
    private int pendingRequestId;
    private int lastAppliedServerRequestId;
    private long lastSentEpochMs;
    private Set<ResourceKey> deferredResources;
    private ScheduledFuture<?> deferredTask;
    private boolean listenerInstalled;

    MeStockSync(Runnable onSnapshot) {
        this.onSnapshot = onSnapshot;
    }

    synchronized void request(FlowGraph graph, boolean includeMe, boolean stockDiffEnabled) {
        if (!includeMe || !stockDiffEnabled || graph == null) {
            return;
        }
        if (!ClientStockCache.isServerModPresent()) {
            return;
        }
        installListener();
        Set<ResourceKey> resources = new LinkedHashSet<>();
        for (FlowNode node : graph.nodes().values()) {
            resources.add(node.primaryResource());
        }
        // Also query tag alternatives of visible recipes (capped well below packet limits) so live stock
        // can prefer in-stock tag candidates when stock-diff is enabled.
        for (FlowNode node : graph.nodes().values()) {
            if (node.recipe() == null || resources.size() >= 1500) {
                continue;
            }
            for (IngredientSlot slot : node.recipe().inputs()) {
                if (slot.catalyst() || slot.candidates().size() <= 1) {
                    continue;
                }
                for (ResourceKey candidate : slot.candidates()) {
                    if (resources.size() >= 1500) {
                        break;
                    }
                    resources.add(candidate);
                }
            }
        }
        long now = System.currentTimeMillis();
        long remainingMs = CLIENT_COALESCE_INTERVAL_MS - (now - lastSentEpochMs);
        if (remainingMs > 0L) {
            this.deferredResources = resources;
            if (deferredTask == null || deferredTask.isDone()) {
                deferredTask = DEBOUNCE_EXECUTOR.schedule(
                        this::dispatchDeferredOnClientThread,
                        remainingMs,
                        TimeUnit.MILLISECONDS
                );
            }
            return;
        }
        sendNow(resources, now);
    }

    public synchronized void cancelPending() {
        deferredResources = null;
        pendingRequestId = 0;
        if (deferredTask != null) {
            deferredTask.cancel(false);
            deferredTask = null;
        }
    }

    private void dispatchDeferredOnClientThread() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) {
            return;
        }
        minecraft.execute(() -> {
            Set<ResourceKey> resources;
            synchronized (this) {
                resources = deferredResources;
                deferredResources = null;
                deferredTask = null;
                if (resources == null || !ClientStockCache.isServerModPresent()) {
                    return;
                }
                sendNow(resources, System.currentTimeMillis());
            }
        });
    }

    private void sendNow(Set<ResourceKey> resources, long now) {
        int requestId = MekaFlowNetwork.queryMeStockFor(resources);
        if (requestId > 0) {
            ClientStockCache.recordPendingServerQuery(requestId, resources);
            this.pendingRequestId = requestId;
            this.lastSentEpochMs = now;
        }
    }

    private void installListener() {
        if (!listenerInstalled) {
            ClientStockCache.addListener(this::onStockCacheUpdated);
            listenerInstalled = true;
        }
    }

    private void onStockCacheUpdated() {
        boolean shouldRecompute;
        synchronized (this) {
            int latest = ClientStockCache.lastServerRequestId();
            shouldRecompute = pendingRequestId > 0
                    && latest > 0
                    && latest != lastAppliedServerRequestId;
            if (shouldRecompute) {
                lastAppliedServerRequestId = latest;
                if (latest >= pendingRequestId) {
                    pendingRequestId = 0;
                }
            }
        }
        if (shouldRecompute) {
            onSnapshot.run();
        }
    }
}
