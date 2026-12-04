package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;

import java.util.List;
import java.util.Map;

/**
 * Aggregated totals across an entire solved FlowGraph.
 */
public record GraphSummary(
        Map<ResourceKey, BigRational> netRawMaterials,
        Map<ResourceKey, BigRational> consumedStock,
        Map<ResourceKey, BigRational> catalystsRequired,
        Map<ResourceKey, BigRational> surplusByproducts,
        Map<ResourceKey, BigRational> recycledLoopFlows,
        List<MachineRequirement> requiredMachines,
        BigRational totalFe,
        BigRational peakFePerTick,
        BigRational criticalPathTicks,
        BigRational totalWorkTicks,
        int unknownProcessNodeCount,
        List<String> warnings
) {
    public GraphSummary {
        netRawMaterials = Map.copyOf(netRawMaterials);
        consumedStock = Map.copyOf(consumedStock);
        catalystsRequired = Map.copyOf(catalystsRequired);
        surplusByproducts = Map.copyOf(surplusByproducts);
        recycledLoopFlows = Map.copyOf(recycledLoopFlows);
        requiredMachines = List.copyOf(requiredMachines);
        warnings = List.copyOf(warnings);
    }
}
