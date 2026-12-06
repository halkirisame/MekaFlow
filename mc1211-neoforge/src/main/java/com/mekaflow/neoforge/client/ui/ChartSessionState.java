package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.export.ChartJsonCodec;
import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowGraphSolver;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphMode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.graph.NodeOverride;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.SugiyamaLayoutEngine;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.client.ClientStockCache;
import com.mekaflow.neoforge.extract.UnifiedRecipeCollector;
import com.mekaflow.neoforge.provider.DefaultStopListLoader;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Objects;

/**
 * Persistent state behind the flowchart screen.
 *
 * <p>A single instance is shared across screen open/close cycles. Solving and layout are cached
 * here; only explicit edits or a freshly received ME snapshot trigger {@link #recompute()}.</p>
 */
public final class ChartSessionState {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ChartSessionState INSTANCE = new ChartSessionState();

    private final ChartSettings settings = new ChartSettings();
    private final ChartViewport viewport = new ChartViewport();
    private final MeStockSync stockSync = new MeStockSync(this::recompute);
    private final Deque<HistoryEntry> history = new ArrayDeque<>();

    private ResourceKey rootResource;
    private ChartConfig config;
    private FlowGraph graph;
    private ChartLayout layout;
    private String selectedNodeId;
    private String searchQuery = "";
    private boolean fitPending;
    private boolean summaryOpen;
    private int summaryTab;
    private boolean viewingSnapshot;

    private ChartSessionState() {
    }

    public static ChartSessionState getInstance() {
        return INSTANCE;
    }

    public ChartSettings settings() {
        return settings;
    }

    public ResourceKey rootResource() {
        return rootResource;
    }

    public ChartConfig config() {
        return config;
    }

    public FlowGraph graph() {
        return graph;
    }

    public ChartLayout layout() {
        return layout;
    }

    public ChartViewport viewport() {
        return viewport;
    }

    public String selectedNodeId() {
        return selectedNodeId;
    }

    public FlowNode selectedNode() {
        if (graph == null || selectedNodeId == null) {
            return null;
        }
        return graph.nodes().get(selectedNodeId);
    }

    public String searchQuery() {
        return searchQuery;
    }

    public boolean isSummaryOpen() {
        return summaryOpen;
    }

    public void setSummaryOpen(boolean open) {
        this.summaryOpen = open;
    }

    public int summaryTab() {
        return summaryTab;
    }

    public void setSummaryTab(int tab) {
        this.summaryTab = Math.max(0, Math.min(3, tab));
    }

    public LayoutDirection layoutDirection() {
        return settings.layoutDirection();
    }

    public ChartDirection direction() {
        return settings.direction();
    }

    public CalculationMode calculationMode() {
        return settings.calculationMode();
    }

    public GraphMode graphMode() {
        return settings.graphMode();
    }

    public BigRational targetQuantity() {
        return settings.targetQuantity();
    }

    public int maxDepth() {
        return settings.maxDepth();
    }

    public boolean stockDiffEnabled() {
        return settings.stockDiffEnabled();
    }

    public boolean includeInventory() {
        return settings.includeInventory();
    }

    public boolean includeMe() {
        return settings.includeMe();
    }

    public RecipeTierPolicy recipeTierPolicy() {
        return settings.recipeTierPolicy();
    }

    /**
     * Opens a fresh chart for {@code root} and immediately solves it.
     */
    public void openFor(ResourceKey root, ChartDirection chartDirection) {
        history.clear();
        openInternal(root, chartDirection);
    }

    public boolean isViewingSnapshot() {
        return viewingSnapshot;
    }

    /**
     * Navigates to another resource chart (e.g. a machine's crafting flowchart) while remembering
     * the previous chart and all of its overrides on the back stack.
     */
    public void navigateTo(ResourceKey target, ChartDirection chartDirection) {
        Objects.requireNonNull(target, "target");
        if (rootResource != null) {
            history.push(new HistoryEntry(
                    rootResource,
                    settings.direction(),
                    settings.build(rootResource),
                    settings.layoutDirection(),
                    selectedNodeId
            ));
            while (history.size() > 16) {
                history.removeLast();
            }
        }
        openInternal(target, chartDirection);
    }

    public boolean canNavigateBack() {
        return !history.isEmpty();
    }

    public boolean navigateBack() {
        if (history.isEmpty()) {
            return false;
        }
        HistoryEntry previous = history.pop();
        this.viewingSnapshot = false;
        this.rootResource = previous.root();
        settings.copyFrom(previous.savedConfig());
        settings.setDirection(previous.direction());
        settings.setLayoutDirection(previous.layoutDirection());
        this.selectedNodeId = previous.selectedNodeId();
        this.fitPending = true;
        UnifiedRecipeCollector.triggerRebuildIfStale(MekaFlowNeoForge.liveIndex().recipeCount() == 0);
        recompute();
        requestMeStock();
        return true;
    }

    private void openInternal(ResourceKey root, ChartDirection chartDirection) {
        this.viewingSnapshot = false;
        this.rootResource = Objects.requireNonNull(root, "root");
        settings.setDirection(chartDirection == null ? ChartDirection.UPSTREAM : chartDirection);
        settings.resetOverrides(DefaultStopListLoader.load());
        this.selectedNodeId = null;
        this.fitPending = true;
        UnifiedRecipeCollector.triggerRebuildIfStale(MekaFlowNeoForge.liveIndex().recipeCount() == 0);
        recompute();
        if (graph != null) {
            this.selectedNodeId = graph.rootNodeId();
        }
        requestMeStock();
    }

    /**
     * Applies a JSON-imported chart. When recipes are missing in the current environment and the JSON
     * carries a snapshot graph, opens it in snapshot viewing mode instead of silently replacing nodes.
     */
    public void applyImported(ChartJsonCodec.ImportedChart imported) {
        Objects.requireNonNull(imported, "imported");
        ChartConfig importedConfig = imported.config();
        this.rootResource = importedConfig.rootResource();
        settings.copyFrom(importedConfig);
        // Guard against an empty stop list causing graph explosion on re-solve
        if (!imported.requiresSnapshotFallback() && importedConfig.stopResources().isEmpty()) {
            settings.resetOverrides(DefaultStopListLoader.load());
            for (var e : importedConfig.recipeOverrides().entrySet()) {
                settings.setRecipeOverride(e.getKey(), e.getValue());
            }
            for (var e : importedConfig.nodeOverrides().entrySet()) {
                settings.setNodeOverride(e.getKey(), e.getValue());
            }
        }
        LayoutDirection dir = imported.layoutDirection() == null
                ? LayoutDirection.LEFT_TO_RIGHT
                : imported.layoutDirection();
        settings.setLayoutDirection(dir);
        this.selectedNodeId = null;
        this.fitPending = true;
        if (imported.requiresSnapshotFallback() && imported.snapshotGraph() != null) {
            FlowGraph snap = imported.snapshotGraph();
            this.viewingSnapshot = true;
            this.config = snap.config();
            this.graph = snap;
            this.layout = new SugiyamaLayoutEngine().layout(snap, dir);
            this.selectedNodeId = snap.rootNodeId();
            return;
        }
        this.viewingSnapshot = false;
        recompute();
        if (graph != null) {
            this.selectedNodeId = graph.rootNodeId();
        }
        requestMeStock();
    }

    /**
     * Applies a JSON-imported configuration, preserving the requested layout direction.
     */
    public void applyImported(ChartConfig importedConfig, LayoutDirection importedLayoutDirection) {
        Objects.requireNonNull(importedConfig, "importedConfig");
        this.viewingSnapshot = false;
        this.rootResource = importedConfig.rootResource();
        settings.copyFrom(importedConfig);
        settings.setLayoutDirection(importedLayoutDirection == null
                ? LayoutDirection.LEFT_TO_RIGHT
                : importedLayoutDirection);
        this.selectedNodeId = null;
        this.fitPending = true;
        recompute();
        if (graph != null) {
            this.selectedNodeId = graph.rootNodeId();
        }
        requestMeStock();
    }

    public boolean consumeFitPending() {
        if (!fitPending) {
            return false;
        }
        fitPending = false;
        return true;
    }

    public void onIndexRebuilt() {
        if (rootResource == null || viewingSnapshot) {
            return;
        }
        recompute();
        fitPending = true;
    }

    /**
     * Clears the active chart and navigation history when leaving a world or server so the next
     * session never displays stale nodes from a different recipe set.
     */
    public void clearOnDisconnect() {
        stockSync.cancelPending();
        history.clear();
        viewingSnapshot = false;
        rootResource = null;
        config = null;
        graph = null;
        layout = null;
        selectedNodeId = null;
        searchQuery = "";
        summaryOpen = false;
        fitPending = false;
    }

    public void setSelectedNodeId(String nodeId) {
        this.selectedNodeId = nodeId;
    }

    public void setSearchQuery(String query) {
        this.searchQuery = query == null ? "" : query;
    }

    public void setTargetQuantity(BigRational quantity) {
        if (viewingSnapshot) {
            return;
        }
        settings.setTargetQuantity(quantity);
        recompute();
    }

    public void setCalculationMode(CalculationMode mode) {
        if (viewingSnapshot) {
            return;
        }
        settings.setCalculationMode(mode);
        recompute();
    }

    public void setDirection(ChartDirection direction) {
        if (viewingSnapshot) {
            return;
        }
        settings.setDirection(direction);
        recompute();
        requestMeStock();
    }

    public void setGraphMode(GraphMode mode) {
        if (viewingSnapshot) {
            return;
        }
        settings.setGraphMode(mode);
        recompute();
        requestMeStock();
    }

    public void setLayoutDirection(LayoutDirection direction) {
        settings.setLayoutDirection(direction);
        if (viewingSnapshot) {
            if (graph != null) {
                this.layout = new SugiyamaLayoutEngine().layout(graph, settings.layoutDirection());
                this.fitPending = true;
            }
            return;
        }
        recompute();
    }

    public void setMaxDepth(int maxDepth) {
        if (viewingSnapshot) {
            return;
        }
        settings.setMaxDepth(maxDepth);
        recompute();
        requestMeStock();
    }

    public void increaseMaxDepth(int amount) {
        if (viewingSnapshot) {
            return;
        }
        settings.increaseMaxDepth(amount);
        recompute();
        requestMeStock();
    }

    public void setStockDiffEnabled(boolean enabled) {
        if (viewingSnapshot) {
            return;
        }
        settings.setStockDiffEnabled(enabled);
        recompute();
        if (enabled) {
            requestMeStock();
        } else {
            stockSync.cancelPending();
        }
    }

    public void setIncludeInventory(boolean enabled) {
        if (viewingSnapshot) {
            return;
        }
        settings.setIncludeInventory(enabled);
        recompute();
    }

    public void setIncludeMe(boolean enabled) {
        if (viewingSnapshot) {
            return;
        }
        settings.setIncludeMe(enabled);
        recompute();
        if (enabled) {
            requestMeStock();
        } else {
            stockSync.cancelPending();
        }
    }

    public void setGlobalUpgradePreset(Map<String, Integer> upgrades) {
        if (viewingSnapshot) {
            return;
        }
        settings.setGlobalUpgradePreset(upgrades);
        recompute();
    }

    public void setGlobalTierPreset(String tierId) {
        if (viewingSnapshot) {
            return;
        }
        settings.setGlobalTierPreset(tierId);
        recompute();
    }

    /**
     * Switches how automatic recipe selection treats advanced-machine recipes, then re-solves the
     * same target. Pinned recipes are kept; the chart's resources may change, so ME stock is re-requested.
     */
    public void setRecipeTierPolicy(RecipeTierPolicy policy) {
        if (viewingSnapshot) {
            return;
        }
        settings.setRecipeTierPolicy(policy);
        recompute();
        requestMeStock();
    }

    public void setRecipeOverride(ResourceKey resource, String recipeId) {
        if (viewingSnapshot) {
            return;
        }
        settings.setRecipeOverride(resource, recipeId);
        recompute();
        requestMeStock();
    }

    public void setNodeOverride(String nodeId, NodeOverride override) {
        if (viewingSnapshot) {
            return;
        }
        settings.setNodeOverride(nodeId, override);
        recompute();
    }

    public void setNodeTier(String nodeId, String tierId) {
        if (viewingSnapshot) {
            return;
        }
        settings.setNodeTier(nodeId, tierId);
        recompute();
    }

    public void setUpgradeCount(String nodeId, String upgradeId, int count) {
        if (viewingSnapshot) {
            return;
        }
        settings.setUpgradeCount(nodeId, upgradeId, count);
        recompute();
    }

    public void setManualProcess(String nodeId, BigRational ticks, BigRational fePerTick) {
        if (viewingSnapshot) {
            return;
        }
        settings.setManualProcess(nodeId, ticks, fePerTick);
        recompute();
    }

    public void toggleCollapsed(String nodeId) {
        if (viewingSnapshot) {
            return;
        }
        settings.toggleCollapsed(nodeId);
        recompute();
        requestMeStock();
    }

    public void toggleStopResource(ResourceKey resource) {
        if (resource == null || viewingSnapshot) {
            return;
        }
        boolean nowStopped = settings.toggleStopResource(resource);
        DefaultStopListLoader.recordUserToggle(resource, nowStopped);
        recompute();
        requestMeStock();
    }

    /**
     * Toggles raw-material stop only when the clicked node is actually eligible to stop (non-root,
     * non-derivative, non-catalyst), avoiding silent side effects on other branches.
     */
    public boolean toggleStopNode(FlowNode node) {
        if (viewingSnapshot || node == null || !canToggleStop(node)) {
            return false;
        }
        toggleStopResource(node.primaryResource());
        return true;
    }

    public static boolean canToggleStop(FlowNode node) {
        return node != null
                && node.depth() > 0
                && node.kind() != NodeKind.DERIVATIVE
                && node.kind() != NodeKind.CATALYST;
    }

    /**
     * Rebuilds the graph from the current settings and the cached stock snapshot.
     */
    public void recompute() {
        if (rootResource == null) {
            return;
        }
        this.viewingSnapshot = false;
        try {
            ChartConfig nextConfig = settings.build(rootResource);
            RecipeGraphIndex index = MekaFlowNeoForge.liveIndex();
            Map<ResourceKey, BigRational> stock = settings.stockDiffEnabled()
                    ? ClientStockCache.buildEffectiveStock(
                            settings.includeInventory(), settings.includeMe())
                    : Map.of();
            FlowGraph nextGraph = new FlowGraphSolver(index).solve(nextConfig, stock);
            ChartLayout nextLayout = new SugiyamaLayoutEngine()
                    .layout(nextGraph, settings.layoutDirection());
            this.config = nextConfig;
            this.graph = nextGraph;
            this.layout = nextLayout;
            if (selectedNodeId == null || !nextGraph.nodes().containsKey(selectedNodeId)) {
                this.selectedNodeId = nextGraph.rootNodeId();
            }
        } catch (RuntimeException exception) {
            LOGGER.warn("Unable to recompute the MekaFlow chart for {}: {}",
                    rootResource, exception.getMessage());
        }
    }

    /**
     * Requests fresh ME amounts for every resource currently present in the chart.
     */
    public void requestMeStock() {
        stockSync.request(graph, settings.includeMe(), settings.stockDiffEnabled());
    }

    private record HistoryEntry(
            ResourceKey root,
            ChartDirection direction,
            ChartConfig savedConfig,
            LayoutDirection layoutDirection,
            String selectedNodeId
    ) {
    }
}
