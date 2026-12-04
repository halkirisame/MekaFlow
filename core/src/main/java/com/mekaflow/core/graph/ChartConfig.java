package com.mekaflow.core.graph;

import com.mekaflow.core.index.RecipeTierPolicy;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable configuration describing what flowchart to build and how to calculate it.
 */
public final class ChartConfig {

    private final ResourceKey rootResource;
    private final BigRational targetQuantity;
    private final CalculationMode calculationMode;
    private final ChartDirection direction;
    private final GraphMode graphMode;
    private final int maxDepth;
    private final int maxDownstreamPerNode;
    private final Set<ResourceKey> stopResources;
    private final Map<ResourceKey, String> recipeOverrides;
    private final Map<String, NodeOverride> nodeOverrides;
    private final Map<String, Integer> globalUpgradePreset;
    private final String globalTierPreset;
    private final boolean stockDiffEnabled;
    private final boolean offsetByproducts;
    private final RecipeTierPolicy recipeTierPolicy;

    private ChartConfig(Builder builder) {
        this.rootResource = Objects.requireNonNull(builder.rootResource, "rootResource");
        this.targetQuantity = Objects.requireNonNull(builder.targetQuantity, "targetQuantity");
        if (!this.targetQuantity.isPositive()) {
            throw new IllegalArgumentException("targetQuantity must be positive");
        }
        this.calculationMode = builder.calculationMode;
        this.direction = builder.direction;
        this.graphMode = builder.graphMode;
        this.maxDepth = Math.max(0, builder.maxDepth);
        this.maxDownstreamPerNode = Math.max(1, builder.maxDownstreamPerNode);
        this.stopResources = Collections.unmodifiableSet(new LinkedHashSet<>(builder.stopResources));
        this.recipeOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(builder.recipeOverrides));
        this.nodeOverrides = Collections.unmodifiableMap(new LinkedHashMap<>(builder.nodeOverrides));
        this.globalUpgradePreset = Collections.unmodifiableMap(new LinkedHashMap<>(builder.globalUpgradePreset));
        this.globalTierPreset = builder.globalTierPreset;
        this.stockDiffEnabled = builder.stockDiffEnabled;
        this.offsetByproducts = builder.offsetByproducts;
        this.recipeTierPolicy = builder.recipeTierPolicy;
    }

    public static Builder builder(ResourceKey rootResource) {
        return new Builder(rootResource);
    }

    public ResourceKey rootResource() {
        return rootResource;
    }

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

    public int maxDepth() {
        return maxDepth;
    }

    public int maxDownstreamPerNode() {
        return maxDownstreamPerNode;
    }

    public Set<ResourceKey> stopResources() {
        return stopResources;
    }

    public Map<ResourceKey, String> recipeOverrides() {
        return recipeOverrides;
    }

    public Map<String, NodeOverride> nodeOverrides() {
        return nodeOverrides;
    }

    public Map<String, Integer> globalUpgradePreset() {
        return globalUpgradePreset;
    }

    public String globalTierPreset() {
        return globalTierPreset;
    }

    public boolean stockDiffEnabled() {
        return stockDiffEnabled;
    }

    public boolean offsetByproducts() {
        return offsetByproducts;
    }

    /** How automatic recipe selection treats advanced-machine recipes. */
    public RecipeTierPolicy recipeTierPolicy() {
        return recipeTierPolicy;
    }

    public static final class Builder {
        private final ResourceKey rootResource;
        private BigRational targetQuantity = BigRational.ONE;
        private CalculationMode calculationMode = CalculationMode.BATCH;
        private ChartDirection direction = ChartDirection.UPSTREAM;
        private GraphMode graphMode = GraphMode.DAG_MERGED;
        private int maxDepth = 5;
        private int maxDownstreamPerNode = 12;
        private final Set<ResourceKey> stopResources = new LinkedHashSet<>();
        private final Map<ResourceKey, String> recipeOverrides = new LinkedHashMap<>();
        private final Map<String, NodeOverride> nodeOverrides = new LinkedHashMap<>();
        private final Map<String, Integer> globalUpgradePreset = new LinkedHashMap<>();
        private String globalTierPreset;
        private boolean stockDiffEnabled = false;
        private boolean offsetByproducts = true;
        private RecipeTierPolicy recipeTierPolicy = RecipeTierPolicy.STANDARD;

        private Builder(ResourceKey rootResource) {
            this.rootResource = Objects.requireNonNull(rootResource, "rootResource");
        }

        public Builder targetQuantity(BigRational quantity) {
            this.targetQuantity = quantity;
            return this;
        }

        public Builder targetQuantity(long quantity) {
            this.targetQuantity = BigRational.of(quantity);
            return this;
        }

        public Builder calculationMode(CalculationMode mode) {
            this.calculationMode = Objects.requireNonNull(mode);
            return this;
        }

        public Builder direction(ChartDirection direction) {
            this.direction = Objects.requireNonNull(direction);
            return this;
        }

        public Builder graphMode(GraphMode mode) {
            this.graphMode = Objects.requireNonNull(mode);
            return this;
        }

        public Builder maxDepth(int maxDepth) {
            this.maxDepth = maxDepth;
            return this;
        }

        public Builder maxDownstreamPerNode(int max) {
            this.maxDownstreamPerNode = max;
            return this;
        }

        public Builder stopResource(ResourceKey key) {
            this.stopResources.add(key);
            return this;
        }

        public Builder stopResources(Set<ResourceKey> keys) {
            this.stopResources.addAll(keys);
            return this;
        }

        public Builder recipeOverride(ResourceKey resource, String recipeId) {
            this.recipeOverrides.put(resource, recipeId);
            return this;
        }

        public Builder recipeOverrides(Map<ResourceKey, String> overrides) {
            this.recipeOverrides.putAll(overrides);
            return this;
        }

        public Builder nodeOverride(String nodeId, NodeOverride override) {
            this.nodeOverrides.put(nodeId, override);
            return this;
        }

        public Builder nodeOverrides(Map<String, NodeOverride> overrides) {
            this.nodeOverrides.putAll(overrides);
            return this;
        }

        public Builder globalUpgrade(String upgradeId, int count) {
            this.globalUpgradePreset.put(upgradeId, count);
            return this;
        }

        public Builder globalUpgrades(Map<String, Integer> upgrades) {
            this.globalUpgradePreset.putAll(upgrades);
            return this;
        }

        public Builder globalTierPreset(String tierId) {
            this.globalTierPreset = tierId;
            return this;
        }

        public Builder stockDiffEnabled(boolean enabled) {
            this.stockDiffEnabled = enabled;
            return this;
        }

        public Builder offsetByproducts(boolean enabled) {
            this.offsetByproducts = enabled;
            return this;
        }

        public Builder recipeTierPolicy(RecipeTierPolicy policy) {
            this.recipeTierPolicy = Objects.requireNonNull(policy);
            return this;
        }

        public ChartConfig build() {
            return new ChartConfig(this);
        }
    }
}
