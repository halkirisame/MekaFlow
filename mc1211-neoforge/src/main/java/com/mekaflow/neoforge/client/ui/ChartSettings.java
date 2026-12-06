package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.ChartDirection;
import com.mekaflow.core.graph.GraphMode;
import com.mekaflow.core.graph.NodeOverride;
import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeType;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Mutable chart settings and user overrides.
 *
 * <p>Kept separate from {@link ChartSessionState} so solving, rendering, and editing stay small
 * and independently testable. Every mutator is side-effect free; the session decides when to
 * rebuild the graph.</p>
 */
public final class ChartSettings {

    private BigRational targetQuantity = BigRational.ONE;
    private CalculationMode calculationMode = CalculationMode.BATCH;
    private ChartDirection direction = ChartDirection.UPSTREAM;
    private GraphMode graphMode = GraphMode.DAG_MERGED;
    private LayoutDirection layoutDirection = LayoutDirection.LEFT_TO_RIGHT;
    private int maxDepth = 8;
    private int maxDownstreamPerNode = 12;
    private boolean offsetByproducts = true;
    private boolean stockDiffEnabled;
    private boolean includeInventory = true;
    private boolean includeMe = true;
    private RecipeTierPolicy recipeTierPolicy = RecipeTierPolicy.STANDARD;

    private final Set<ResourceKey> stopResources = new LinkedHashSet<>();
    private final Map<ResourceKey, String> recipeOverrides = new LinkedHashMap<>();
    private final Map<String, NodeOverride> nodeOverrides = new LinkedHashMap<>();
    /**
     * Every upgrade at its maximum, assumed until the player picks a reduced preset. A machine takes only the
     * upgrades it supports, so listing them all is safe.
     */
    public static final Map<String, Integer> DEFAULT_UPGRADE_PRESET = Map.of(
            UpgradeType.MEKANISM_SPEED.id(), UpgradeType.MEKANISM_SPEED.maxCount(),
            UpgradeType.MEKANISM_ENERGY.id(), UpgradeType.MEKANISM_ENERGY.maxCount(),
            UpgradeType.MEKANISM_GAS.id(), UpgradeType.MEKANISM_GAS.maxCount(),
            UpgradeType.AME_STACK.id(), UpgradeType.AME_STACK.maxCount(),
            UpgradeType.AME_HYPER_SPEED.id(), UpgradeType.AME_HYPER_SPEED.maxCount(),
            UpgradeType.AME_STARDUST_SPEED.id(), UpgradeType.AME_STARDUST_SPEED.maxCount(),
            UpgradeType.EMPOWERED_SPEED.id(), UpgradeType.EMPOWERED_SPEED.maxCount(),
            UpgradeType.EMPOWERED_ENERGY.id(), UpgradeType.EMPOWERED_ENERGY.maxCount(),
            UpgradeType.AE2_ACCELERATION.id(), UpgradeType.AE2_ACCELERATION.maxCount(),
            UpgradeType.AE2_ACCELERATION_5.id(), UpgradeType.AE2_ACCELERATION_5.maxCount());

    private final Map<String, Integer> globalUpgradePreset = new LinkedHashMap<>(DEFAULT_UPGRADE_PRESET);
    private String globalTierPreset;

    public BigRational targetQuantity() {
        return targetQuantity;
    }

    public CalculationMode calculationMode() {
        return calculationMode;
    }

    public ChartDirection direction() {
        return direction;
    }

    public GraphMode graphMode() {
        return graphMode;
    }

    public LayoutDirection layoutDirection() {
        return layoutDirection;
    }

    public int maxDepth() {
        return maxDepth;
    }

    public void setMaxDepth(int maxDepth) {
        this.maxDepth = Math.max(0, maxDepth);
    }

    public void increaseMaxDepth(int amount) {
        setMaxDepth(maxDepth + Math.max(0, amount));
    }

    public boolean stockDiffEnabled() {
        return stockDiffEnabled;
    }

    public void setStockDiffEnabled(boolean enabled) {
        this.stockDiffEnabled = enabled;
    }

    public boolean includeInventory() {
        return includeInventory;
    }

    public void setIncludeInventory(boolean enabled) {
        this.includeInventory = enabled;
    }

    public boolean includeMe() {
        return includeMe;
    }

    public void setIncludeMe(boolean enabled) {
        this.includeMe = enabled;
    }

    public RecipeTierPolicy recipeTierPolicy() {
        return recipeTierPolicy;
    }

    public void setRecipeTierPolicy(RecipeTierPolicy policy) {
        this.recipeTierPolicy = Objects.requireNonNull(policy, "policy");
    }

    public void setTargetQuantity(BigRational quantity) {
        Objects.requireNonNull(quantity, "quantity");
        if (!quantity.isPositive()) {
            throw new IllegalArgumentException("targetQuantity must be positive");
        }
        this.targetQuantity = quantity;
    }

    public void setCalculationMode(CalculationMode mode) {
        this.calculationMode = Objects.requireNonNull(mode, "mode");
    }

    public void setDirection(ChartDirection direction) {
        this.direction = Objects.requireNonNull(direction, "direction");
    }

    public void setGraphMode(GraphMode mode) {
        this.graphMode = Objects.requireNonNull(mode, "mode");
    }

    public void setLayoutDirection(LayoutDirection direction) {
        this.layoutDirection = Objects.requireNonNull(direction, "direction");
    }

    public void setGlobalUpgradePreset(Map<String, Integer> upgrades) {
        this.globalUpgradePreset.clear();
        if (upgrades == null) {
            return;
        }
        for (Map.Entry<String, Integer> entry : upgrades.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                this.globalUpgradePreset.put(entry.getKey(), Math.max(0, entry.getValue()));
            }
        }
    }

    public void setGlobalTierPreset(String tierId) {
        this.globalTierPreset = tierId;
    }

    public void setRecipeOverride(ResourceKey resource, String recipeId) {
        if (resource == null) {
            return;
        }
        if (recipeId == null || recipeId.isBlank()) {
            recipeOverrides.remove(resource);
        } else {
            recipeOverrides.put(resource, recipeId);
        }
    }

    public void setNodeOverride(String nodeId, NodeOverride override) {
        if (nodeId == null) {
            return;
        }
        if (override == null || override.equals(NodeOverride.EMPTY)) {
            nodeOverrides.remove(nodeId);
        } else {
            nodeOverrides.put(nodeId, override);
        }
    }

    public void setNodeTier(String nodeId, String tierId) {
        NodeOverride old = nodeOverride(nodeId);
        setNodeOverride(nodeId, new NodeOverride(
                tierId,
                old.upgradeCounts(),
                old.collapsed(),
                old.manualBaseTicks(),
                old.manualBaseFePerTick()
        ));
    }

    public void setUpgradeCount(String nodeId, String upgradeId, int count) {
        if (upgradeId == null) {
            return;
        }
        int safeCount = Math.max(0, count);
        NodeOverride old = nodeOverride(nodeId);
        Map<String, Integer> upgrades = new LinkedHashMap<>(old.upgradeCounts());
        if (safeCount == 0 && globalUpgradePreset.getOrDefault(upgradeId, 0) <= 0) {
            upgrades.remove(upgradeId);
        } else {
            upgrades.put(upgradeId, safeCount);
        }
        setNodeOverride(nodeId, new NodeOverride(
                old.tierId(),
                upgrades,
                old.collapsed(),
                old.manualBaseTicks(),
                old.manualBaseFePerTick()
        ));
    }

    public void setManualProcess(String nodeId, BigRational ticks, BigRational fePerTick) {
        NodeOverride old = nodeOverride(nodeId);
        setNodeOverride(nodeId, new NodeOverride(
                old.tierId(),
                old.upgradeCounts(),
                old.collapsed(),
                ticks,
                fePerTick
        ));
    }

    public void toggleCollapsed(String nodeId) {
        NodeOverride old = nodeOverride(nodeId);
        setNodeOverride(nodeId, new NodeOverride(
                old.tierId(),
                old.upgradeCounts(),
                !old.collapsed(),
                old.manualBaseTicks(),
                old.manualBaseFePerTick()
        ));
    }

    public boolean toggleStopResource(ResourceKey resource) {
        if (resource == null) {
            return false;
        }
        if (!stopResources.remove(resource)) {
            stopResources.add(resource);
            return true;
        }
        return false;
    }

    public void resetOverrides(Set<ResourceKey> defaultStops) {
        stopResources.clear();
        if (defaultStops != null) {
            stopResources.addAll(defaultStops);
        }
        recipeOverrides.clear();
        nodeOverrides.clear();
    }

    public void copyFrom(ChartConfig config) {
        this.targetQuantity = config.targetQuantity();
        this.calculationMode = config.calculationMode();
        this.direction = config.direction();
        this.graphMode = config.graphMode();
        this.maxDepth = config.maxDepth();
        this.maxDownstreamPerNode = config.maxDownstreamPerNode();
        this.offsetByproducts = config.offsetByproducts();
        this.stockDiffEnabled = config.stockDiffEnabled();
        this.globalTierPreset = config.globalTierPreset();
        this.recipeTierPolicy = config.recipeTierPolicy();
        this.stopResources.clear();
        this.stopResources.addAll(config.stopResources());
        this.recipeOverrides.clear();
        this.recipeOverrides.putAll(config.recipeOverrides());
        this.nodeOverrides.clear();
        this.nodeOverrides.putAll(config.nodeOverrides());
        this.globalUpgradePreset.clear();
        this.globalUpgradePreset.putAll(config.globalUpgradePreset());
    }

    public ChartConfig build(ResourceKey rootResource) {
        return ChartConfig.builder(rootResource)
                .targetQuantity(targetQuantity)
                .calculationMode(calculationMode)
                .direction(direction)
                .graphMode(graphMode)
                .maxDepth(maxDepth)
                .maxDownstreamPerNode(maxDownstreamPerNode)
                .stockDiffEnabled(stockDiffEnabled)
                .offsetByproducts(offsetByproducts)
                .globalTierPreset(globalTierPreset)
                .stopResources(stopResources)
                .recipeOverrides(recipeOverrides)
                .nodeOverrides(nodeOverrides)
                .globalUpgrades(globalUpgradePreset)
                .recipeTierPolicy(recipeTierPolicy)
                .build();
    }

    public NodeOverride nodeOverride(String nodeId) {
        return nodeOverrides.getOrDefault(nodeId, NodeOverride.EMPTY);
    }
}
