package com.mekaflow.core.graph;

import com.mekaflow.core.model.ResourceKey;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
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
}
