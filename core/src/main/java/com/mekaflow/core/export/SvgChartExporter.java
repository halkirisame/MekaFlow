package com.mekaflow.core.export;

import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.GraphSummary;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.EdgeLayout;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.layout.Point2D;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.ResourceKey;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure-Java standalone SVG vector exporter for MekaFlow charts.
 * Produces crisp, infinitely zoomable flowcharts without OpenGL or Minecraft dependencies.
 */
public final class SvgChartExporter {

    private static final double HEADER_HEIGHT = 48.0d;
    private static final double FOOTER_HEIGHT = 56.0d;

    private SvgChartExporter() {
    }

    public static String exportToSvg(FlowGraph graph, ChartLayout layout) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(layout, "layout");

        double width = Math.max(640.0d, layout.totalWidth());
        double height = HEADER_HEIGHT + layout.totalHeight() + FOOTER_HEIGHT;

        StringBuilder svg = new StringBuilder(4096);
        svg.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        svg.append(String.format(Locale.ROOT,
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"%.0f\" height=\"%.0f\" viewBox=\"0 0 %.1f %.1f\">\n",
                width, height, width, height));

        // Styles and arrow markers
        svg.append("  <defs>\n");
        svg.append("    <marker id=\"arrow\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\">\n");
        svg.append("      <path d=\"M 0 1 L 10 5 L 0 9 z\" fill=\"#7aa2f7\"/>\n");
        svg.append("    </marker>\n");
        svg.append("    <marker id=\"arrow-loop\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\">\n");
        svg.append("      <path d=\"M 0 1 L 10 5 L 0 9 z\" fill=\"#e0af68\"/>\n");
        svg.append("    </marker>\n");
        svg.append("    <marker id=\"arrow-catalyst\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\">\n");
        svg.append("      <path d=\"M 0 1 L 10 5 L 0 9 z\" fill=\"#bb9af7\"/>\n");
        svg.append("    </marker>\n");
        svg.append("    <marker id=\"arrow-deriv\" viewBox=\"0 0 10 10\" refX=\"9\" refY=\"5\" markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\">\n");
        svg.append("      <path d=\"M 0 1 L 10 5 L 0 9 z\" fill=\"#9ece6a\"/>\n");
        svg.append("    </marker>\n");
        svg.append("  </defs>\n");

        // Dark background
        svg.append(String.format(Locale.ROOT,
                "  <rect x=\"0\" y=\"0\" width=\"%.1f\" height=\"%.1f\" fill=\"#1a1b26\"/>\n",
                width, height));

        // Header bar
        svg.append(String.format(Locale.ROOT,
                "  <rect x=\"0\" y=\"0\" width=\"%.1f\" height=\"%.1f\" fill=\"#24283b\"/>\n",
                width, HEADER_HEIGHT));
        String title = "MekaFlow: " + graph.config().rootResource().displayName()
                + " (" + formatAmount(graph.config().rootResource(), graph.config().targetQuantity())
                + " | " + graph.config().calculationMode().name()
                + (graph.config().stockDiffEnabled() ? " | ME Stock ON" : "") + ")";
        svg.append("  <text x=\"20\" y=\"30\" fill=\"#c0caf5\" font-family=\"Segoe UI, sans-serif\" font-size=\"16\" font-weight=\"bold\">")
                .append(escapeXml(title)).append("</text>\n");

        // Graph body translated below header
        svg.append(String.format(Locale.ROOT, "  <g transform=\"translate(0, %.1f)\">\n", HEADER_HEIGHT));

        // 1. Edges
        for (EdgeLayout el : layout.edges()) {
            renderEdge(svg, el);
        }

        // 2. Nodes
        for (NodeLayout nl : layout.nodes().values()) {
            FlowNode node = graph.nodes().get(nl.nodeId());
            if (node != null) {
                renderNode(svg, node, nl, node.isRoot(graph.rootNodeId()));
            }
        }
        svg.append("  </g>\n");

        // Footer summary bar
        double footerY = HEADER_HEIGHT + layout.totalHeight();
        GraphSummary sum = graph.summary();
        svg.append(String.format(Locale.ROOT,
                "  <rect x=\"0\" y=\"%.1f\" width=\"%.1f\" height=\"%.1f\" fill=\"#24283b\"/>\n",
                footerY, width, FOOTER_HEIGHT));
        String summaryLine1 = String.format(Locale.ROOT,
                "Total FE: %s | Peak: %s | Critical Path: %s | Raw Types: %d | Machines Groups: %d",
                QuantityFormatter.formatEnergy(sum.totalFe()),
                QuantityFormatter.formatEnergyPerTick(sum.peakFePerTick()),
                QuantityFormatter.formatDurationTicks(sum.criticalPathTicks()),
                sum.netRawMaterials().size(),
                sum.requiredMachines().size());
        svg.append(String.format(Locale.ROOT,
                "  <text x=\"20\" y=\"%.1f\" fill=\"#a9b1d6\" font-family=\"Segoe UI, sans-serif\" font-size=\"13\">%s</text>\n",
                footerY + 23.0d, escapeXml(summaryLine1)));

        StringBuilder rawPreview = new StringBuilder("Raw: ");
        int count = 0;
        for (Map.Entry<ResourceKey, BigRational> e : sum.netRawMaterials().entrySet()) {
            if (count > 0) {
                rawPreview.append(", ");
            }
            if (count >= 6) {
                rawPreview.append("...(+").append(sum.netRawMaterials().size() - count).append(")");
                break;
            }
            rawPreview.append(e.getKey().displayName()).append("=")
                    .append(formatAmount(e.getKey(), e.getValue()));
            count++;
        }
        if (count == 0) {
            rawPreview.append("None (fully satisfied)");
        }
        svg.append(String.format(Locale.ROOT,
                "  <text x=\"20\" y=\"%.1f\" fill=\"#7dcfff\" font-family=\"Segoe UI, sans-serif\" font-size=\"12\">%s</text>\n",
                footerY + 42.0d, escapeXml(rawPreview.toString())));

        svg.append("</svg>\n");
        return svg.toString();
    }

    private static void renderEdge(StringBuilder svg, EdgeLayout el) {
        List<Point2D> pts = el.points();
        if (pts.size() < 2) {
            return;
        }
        FlowEdge edge = el.edge();
        String stroke;
        String dash = "";
        String marker = "url(#arrow)";
        if (edge.kind() == EdgeKind.FEEDBACK_CYCLE || edge.kind() == EdgeKind.BYPRODUCT_REUSE) {
            stroke = "#e0af68";
            dash = " stroke-dasharray=\"6,4\"";
            marker = "url(#arrow-loop)";
        } else if (edge.kind() == EdgeKind.CATALYST_LINK) {
            stroke = "#bb9af7";
            dash = " stroke-dasharray=\"3,3\"";
            marker = "url(#arrow-catalyst)";
        } else if (edge.kind() == EdgeKind.DERIVATIVE_FLOW) {
            stroke = "#9ece6a";
            marker = "url(#arrow-deriv)";
        } else {
            stroke = "#7aa2f7";
        }

        String d;
        if (pts.size() >= 4 && (pts.size() - 1) % 3 == 0) {
            // Chain of cubic Bezier pieces (SugiyamaLayoutEngine emits 3k+1 points)
            StringBuilder pb = new StringBuilder();
            pb.append(String.format(Locale.ROOT, "M %.1f %.1f", pts.get(0).x(), pts.get(0).y()));
            for (int i = 1; i + 2 < pts.size(); i += 3) {
                pb.append(String.format(Locale.ROOT, " C %.1f %.1f, %.1f %.1f, %.1f %.1f",
                        pts.get(i).x(), pts.get(i).y(),
                        pts.get(i + 1).x(), pts.get(i + 1).y(),
                        pts.get(i + 2).x(), pts.get(i + 2).y()));
            }
            d = pb.toString();
        } else {
            StringBuilder pb = new StringBuilder();
            pb.append(String.format(Locale.ROOT, "M %.1f %.1f", pts.get(0).x(), pts.get(0).y()));
            for (int i = 1; i < pts.size(); i++) {
                pb.append(String.format(Locale.ROOT, " L %.1f %.1f", pts.get(i).x(), pts.get(i).y()));
            }
            d = pb.toString();
        }

        svg.append(String.format(Locale.ROOT,
                "    <path d=\"%s\" fill=\"none\" stroke=\"%s\" stroke-width=\"2\"%s marker-end=\"%s\"/>\n",
                d, stroke, dash, marker));

        if (edge.flowAmount().isPositive()) {
            Point2D mid = edgeLabelAnchor(pts);
            double lx = mid.x();
            double ly = mid.y() - 4.0d;
            String label = formatAmount(edge.resource(), edge.flowAmount());
            svg.append(String.format(Locale.ROOT,
                    "    <text x=\"%.1f\" y=\"%.1f\" text-anchor=\"middle\" fill=\"#a9b1d6\" font-family=\"Segoe UI, sans-serif\" font-size=\"10\">%s</text>\n",
                    lx, ly, escapeXml(label)));
        }
    }

    /** Midpoint of the middle cubic Bezier segment so long routed edges keep their label on the curve. */
    private static Point2D edgeLabelAnchor(List<Point2D> pts) {
        if (pts.size() >= 4 && (pts.size() - 1) % 3 == 0) {
            int segments = (pts.size() - 1) / 3;
            int base = (segments / 2) * 3;
            Point2D p0 = pts.get(base);
            Point2D p1 = pts.get(base + 1);
            Point2D p2 = pts.get(base + 2);
            Point2D p3 = pts.get(base + 3);
            double x = (p0.x() + 3.0d * p1.x() + 3.0d * p2.x() + p3.x()) / 8.0d;
            double y = (p0.y() + 3.0d * p1.y() + 3.0d * p2.y() + p3.y()) / 8.0d;
            return new Point2D(x, y);
        }
        Point2D p1 = pts.get(1);
        Point2D p2 = pts.get(pts.size() - 2);
        return new Point2D((p1.x() + p2.x()) / 2.0d, (p1.y() + p2.y()) / 2.0d);
    }

    private static void renderNode(StringBuilder svg, FlowNode node, NodeLayout nl, boolean isRoot) {
        String fill;
        String border;
        if (isRoot) {
            fill = "#283457";
            border = "#7aa2f7";
        } else if (node.kind() == NodeKind.STOCK_SATISFIED) {
            fill = "#1f3328";
            border = "#9ece6a";
        } else if (node.kind() == NodeKind.RAW_MATERIAL) {
            fill = "#2a2433";
            border = "#bb9af7";
        } else if (node.kind() == NodeKind.CATALYST) {
            fill = "#332a1f";
            border = "#e0af68";
        } else if (node.kind() == NodeKind.DERIVATIVE) {
            fill = "#1f2e33";
            border = "#73daca";
        } else {
            fill = "#24283b";
            border = "#565f89";
        }

        svg.append(String.format(Locale.ROOT,
                "    <rect x=\"%.1f\" y=\"%.1f\" width=\"%.1f\" height=\"%.1f\" rx=\"8\" ry=\"8\" fill=\"%s\" stroke=\"%s\" stroke-width=\"%s\"/>\n",
                nl.x(), nl.y(), nl.width(), nl.height(), fill, border, isRoot ? "2.5" : "1.5"));

        // Line 1: Resource name
        String name = truncate(node.primaryResource().displayName(), 22);
        svg.append(String.format(Locale.ROOT,
                "    <text x=\"%.1f\" y=\"%.1f\" fill=\"#c0caf5\" font-family=\"Segoe UI, sans-serif\" font-size=\"12\" font-weight=\"bold\">%s</text>\n",
                nl.x() + 10.0d, nl.y() + 18.0d, escapeXml(name)));

        // Line 2: Quantity / Stock status
        String line2;
        if (node.kind() == NodeKind.STOCK_SATISFIED) {
            line2 = "STOCK OK (" + formatAmount(node.primaryResource(), node.stockAllocated()) + ")";
        } else if (node.kind() == NodeKind.DERIVATIVE) {
            line2 = "Derivative (" + (node.recipe() != null ? node.recipe().machineDisplayName() : "") + ")";
        } else {
            line2 = "Need: " + formatAmount(node.primaryResource(), node.netRequired());
            if (node.stockAllocated().isPositive()) {
                line2 += " (ME:" + formatAmount(node.primaryResource(), node.stockAllocated()) + ")";
            }
        }
        svg.append(String.format(Locale.ROOT,
                "    <text x=\"%.1f\" y=\"%.1f\" fill=\"#7dcfff\" font-family=\"Segoe UI, sans-serif\" font-size=\"10.5\">%s</text>\n",
                nl.x() + 10.0d, nl.y() + 35.0d, escapeXml(truncate(line2, 27))));

        // Line 3: Machine / FE / Duration
        String line3 = "";
        if (node.recipe() != null && node.kind() == NodeKind.PRODUCTION) {
            boolean customTier = node.appliedTier() != null
                    && !com.mekaflow.core.model.MachineTier.NORMAL.id().equals(node.appliedTier().id());
            if (customTier) {
                line3 = truncate(node.appliedTier().displayName(), 10) + " x" + node.machinesCeiling()
                        + " | " + QuantityFormatter.formatDurationTicks(node.nodeDurationTicks());
            } else {
                line3 = truncate(node.recipe().machineDisplayName(), 15) + " x" + node.machinesCeiling()
                        + " | " + QuantityFormatter.formatEnergyPerTick(node.activeFePerTick());
            }
        } else if (node.kind() == NodeKind.RAW_MATERIAL) {
            line3 = node.stoppedByUser() ? "Pinned Raw" : (node.truncatedByDepth() ? "Depth Limit (+)" : "Raw Input");
        } else if (node.kind() == NodeKind.CATALYST) {
            line3 = "Catalyst (Non-consumed)";
        }
        if (!line3.isEmpty()) {
            svg.append(String.format(Locale.ROOT,
                    "    <text x=\"%.1f\" y=\"%.1f\" fill=\"#9aa5ce\" font-family=\"Segoe UI, sans-serif\" font-size=\"10\">%s</text>\n",
                    nl.x() + 10.0d, nl.y() + 53.0d, escapeXml(truncate(line3, 28))));
        }
    }

    private static String formatAmount(ResourceKey key, BigRational amount) {
        return key.kind().isFluidLike()
                ? QuantityFormatter.formatFluidMb(amount)
                : QuantityFormatter.formatCount(amount);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s == null ? "" : s;
        }
        int cut = Math.max(0, maxLen - 1);
        if (cut > 0 && Character.isHighSurrogate(s.charAt(cut - 1))) {
            cut--;
        }
        return s.substring(0, cut) + "…";
    }

    private static String escapeXml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                continue;
            }
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }
}
