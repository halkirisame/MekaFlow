package com.mekaflow.core.graph;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;

/**
 * Directed flow edge (material/catalyst/feedback always oriented from producer/source -> consumer/destination).
 */
public record FlowEdge(
        String fromNodeId,
        String toNodeId,
        ResourceKey resource,
        BigRational flowAmount,
        EdgeKind kind
) {
}
