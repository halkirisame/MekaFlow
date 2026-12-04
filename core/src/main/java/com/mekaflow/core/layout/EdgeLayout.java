package com.mekaflow.core.layout;

import com.mekaflow.core.graph.FlowEdge;

import java.util.List;

public record EdgeLayout(
        FlowEdge edge,
        List<Point2D> points
) {
    public EdgeLayout {
        points = List.copyOf(points);
    }
}
