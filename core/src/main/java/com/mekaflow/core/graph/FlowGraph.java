package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable result of solving a recipe flow chart.
 */
public record FlowGraph(
        ChartConfig config,
        String rootNodeId,
        Map<String, FlowNode> nodes,
        List<FlowEdge> edges,
        GraphSummary summary
) {
    public FlowGraph {
        nodes = Map.copyOf(nodes);
        edges = List.copyOf(edges);
    }

    public FlowNode rootNode() {
        return nodes.get(rootNodeId);
    }

    /**
     * Resources of every node that consumes {@code nodeId}'s output on the way to the root (following material
     * flow edges), excluding the node itself. Pass this as the ancestors when assessing alternative recipes.
     */
    public Set<ResourceKey> consumerChainResources(String nodeId) {
        Set<ResourceKey> resources = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(nodeId);
        visited.add(nodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            for (FlowEdge edge : edges) {
                if (edge.kind() == EdgeKind.MATERIAL_FLOW && edge.fromNodeId().equals(current)
                        && visited.add(edge.toNodeId())) {
                    FlowNode consumer = nodes.get(edge.toNodeId());
                    if (consumer != null) {
                        resources.add(consumer.primaryResource());
                    }
                    queue.add(edge.toNodeId());
                }
            }
        }
        return resources;
    }

    /**
     * Like {@link #consumerChainResources(String)}, but computes the demand ratio for each ancestor resource:
     * how many units of {@code nodeId}'s resource are consumed per unit of that ancestor along the material-flow
     * chain (null when unknown). Matches the {@code pathDemand} passed by {@link FlowGraphSolver} for X1.
     */
    public Map<ResourceKey, BigRational> consumerChainDemand(String nodeId) {
        Map<ResourceKey, BigRational> demands = new LinkedHashMap<>();
        FlowNode startNode = nodes.get(nodeId);
        if (startNode == null) {
            return demands;
        }
        Map<String, BigRational> ratioToNode = new HashMap<>();
        ratioToNode.put(nodeId, BigRational.ONE);
        Deque<String> queue = new ArrayDeque<>();
        queue.add(nodeId);
        while (!queue.isEmpty()) {
            String current = queue.poll();
            BigRational currentRatio = ratioToNode.get(current);
            for (FlowEdge edge : edges) {
                if (edge.kind() != EdgeKind.MATERIAL_FLOW || !edge.fromNodeId().equals(current)) {
                    continue;
                }
                String nextId = edge.toNodeId();
                FlowNode consumer = nodes.get(nextId);
                if (consumer == null) {
                    continue;
                }
                BigRational stepRatio = edgeDemandPerConsumerUnit(consumer, edge);
                BigRational combined = (currentRatio == null || stepRatio == null)
                        ? null
                        : currentRatio.multiply(stepRatio);
                if (!ratioToNode.containsKey(nextId)) {
                    ratioToNode.put(nextId, combined);
                    demands.put(consumer.primaryResource(), combined);
                    queue.add(nextId);
                } else if (combined != null) {
                    BigRational prev = demands.get(consumer.primaryResource());
                    if (prev == null || combined.compareTo(prev) > 0) {
                        demands.put(consumer.primaryResource(), combined);
                    }
                }
            }
        }
        return demands;
    }

    private static BigRational edgeDemandPerConsumerUnit(FlowNode consumer, FlowEdge edge) {
        if (consumer.recipe() != null) {
            BigRational out = consumer.recipe().expectedOutputOf(consumer.primaryResource());
            if (out.isPositive()) {
                BigRational inSum = BigRational.ZERO;
                for (var slot : consumer.recipe().inputs()) {
                    if (!slot.catalyst() && slot.candidates().contains(edge.resource())) {
                        BigRational mult = consumer.appliedMetrics() != null
                                ? consumer.appliedMetrics().secondaryInputMultiplier()
                                : null;
                        inSum = inSum.add(slot.effectiveAmountPerCraft(mult));
                    }
                }
                if (inSum.isPositive()) {
                    return inSum.divide(out);
                }
            }
        }
        if (edge.flowAmount().isPositive() && consumer.netRequired().isPositive()) {
            return edge.flowAmount().divide(consumer.netRequired());
        }
        return null;
    }
}
