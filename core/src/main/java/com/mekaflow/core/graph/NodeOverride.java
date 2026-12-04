package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;

import java.util.Map;

/**
 * Per-node user overrides (selected tier, upgrade counts, collapsed state, manual FE/ticks).
 */
public record NodeOverride(
        String tierId,
        Map<String, Integer> upgradeCounts,
        boolean collapsed,
        BigRational manualBaseTicks,
        BigRational manualBaseFePerTick
) {
    public static final NodeOverride EMPTY = new NodeOverride(null, Map.of(), false, null, null);

    public NodeOverride {
        upgradeCounts = upgradeCounts == null ? Map.of() : Map.copyOf(upgradeCounts);
    }

    public static NodeOverride ofTierAndUpgrades(String tierId, Map<String, Integer> upgradeCounts) {
        return new NodeOverride(tierId, upgradeCounts, false, null, null);
    }

    public static NodeOverride collapsed(boolean collapsed) {
        return new NodeOverride(null, Map.of(), collapsed, null, null);
    }
}
