package com.mekaflow.core.layout;

import java.util.List;
import java.util.Map;

public record ChartLayout(
        LayoutDirection direction,
        double totalWidth,
        double totalHeight,
        Map<String, NodeLayout> nodes,
        List<EdgeLayout> edges
) {
    public ChartLayout {
        nodes = Map.copyOf(nodes);
        edges = List.copyOf(edges);
    }
}
