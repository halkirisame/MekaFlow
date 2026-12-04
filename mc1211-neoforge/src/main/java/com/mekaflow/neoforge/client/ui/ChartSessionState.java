package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowGraphSolver;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphMode;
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

    public void toggleSummaryOpen() {
        this.summaryOpen = !this.summaryOpen;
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

    /**
     * Navigates to another resource chart (e.g. a machine's crafting flowchart) while remembering
     * the previous chart on the back stack.
     */
    public void navigateTo(ResourceKey target, ChartDirection chartDirection) {
        Objects.requireNonNull(target, "target");
        if (rootResource != null) {
            history.push(new HistoryEntry(rootResource, settings.direction()));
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
        openInternal(previous.root(), previous.direction());
        return true;
    }

    private void openInternal(ResourceKey root, ChartDirection chartDirection) {
        this.rootResource = Objects.requireNonNull(root, "root");
        settings.setDirection(chartDirection == null ? ChartDirection.UPSTREAM : chartDirection);
        settings.resetOverrides(DefaultStopListLoader.load());
        this.selectedNodeId = null;
        this.fitPending = true;
        if (MekaFlowNeoForge.liveIndex().recipeCount() == 0
                && UnifiedRecipeCollector.state() == UnifiedRecipeCollector.BuildState.IDLE) {
            UnifiedRecipeCollector.triggerRebuildAsync();
        }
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
        if (rootResource == null) {
            return;
        }
        recompute();
        fitPending = true;
    }

    public void setSelectedNodeId(String nodeId) {
        this.selectedNodeId = nodeId;
    }

    public void setSearchQuery(String query) {
        this.searchQuery = query == null ? "" : query;
    }

    public void setTargetQuantity(BigRational quantity) {
        settings.setTargetQuantity(quantity);
        recompute();
    }

    public void setCalculationMode(CalculationMode mode) {
        settings.setCalculationMode(mode);
        recompute();
    }

    public void setDirection(ChartDirection direction) {
        settings.setDirection(direction);
        recompute();
        requestMeStock();
    }

    public void setGraphMode(GraphMode mode) {
        settings.setGraphMode(mode);
        recompute();
    }

    public void setLayoutDirection(LayoutDirection direction) {
        settings.setLayoutDirection(direction);
        recompute();
    }

    public void setMaxDepth(int maxDepth) {
        settings.setMaxDepth(maxDepth);
        recompute();
        requestMeStock();
    }

    public void increaseMaxDepth(int amount) {
        settings.increaseMaxDepth(amount);
        recompute();
        requestMeStock();
    }

    public void setStockDiffEnabled(boolean enabled) {
        settings.setStockDiffEnabled(enabled);
        recompute();
        if (enabled) {
            requestMeStock();
        }
    }

    public void setIncludeInventory(boolean enabled) {
        settings.setIncludeInventory(enabled);
        recompute();
    }

    public void setIncludeMe(boolean enabled) {
        settings.setIncludeMe(enabled);
        recompute();
        if (enabled) {
            requestMeStock();
        }
    }

    public void setGlobalUpgradePreset(Map<String, Integer> upgrades) {
        settings.setGlobalUpgradePreset(upgrades);
        recompute();
    }

    public void setGlobalTierPreset(String tierId) {
        settings.setGlobalTierPreset(tierId);
        recompute();
    }

    /**
     * Switches how automatic recipe selection treats advanced-machine recipes, then re-solves the
     * same target. Pinned recipes are kept; the chart's resources may change, so ME stock is re-requested.
     */
    public void setRecipeTierPolicy(RecipeTierPolicy policy) {
        settings.setRecipeTierPolicy(policy);
        recompute();
        requestMeStock();
    }

    public void setRecipeOverride(ResourceKey resource, String recipeId) {
        settings.setRecipeOverride(resource, recipeId);
        recompute();
        requestMeStock();
    }

    public void setNodeOverride(String nodeId, NodeOverride override) {
        settings.setNodeOverride(nodeId, override);
        recompute();
    }

    public void setNodeTier(String nodeId, String tierId) {
        settings.setNodeTier(nodeId, tierId);
        recompute();
    }

    public void setUpgradeCount(String nodeId, String upgradeId, int count) {
        settings.setUpgradeCount(nodeId, upgradeId, count);
        recompute();
    }

    public void setManualProcess(String nodeId, BigRational ticks, BigRational fePerTick) {
        settings.setManualProcess(nodeId, ticks, fePerTick);
        recompute();
    }

    public void toggleCollapsed(String nodeId) {
        settings.toggleCollapsed(nodeId);
        recompute();
        requestMeStock();
    }

    public void toggleStopResource(ResourceKey resource) {
        settings.toggleStopResource(resource);
        recompute();
        requestMeStock();
    }

    /**
     * Rebuilds the graph from the current settings and the cached stock snapshot.
     */
    public void recompute() {
        if (rootResource == null) {
            return;
        }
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

    private record HistoryEntry(ResourceKey root, ChartDirection direction) {
    }
}
