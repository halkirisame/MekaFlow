package com.mekaflow.core.layout;

import com.mekaflow.core.export.SvgChartExporter;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowGraphSolver;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SugiyamaLayoutEngineTest {

    private static final double EPS = 1.0e-6d;

    private final SugiyamaLayoutEngine engine = new SugiyamaLayoutEngine();

    @Test
    void largeChartsKeepNodesApartAndEdgesOffNodes() {
        for (FlowGraph graph : List.of(LayoutTestGraphs.screenshotLike(), LayoutTestGraphs.large())) {
            for (LayoutDirection direction : LayoutDirection.values()) {
                ChartLayout layout = engine.layout(graph, direction);
                LayoutMetrics metrics = LayoutMetrics.measure(layout);
                assertEquals(graph.nodes().size(), layout.nodes().size());
                assertEquals(graph.edges().size(), layout.edges().size());
                assertEquals(0, metrics.nodeOverlaps(), direction + " node overlaps");
                assertEquals(0, metrics.edgeNodeOverlaps(), direction + " edges through nodes");
                assertInsideBounds(layout);
            }
        }
    }

    /**
     * The reported chart (5.png): before this engine a 322-node chart of this shape had 113 nodes in its tallest
     * layer, 6959 visible crossings and was 10596px tall; the bounds below leave some room above the current
     * values (29, 1331, 2882px) so they catch a regression rather than a small tuning change.
     */
    @Test
    void screenshotShapedChartStaysCompact() {
        ChartLayout layout = engine.layout(LayoutTestGraphs.screenshotLike(), LayoutDirection.LEFT_TO_RIGHT);
        LayoutMetrics metrics = LayoutMetrics.measure(layout);
        assertTrue(metrics.maxNodesPerLayer() <= 36, "tallest layer " + metrics.maxNodesPerLayer());
        assertTrue(metrics.crossings() <= 2000, "crossings " + metrics.crossings());
        assertTrue(metrics.height() <= 4000.0d, "height " + metrics.height());
    }

    @Test
    void denseChartCrossingsStayBounded() {
        LayoutMetrics metrics = LayoutMetrics.measure(
                engine.layout(LayoutTestGraphs.large(), LayoutDirection.LEFT_TO_RIGHT));
        assertTrue(metrics.crossings() <= 20000, "crossings " + metrics.crossings()); // was 33395, now 14936
        assertTrue(metrics.maxNodesPerLayer() <= 42, "tallest layer " + metrics.maxNodesPerLayer());
    }

    @Test
    void shallowBranchSitsNextToItsConsumer() {
        // root <- c4 <- c3 <- c2 <- c1 <- ore, plus a short branch root <- plate <- dust
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        List<FlowEdge> edges = new ArrayList<>();
        String previous = "ore";
        nodes.put("ore", LayoutTestGraphs.node("ore", NodeKind.RAW_MATERIAL, 5));
        for (int i = 1; i <= 4; i++) {
            String id = "c" + i;
            nodes.put(id, LayoutTestGraphs.node(id, NodeKind.PRODUCTION, 5 - i));
            edges.add(LayoutTestGraphs.edge(previous, id, EdgeKind.MATERIAL_FLOW));
            previous = id;
        }
        nodes.put("root", LayoutTestGraphs.node("root", NodeKind.PRODUCTION, 0));
        nodes.put("plate", LayoutTestGraphs.node("plate", NodeKind.PRODUCTION, 1));
        nodes.put("dust", LayoutTestGraphs.node("dust", NodeKind.RAW_MATERIAL, 2));
        edges.add(LayoutTestGraphs.edge("c4", "root", EdgeKind.MATERIAL_FLOW));
        edges.add(LayoutTestGraphs.edge("plate", "root", EdgeKind.MATERIAL_FLOW));
        edges.add(LayoutTestGraphs.edge("dust", "plate", EdgeKind.MATERIAL_FLOW));
        FlowGraph graph = new FlowGraph(null, "root", nodes, edges, null);

        ChartLayout layout = engine.layout(graph, LayoutDirection.LEFT_TO_RIGHT);
        int root = layout.nodes().get("root").layer();
        assertEquals(root - 1, layout.nodes().get("plate").layer());
        assertEquals(root - 2, layout.nodes().get("dust").layer());
        for (EdgeLayout el : layout.edges()) {
            assertEquals(4, el.points().size(), "every edge spans one layer");
        }
    }

    @Test
    void sharedProducerUsesOneTrunkToItsConsumers() {
        // iron feeds a (layer 1), c (layer 3) and root (layer 4) through one trunk
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        for (String id : List.of("iron", "a", "b", "c", "root")) {
            nodes.put(id, LayoutTestGraphs.node(id, id.equals("iron") ? NodeKind.RAW_MATERIAL : NodeKind.PRODUCTION, 0));
        }
        List<FlowEdge> edges = List.of(
                LayoutTestGraphs.edge("a", "b", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("b", "c", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("c", "root", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("iron", "a", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("iron", "c", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("iron", "root", EdgeKind.MATERIAL_FLOW));
        ChartLayout layout = engine.layout(new FlowGraph(null, "root", nodes, edges, null),
                LayoutDirection.LEFT_TO_RIGHT);
        List<Point2D> toC = route(layout, "iron", "c");
        List<Point2D> toRoot = route(layout, "iron", "root");
        // An S-curve into each layer, a straight run through layers 1 and 2 (and 3 for root): 6 * span - 2 points
        assertEquals(16, toC.size());
        assertEquals(22, toRoot.size());
        // Same start and the same runs through layers 1 and 2: the edges overlap up to where c branches off
        for (int i = 0; i < 13; i++) {
            assertEquals(toC.get(i), toRoot.get(i), "point " + i);
        }
        // then c's edge ends on c while root's runs on through a lane of layer 3
        assertTrue(!toC.get(15).equals(toRoot.get(15)));
    }

    @Test
    void edgesAttachToTheirNodesAndFlowFromLowToHighLayers() {
        FlowGraph graph = LayoutTestGraphs.screenshotLike();
        for (LayoutDirection direction : LayoutDirection.values()) {
            ChartLayout layout = engine.layout(graph, direction);
            for (EdgeLayout el : layout.edges()) {
                List<Point2D> pts = el.points();
                assertTrue(pts.size() >= 4 && (pts.size() - 1) % 3 == 0, "Bezier chain, got " + pts.size());
                NodeLayout from = layout.nodes().get(el.edge().fromNodeId());
                NodeLayout to = layout.nodes().get(el.edge().toNodeId());
                assertOnBorder(from, pts.get(0));
                assertOnBorder(to, pts.get(pts.size() - 1));
                boolean feedback = el.edge().kind() == EdgeKind.FEEDBACK_CYCLE
                        || el.edge().kind() == EdgeKind.BYPRODUCT_REUSE;
                if (!feedback) {
                    assertTrue(to.layer() > from.layer(), el.edge() + " goes against the layers");
                }
            }
            NodeLayout root = layout.nodes().get(graph.rootNodeId());
            for (NodeLayout node : layout.nodes().values()) {
                assertTrue(node.layer() <= root.layer());
                if (direction == LayoutDirection.LEFT_TO_RIGHT) {
                    assertTrue(node.x() <= root.x() + EPS, "root is the rightmost column");
                } else {
                    assertTrue(node.y() >= root.y() - EPS, "root is the top row");
                }
            }
        }
    }

    @Test
    void feedbackEdgeRunsBetweenItsEndsInsteadOfLoopingAroundTheChart() {
        // a -> b -> c -> d -> root, with d feeding back into a, plus 12 unrelated inputs of root to push nodes apart
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        List<FlowEdge> edges = new ArrayList<>();
        for (String id : List.of("a", "b", "c", "d", "root")) {
            nodes.put(id, LayoutTestGraphs.node(id, NodeKind.PRODUCTION, 0));
        }
        edges.add(LayoutTestGraphs.edge("a", "b", EdgeKind.MATERIAL_FLOW));
        edges.add(LayoutTestGraphs.edge("b", "c", EdgeKind.MATERIAL_FLOW));
        edges.add(LayoutTestGraphs.edge("c", "d", EdgeKind.MATERIAL_FLOW));
        edges.add(LayoutTestGraphs.edge("d", "root", EdgeKind.MATERIAL_FLOW));
        for (int i = 0; i < 12; i++) {
            String raw = "r" + i;
            String mid = "m" + i;
            nodes.put(raw, LayoutTestGraphs.node(raw, NodeKind.RAW_MATERIAL, 0));
            nodes.put(mid, LayoutTestGraphs.node(mid, NodeKind.PRODUCTION, 0));
            edges.add(LayoutTestGraphs.edge(raw, mid, EdgeKind.MATERIAL_FLOW));
            edges.add(LayoutTestGraphs.edge(mid, i % 2 == 0 ? "c" : "root", EdgeKind.MATERIAL_FLOW));
        }
        edges.add(LayoutTestGraphs.edge("d", "a", EdgeKind.FEEDBACK_CYCLE));
        ChartLayout layout = engine.layout(new FlowGraph(null, "root", nodes, edges, null),
                LayoutDirection.LEFT_TO_RIGHT);

        NodeLayout a = layout.nodes().get("a");
        NodeLayout d = layout.nodes().get("d");
        List<Point2D> feedback = route(layout, "d", "a");
        double[] box = LayoutMetricsBox.of(LayoutMetrics.sample(feedback));
        // Within the columns of its ends, and never further from them vertically than one node pitch
        assertTrue(box[0] >= a.right() - EPS && box[2] <= d.x() + EPS, "stays between the two columns");
        double top = Math.min(a.y(), d.y()) - (SugiyamaLayoutEngine.DEFAULT_NODE_HEIGHT
                + SugiyamaLayoutEngine.DEFAULT_SIBLING_GAP);
        double bottom = Math.max(a.bottom(), d.bottom()) + SugiyamaLayoutEngine.DEFAULT_NODE_HEIGHT
                + SugiyamaLayoutEngine.DEFAULT_SIBLING_GAP;
        assertTrue(box[1] >= top && box[3] <= bottom, "no wide arc above or below its ends");
        // Drawn from d back to a
        assertOnBorder(d, feedback.get(0));
        assertOnBorder(a, feedback.get(feedback.size() - 1));
    }

    @Test
    void sameLayerEdgesSelfLoopsAndMaterialCyclesAreLaidOut() {
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        for (String id : List.of("x", "y", "u", "w", "root")) {
            nodes.put(id, LayoutTestGraphs.node(id, NodeKind.PRODUCTION, 0));
        }
        List<FlowEdge> edges = List.of(
                LayoutTestGraphs.edge("x", "root", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("y", "root", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("x", "y", EdgeKind.BYPRODUCT_REUSE),   // same layer
                LayoutTestGraphs.edge("y", "y", EdgeKind.FEEDBACK_CYCLE),    // self loop
                LayoutTestGraphs.edge("u", "w", EdgeKind.MATERIAL_FLOW),
                LayoutTestGraphs.edge("w", "u", EdgeKind.MATERIAL_FLOW),     // material cycle (imported chart)
                LayoutTestGraphs.edge("w", "root", EdgeKind.MATERIAL_FLOW));
        for (LayoutDirection direction : LayoutDirection.values()) {
            ChartLayout layout = engine.layout(new FlowGraph(null, "root", nodes, edges, null), direction);
            assertEquals(5, layout.nodes().size());
            assertEquals(7, layout.edges().size());
            assertEquals(0, LayoutMetrics.measure(layout).nodeOverlaps());
            NodeLayout x = layout.nodes().get("x");
            NodeLayout y = layout.nodes().get("y");
            assertEquals(x.layer(), y.layer());
            List<Point2D> flat = route(layout, "x", "y");
            assertEquals(4, flat.size());
            assertOnBorder(x, flat.get(0));
            assertOnBorder(y, flat.get(3));
            List<Point2D> loop = route(layout, "y", "y");
            assertEquals(4, loop.size());
            assertOnBorder(y, loop.get(0));
            assertOnBorder(y, loop.get(3));
            assertInsideBounds(layout);
        }
    }

    @Test
    void resultDoesNotDependOnNodeMapOrder() {
        FlowGraph graph = LayoutTestGraphs.medium();
        List<String> ids = new ArrayList<>(graph.nodes().keySet());
        Collections.shuffle(ids, new Random(42L));
        Map<String, FlowNode> shuffled = new LinkedHashMap<>();
        for (String id : ids) {
            shuffled.put(id, graph.nodes().get(id));
        }
        FlowGraph other = new FlowGraph(null, graph.rootNodeId(), shuffled, graph.edges(), null);
        ChartLayout first = engine.layout(graph, LayoutDirection.LEFT_TO_RIGHT);
        ChartLayout second = engine.layout(other, LayoutDirection.LEFT_TO_RIGHT);
        assertEquals(first.nodes(), second.nodes());
        assertEquals(first.edges(), second.edges());
    }

    @Test
    void emptyAndSingleNodeCharts() {
        ChartLayout empty = engine.layout(new FlowGraph(null, "root", Map.of(), List.of(), null),
                LayoutDirection.LEFT_TO_RIGHT);
        assertTrue(empty.nodes().isEmpty());
        ChartLayout single = engine.layout(new FlowGraph(null, "root",
                Map.of("root", LayoutTestGraphs.node("root", NodeKind.PRODUCTION, 0)), List.of(), null),
                LayoutDirection.TOP_TO_BOTTOM);
        NodeLayout root = single.nodes().get("root");
        assertEquals(SugiyamaLayoutEngine.DEFAULT_PADDING, root.x(), EPS);
        assertEquals(SugiyamaLayoutEngine.DEFAULT_PADDING, root.y(), EPS);
    }

    @Test
    void svgExportDrawsMultiPieceEdgesAsBezierChains() {
        ResourceKey iron = ResourceKey.item("minecraft:iron_ingot", "Iron Ingot");
        ResourceKey alloy = ResourceKey.item("mekanism:alloy_infused", "Infused Alloy");
        ResourceKey reinforced = ResourceKey.item("mekanism:alloy_reinforced", "Reinforced Alloy");
        ResourceKey atomic = ResourceKey.item("mekanism:alloy_atomic", "Atomic Alloy");
        RecipeGraphIndex index = RecipeGraphIndex.builder()
                .addRecipe(recipe("infused", List.of(iron), alloy))
                .addRecipe(recipe("reinforced", List.of(alloy), reinforced))
                .addRecipe(recipe("atomic", List.of(reinforced, iron), atomic))
                .build();
        FlowGraph graph = new FlowGraphSolver(index).solve(ChartConfig.builder(atomic).targetQuantity(4).build());
        ChartLayout layout = engine.layout(graph, LayoutDirection.LEFT_TO_RIGHT);
        // iron -> atomic crosses two layers: 5 pieces, 16 points; the other edges are single S-curves
        assertEquals(1, layout.edges().stream().filter(el -> el.points().size() == 16).count());

        String svg = SvgChartExporter.exportToSvg(graph, layout);
        Matcher path = Pattern.compile("<path d=\"(M [^\"]*)\" fill=\"none\"").matcher(svg);
        int edgePaths = 0;
        int chains = 0;
        while (path.find()) {
            edgePaths++;
            int curves = path.group(1).split(" C ", -1).length - 1;
            assertTrue(curves == 1 || curves == 5, path.group(1));
            if (curves == 5) {
                chains++;
            }
        }
        assertEquals(layout.edges().size(), edgePaths);
        assertEquals(1, chains);
    }

    private static NormalizedRecipe recipe(String id, List<ResourceKey> inputs, ResourceKey output) {
        List<IngredientSlot> slots = new ArrayList<>();
        for (ResourceKey input : inputs) {
            slots.add(IngredientSlot.of(input, 1));
        }
        return new NormalizedRecipe("mekanism:" + id, "mekanism:infuser", "Metallurgic Infuser", null, slots,
                List.of(OutputSlot.of(output, 1)),
                ProcessSpec.simple(BigRational.of(200), BigRational.of(20), AccuracyLevel.EXACT), "mekanism", 10);
    }

    private static List<Point2D> route(ChartLayout layout, String from, String to) {
        return layout.edges().stream()
                .filter(el -> el.edge().fromNodeId().equals(from) && el.edge().toNodeId().equals(to))
                .findFirst().orElseThrow().points();
    }

    private static void assertOnBorder(NodeLayout node, Point2D p) {
        boolean onVertical = (Math.abs(p.x() - node.x()) < EPS || Math.abs(p.x() - node.right()) < EPS)
                && p.y() >= node.y() - EPS && p.y() <= node.bottom() + EPS;
        boolean onHorizontal = (Math.abs(p.y() - node.y()) < EPS || Math.abs(p.y() - node.bottom()) < EPS)
                && p.x() >= node.x() - EPS && p.x() <= node.right() + EPS;
        assertTrue(onVertical || onHorizontal, p + " is not on the border of " + node);
    }

    private static void assertInsideBounds(ChartLayout layout) {
        double pad = SugiyamaLayoutEngine.DEFAULT_PADDING;
        for (NodeLayout node : layout.nodes().values()) {
            assertTrue(node.x() >= pad - EPS && node.y() >= pad - EPS);
            assertTrue(node.right() <= layout.totalWidth() - pad + EPS);
            assertTrue(node.bottom() <= layout.totalHeight() - pad + EPS);
        }
        for (EdgeLayout el : layout.edges()) {
            for (Point2D p : el.points()) {
                assertTrue(p.x() >= pad - EPS && p.y() >= pad - EPS, "point " + p);
                assertTrue(p.x() <= layout.totalWidth() - pad + EPS && p.y() <= layout.totalHeight() - pad + EPS);
            }
        }
    }

    /** Bounding box {minX, minY, maxX, maxY} of a sampled polyline. */
    private static final class LayoutMetricsBox {
        static double[] of(double[] poly) {
            double[] box = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
            for (int i = 0; i < poly.length; i += 2) {
                box[0] = Math.min(box[0], poly[i]);
                box[1] = Math.min(box[1], poly[i + 1]);
                box[2] = Math.max(box[2], poly[i]);
                box[3] = Math.max(box[3], poly[i + 1]);
            }
            return box;
        }
    }
}
