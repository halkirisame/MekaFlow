package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.ProcessMetrics;
import com.mekaflow.core.model.ResourceKey;

import java.math.BigInteger;
import java.util.Map;

/**
 * Immutable solved node in a MekaFlow processing chart.
 */
public record FlowNode(
        String nodeId,
        ResourceKey primaryResource,
        NodeKind kind,
        NormalizedRecipe recipe,
        int depth,
        boolean truncatedByDepth,
        boolean stoppedByUser,
        BigRational grossRequired,
        BigRational stockAllocated,
        BigRational byproductOffset,
        BigRational netRequired,
        BigRational craftCount,
        BigRational machinesExact,
        BigInteger machinesCeiling,
        BigRational totalFe,
        BigRational activeFePerTick,
        BigRational nodeDurationTicks,
        BigRational criticalPathTicks,
        ProcessMetrics appliedMetrics,
        MachineTier appliedTier,
        Map<String, Integer> appliedUpgrades
) {
    public FlowNode {
        appliedUpgrades = appliedUpgrades == null ? Map.of() : Map.copyOf(appliedUpgrades);
    }

    public boolean isRoot(String rootNodeId) {
        return nodeId.equals(rootNodeId);
    }
}
