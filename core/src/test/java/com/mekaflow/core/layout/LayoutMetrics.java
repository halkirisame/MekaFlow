package com.mekaflow.core.layout;

import com.mekaflow.core.graph.EdgeKind;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Readability measures of a laid-out chart, taken on the edges as they are drawn: a point list of 3k+1 points is a
 * chain of cubic Bezier pieces, anything else a polyline (the same reading as the renderers and the SVG exporter).
 * Crossings are counted as distinct points (rounded to 1px), so edges that share a trunk count once where they
 * cross another edge; crossings at a shared endpoint node are not counted.
 */
record LayoutMetrics(
        int nodes,
        int edges,
        int layers,
        int maxNodesPerLayer,
        double width,
        double height,
        int crossings,
        int feedbackCrossings,
        double totalEdgeLength,
        double feedbackEdgeLength,
        double maxFeedbackDetour,
        int edgeNodeOverlaps,
        int nodeOverlaps
) {

    private static final int SAMPLES_PER_PIECE = 16;

    static LayoutMetrics measure(ChartLayout layout) {
        Map<Integer, Integer> perLayer = new HashMap<>();
        for (NodeLayout node : layout.nodes().values()) {
            perLayer.merge(node.layer(), 1, Integer::sum);
        }
        int maxPerLayer = perLayer.values().stream().mapToInt(Integer::intValue).max().orElse(0);

        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (NodeLayout node : layout.nodes().values()) {
            minX = Math.min(minX, node.x());
            minY = Math.min(minY, node.y());
            maxX = Math.max(maxX, node.right());
            maxY = Math.max(maxY, node.bottom());
        }

        List<double[]> polys = new ArrayList<>();
        List<double[]> boxes = new ArrayList<>();
        double total = 0.0d;
        double feedback = 0.0d;
        double maxDetour = 0.0d;
        for (EdgeLayout el : layout.edges()) {
            double[] poly = sample(el.points());
            polys.add(poly);
            double[] box = bbox(poly);
            boxes.add(box);
            minX = Math.min(minX, box[0]);
            minY = Math.min(minY, box[1]);
            maxX = Math.max(maxX, box[2]);
            maxY = Math.max(maxY, box[3]);
            double len = length(poly);
            total += len;
            if (isFeedback(el)) {
                feedback += len;
                NodeLayout a = layout.nodes().get(el.edge().fromNodeId());
                NodeLayout b = layout.nodes().get(el.edge().toNodeId());
                double straight = Math.hypot(a.centerX() - b.centerX(), a.centerY() - b.centerY());
                maxDetour = Math.max(maxDetour, len - straight);
            }
        }

        // Crossing points, deduplicated: edges sharing a trunk cross another edge at one visible point
        Set<Long> points = new HashSet<>();
        Set<Long> feedbackPoints = new HashSet<>();
        List<EdgeLayout> edges = layout.edges();
        for (int i = 0; i < edges.size(); i++) {
            for (int j = i + 1; j < edges.size(); j++) {
                if (sharesEndpoint(edges.get(i), edges.get(j)) || !overlap(boxes.get(i), boxes.get(j))) {
                    continue;
                }
                boolean feedbackPair = isFeedback(edges.get(i)) || isFeedback(edges.get(j));
                collectIntersections(polys.get(i), polys.get(j), feedbackPair ? feedbackPoints : points);
            }
        }

        feedbackPoints.removeAll(points);
        int feedbackCrossings = feedbackPoints.size();
        int crossings = points.size() + feedbackCrossings;

        int edgeNodeOverlaps = 0;
        for (int i = 0; i < edges.size(); i++) {
            EdgeLayout el = edges.get(i);
            for (NodeLayout node : layout.nodes().values()) {
                if (node.nodeId().equals(el.edge().fromNodeId()) || node.nodeId().equals(el.edge().toNodeId())) {
                    continue;
                }
                double[] rect = {node.x() + 1.0d, node.y() + 1.0d, node.right() - 1.0d, node.bottom() - 1.0d};
                if (overlap(boxes.get(i), rect) && crossesRect(polys.get(i), rect)) {
                    edgeNodeOverlaps++;
                }
            }
        }

        int nodeOverlaps = 0;
        List<NodeLayout> nodeList = new ArrayList<>(layout.nodes().values());
        for (int i = 0; i < nodeList.size(); i++) {
            for (int j = i + 1; j < nodeList.size(); j++) {
                NodeLayout a = nodeList.get(i);
                NodeLayout b = nodeList.get(j);
                if (a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom()) {
                    nodeOverlaps++;
                }
            }
        }

        return new LayoutMetrics(layout.nodes().size(), edges.size(), perLayer.size(), maxPerLayer,
                maxX - minX, maxY - minY, crossings, feedbackCrossings, total, feedback, maxDetour,
                edgeNodeOverlaps, nodeOverlaps);
    }

    String row(String label) {
        return String.format(Locale.ROOT,
                "%-8s nodes=%4d edges=%4d layers=%3d maxPerLayer=%4d size=%6.0fx%6.0f crossings=%6d (feedback %5d) "
                        + "edgeLen=%8.0f feedbackLen=%6.0f maxFeedbackDetour=%5.0f edgeThroughNode=%5d nodeOverlap=%d",
                label, nodes, edges, layers, maxNodesPerLayer, width, height, crossings, feedbackCrossings,
                totalEdgeLength, feedbackEdgeLength, maxFeedbackDetour, edgeNodeOverlaps, nodeOverlaps);
    }

    static double[] sample(List<Point2D> pts) {
        int n = pts.size();
        if (n >= 4 && (n - 1) % 3 == 0) {
            int pieces = (n - 1) / 3;
            double[] out = new double[(pieces * SAMPLES_PER_PIECE + 1) * 2];
            out[0] = pts.get(0).x();
            out[1] = pts.get(0).y();
            int w = 2;
            for (int p = 0; p < pieces; p++) {
                Point2D p0 = pts.get(3 * p);
                Point2D p1 = pts.get(3 * p + 1);
                Point2D p2 = pts.get(3 * p + 2);
                Point2D p3 = pts.get(3 * p + 3);
                for (int s = 1; s <= SAMPLES_PER_PIECE; s++) {
                    double t = s / (double) SAMPLES_PER_PIECE;
                    double u = 1.0d - t;
                    out[w++] = u * u * u * p0.x() + 3 * u * u * t * p1.x() + 3 * u * t * t * p2.x() + t * t * t * p3.x();
                    out[w++] = u * u * u * p0.y() + 3 * u * u * t * p1.y() + 3 * u * t * t * p2.y() + t * t * t * p3.y();
                }
            }
            return out;
        }
        double[] out = new double[n * 2];
        for (int i = 0; i < n; i++) {
            out[2 * i] = pts.get(i).x();
            out[2 * i + 1] = pts.get(i).y();
        }
        return out;
    }

    private static boolean isFeedback(EdgeLayout el) {
        EdgeKind kind = el.edge().kind();
        return kind == EdgeKind.FEEDBACK_CYCLE || kind == EdgeKind.BYPRODUCT_REUSE;
    }

    private static boolean sharesEndpoint(EdgeLayout a, EdgeLayout b) {
        String af = a.edge().fromNodeId();
        String at = a.edge().toNodeId();
        String bf = b.edge().fromNodeId();
        String bt = b.edge().toNodeId();
        return af.equals(bf) || af.equals(bt) || at.equals(bf) || at.equals(bt);
    }

    private static double[] bbox(double[] poly) {
        double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        for (int i = 0; i < poly.length; i += 2) {
            box[0] = Math.min(box[0], poly[i]);
            box[1] = Math.min(box[1], poly[i + 1]);
            box[2] = Math.max(box[2], poly[i]);
            box[3] = Math.max(box[3], poly[i + 1]);
        }
        return box;
    }

    private static boolean overlap(double[] a, double[] b) {
        return a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3];
    }

    private static double length(double[] poly) {
        double len = 0.0d;
        for (int i = 2; i < poly.length; i += 2) {
            len += Math.hypot(poly[i] - poly[i - 2], poly[i + 1] - poly[i - 1]);
        }
        return len;
    }

    private static void collectIntersections(double[] a, double[] b, Set<Long> out) {
        for (int i = 2; i < a.length; i += 2) {
            double ax1 = a[i - 2];
            double ay1 = a[i - 1];
            double ax2 = a[i];
            double ay2 = a[i + 1];
            for (int j = 2; j < b.length; j += 2) {
                double bx1 = b[j - 2];
                double by1 = b[j - 1];
                double bx2 = b[j];
                double by2 = b[j + 1];
                if (properIntersect(ax1, ay1, ax2, ay2, bx1, by1, bx2, by2)) {
                    double den = (ax2 - ax1) * (by2 - by1) - (ay2 - ay1) * (bx2 - bx1);
                    double t = ((bx1 - ax1) * (by2 - by1) - (by1 - ay1) * (bx2 - bx1)) / den;
                    long x = Math.round(ax1 + t * (ax2 - ax1));
                    long y = Math.round(ay1 + t * (ay2 - ay1));
                    out.add(x * 1_000_003L + y);
                }
            }
        }
    }

    private static boolean properIntersect(double x1, double y1, double x2, double y2,
                                           double x3, double y3, double x4, double y4) {
        if (Math.max(x1, x2) < Math.min(x3, x4) || Math.max(x3, x4) < Math.min(x1, x2)
                || Math.max(y1, y2) < Math.min(y3, y4) || Math.max(y3, y4) < Math.min(y1, y2)) {
            return false;
        }
        double d1 = cross(x3, y3, x4, y4, x1, y1);
        double d2 = cross(x3, y3, x4, y4, x2, y2);
        double d3 = cross(x1, y1, x2, y2, x3, y3);
        double d4 = cross(x1, y1, x2, y2, x4, y4);
        // Half-open on the first endpoint so a crossing exactly at a sample joint counts once.
        return ((d1 > 0 && d2 <= 0) || (d1 < 0 && d2 >= 0)) && ((d3 > 0 && d4 <= 0) || (d3 < 0 && d4 >= 0))
                && !(d2 == 0 && d4 == 0);
    }

    private static double cross(double ax, double ay, double bx, double by, double px, double py) {
        double v = (bx - ax) * (py - ay) - (by - ay) * (px - ax);
        return Math.abs(v) < 1.0e-9d ? 0.0d : v;
    }

    private static boolean crossesRect(double[] poly, double[] r) {
        for (int i = 2; i < poly.length; i += 2) {
            if (segmentHitsRect(poly[i - 2], poly[i - 1], poly[i], poly[i + 1], r)) {
                return true;
            }
        }
        return false;
    }

    /** Liang-Barsky clip: true when any part of the segment lies inside the rectangle. */
    private static boolean segmentHitsRect(double x1, double y1, double x2, double y2, double[] r) {
        double dx = x2 - x1;
        double dy = y2 - y1;
        double t0 = 0.0d;
        double t1 = 1.0d;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {x1 - r[0], r[2] - x1, y1 - r[1], r[3] - y1};
        for (int k = 0; k < 4; k++) {
            if (p[k] == 0.0d) {
                if (q[k] < 0.0d) {
                    return false;
                }
            } else {
                double t = q[k] / p[k];
                if (p[k] < 0.0d) {
                    t0 = Math.max(t0, t);
                } else {
                    t1 = Math.min(t1, t);
                }
                if (t0 > t1) {
                    return false;
                }
            }
        }
        return true;
    }
}
