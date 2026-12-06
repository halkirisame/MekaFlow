package com.mekaflow.core.layout;

import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Hierarchical (Sugiyama) layout for MekaFlow charts, in the four classic steps:
 * <ol>
 *     <li>Layers by network simplex ({@link LayerAssigner}): the weighted total layer span of the edges is minimal,
 *     with edges of single-consumer producers weighted up, so a shallow branch sits next to the node that consumes
 *     it instead of being pushed against the inputs. Feedback and byproduct-reuse edges do not constrain the
 *     layers.</li>
 *     <li>Every edge longer than one layer runs through a dummy node in each layer it crosses
 *     ({@link LayeredGraph}); feedback edges join in reverse, so the ends of a loop are ordered next to each other.</li>
 *     <li>Crossing reduction: barycenter sweeps with adjacent swaps, keeping the order with the fewest crossings.</li>
 *     <li>Coordinates: each node is pulled toward its neighbours (long-edge dummies harder, so long edges run
 *     straight) without breaking the order or the spacing.</li>
 * </ol>
 * Edges are emitted as chains of cubic Bezier pieces ({@code 3k+1} points): an S-curve across each gap between
 * layers and a straight run through each layer a long edge crosses, so no edge passes over a node.
 */
public final class SugiyamaLayoutEngine {

    public static final double DEFAULT_NODE_WIDTH = 176.0d;
    public static final double DEFAULT_NODE_HEIGHT = 68.0d;
    public static final double DEFAULT_LAYER_GAP = 72.0d;
    public static final double DEFAULT_SIBLING_GAP = 26.0d;
    public static final double DEFAULT_PADDING = 36.0d;

    /** Spacing between two long edges running through the same layer. */
    static final double EDGE_LANE_GAP = 6.0d;
    /** Spacing between a long edge running through a layer and a node of that layer. */
    static final double EDGE_NODE_GAP = 10.0d;
    /** Spacing between the attachment points of several edges on one side of a node. */
    static final double PORT_STEP = 10.0d;
    private static final int PLACEMENT_ROUNDS = 40;
    /** Layer-assignment weight of an edge whose producer feeds only that consumer; shared producers weigh 1. */
    private static final int PRIVATE_EDGE_WEIGHT = 8;

    private final double nodeWidth;
    private final double nodeHeight;
    private final double layerGap;
    private final double siblingGap;
    private final double padding;

    public SugiyamaLayoutEngine() {
        this(DEFAULT_NODE_WIDTH, DEFAULT_NODE_HEIGHT, DEFAULT_LAYER_GAP, DEFAULT_SIBLING_GAP, DEFAULT_PADDING);
    }

    public SugiyamaLayoutEngine(double nodeWidth, double nodeHeight, double layerGap, double siblingGap, double padding) {
        this.nodeWidth = nodeWidth;
        this.nodeHeight = nodeHeight;
        this.layerGap = layerGap;
        this.siblingGap = siblingGap;
        this.padding = padding;
    }

    public ChartLayout layout(FlowGraph graph, LayoutDirection direction) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(direction, "direction");
        if (graph.nodes().isEmpty()) {
            return new ChartLayout(direction, padding * 2, padding * 2, Map.of(), List.of());
        }
        boolean leftToRight = direction == LayoutDirection.LEFT_TO_RIGHT;
        double rankExtent = leftToRight ? nodeWidth : nodeHeight;
        double orderExtent = leftToRight ? nodeHeight : nodeWidth;

        // Node indices in id order, so the result does not depend on map iteration order
        List<String> ids = new ArrayList<>(graph.nodes().keySet());
        Collections.sort(ids);
        int n = ids.size();
        Map<String, Integer> index = new HashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            index.put(ids.get(i), i);
        }
        List<FlowEdge> edges = new ArrayList<>(graph.edges().size());
        for (FlowEdge e : graph.edges()) {
            if (index.containsKey(e.fromNodeId()) && index.containsKey(e.toNodeId())) {
                edges.add(e);
            }
        }
        int m = edges.size();
        int[] from = new int[m];
        int[] to = new int[m];
        for (int k = 0; k < m; k++) {
            from[k] = index.get(edges.get(k).fromNodeId());
            to[k] = index.get(edges.get(k).toNodeId());
        }

        // 1. Layers
        int[] rank = rank(n, edges, from, to);
        int layerCount = 1;
        for (int r : rank) {
            layerCount = Math.max(layerCount, r + 1);
        }

        // 2. Dummy chains (lower layer -> higher layer); edges leaving one producer share a trunk, feedback edges
        // keep a chain of their own, flat edges and self loops get none
        LayeredGraph.Builder builder = new LayeredGraph.Builder(rank, layerCount);
        int[][] chains = new int[m][];
        for (int k = 0; k < m; k++) {
            int a = from[k];
            int b = to[k];
            if (a == b || rank[a] == rank[b]) {
                continue;
            }
            if (rank[a] < rank[b] && !isFeedback(edges.get(k).kind())) {
                chains[k] = builder.bundledChain(a, b);
            } else {
                chains[k] = rank[a] < rank[b] ? builder.chain(a, b) : builder.chain(b, a);
            }
        }
        LayeredGraph lg = builder.build();

        // 3. Order inside the layers
        Integer root = graph.rootNodeId() == null ? null : index.get(graph.rootNodeId());
        lg.order(root == null ? -1 : root);

        // 4. Coordinates across the layers (centres)
        double[] p = place(lg, orderExtent);

        // Attachment points: several edges on one side of a node fan out in the order of their other ends
        double[] startOffset = new double[m];
        double[] endOffset = new double[m];
        assignPorts(lg, chains, from, to, p, orderExtent, startOffset, endOffset);

        // 5. Geometry in (u = across layers, v = along a layer), then mapped to x/y
        List<List<double[]>> routes = new ArrayList<>(m);
        for (int k = 0; k < m; k++) {
            routes.add(route(lg, chains[k], from[k], to[k], rank, p, rankExtent, startOffset[k], endOffset[k]));
        }

        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double[][] rects = new double[n][];
        for (int v = 0; v < n; v++) {
            double u0 = layerStart(rank[v], rankExtent);
            double[] rect = leftToRight
                    ? new double[]{u0, p[v] - nodeHeight / 2.0d}
                    : new double[]{p[v] - nodeWidth / 2.0d, -(u0 + nodeHeight)};
            rects[v] = rect;
            minX = Math.min(minX, rect[0]);
            minY = Math.min(minY, rect[1]);
        }
        for (List<double[]> route : routes) {
            for (double[] pt : route) {
                double x = leftToRight ? pt[0] : pt[1];
                double y = leftToRight ? pt[1] : -pt[0];
                minX = Math.min(minX, x);
                minY = Math.min(minY, y);
            }
        }
        double dx = padding - minX;
        double dy = padding - minY;

        Map<String, NodeLayout> nodeLayouts = new LinkedHashMap<>();
        double maxX = 0.0d;
        double maxY = 0.0d;
        for (int l = 0; l < lg.layers.length; l++) {
            int order = 0;
            for (int v : lg.layers[l]) {
                if (lg.isDummy(v)) {
                    continue;
                }
                double x = rects[v][0] + dx;
                double y = rects[v][1] + dy;
                nodeLayouts.put(ids.get(v), new NodeLayout(ids.get(v), x, y, nodeWidth, nodeHeight, rank[v], order++));
                maxX = Math.max(maxX, x + nodeWidth);
                maxY = Math.max(maxY, y + nodeHeight);
            }
        }
        List<EdgeLayout> edgeLayouts = new ArrayList<>(m);
        for (int k = 0; k < m; k++) {
            List<Point2D> points = new ArrayList<>(routes.get(k).size());
            for (double[] pt : routes.get(k)) {
                double x = (leftToRight ? pt[0] : pt[1]) + dx;
                double y = (leftToRight ? pt[1] : -pt[0]) + dy;
                points.add(new Point2D(x, y));
                maxX = Math.max(maxX, x);
                maxY = Math.max(maxY, y);
            }
            edgeLayouts.add(new EdgeLayout(edges.get(k), points));
        }
        return new ChartLayout(direction, maxX + padding, maxY + padding, nodeLayouts, edgeLayouts);
    }

    /**
     * Ranks over the material, catalyst and derivative edges. Any cycle among them (the solver already demotes
     * cycles to feedback edges, so this only guards imported or hand-built graphs) is broken by reversing the edges
     * a depth-first walk finds closing it.
     *
     * <p>An edge from a producer with a single consumer weighs {@link #PRIVATE_EDGE_WEIGHT}, an edge from a shared
     * producer (a basic ingot used all over the chart) weighs 1. With equal weights a branch that also uses a shared
     * material is as cheap far left as next to its consumer, and the network simplex leaves it on the left, which
     * stacks every shallow branch into the first few layers.</p>
     */
    private static int[] rank(int n, List<FlowEdge> edges, int[] from, int[] to) {
        List<Integer> ranked = new ArrayList<>();
        for (int k = 0; k < edges.size(); k++) {
            if (!isFeedback(edges.get(k).kind()) && from[k] != to[k]) {
                ranked.add(k);
            }
        }
        List<List<Integer>> out = new ArrayList<>(n);
        for (int v = 0; v < n; v++) {
            out.add(new ArrayList<>());
        }
        for (int i = 0; i < ranked.size(); i++) {
            out.get(from[ranked.get(i)]).add(i);
        }
        boolean[] reversed = new boolean[ranked.size()];
        int[] state = new int[n];
        int[] stack = new int[n];
        int[] cursor = new int[n];
        for (int s = 0; s < n; s++) {
            if (state[s] != 0) {
                continue;
            }
            int top = 0;
            stack[top++] = s;
            state[s] = 1;
            cursor[s] = 0;
            while (top > 0) {
                int v = stack[top - 1];
                List<Integer> outs = out.get(v);
                if (cursor[v] < outs.size()) {
                    int i = outs.get(cursor[v]++);
                    int w = to[ranked.get(i)];
                    if (state[w] == 0) {
                        state[w] = 1;
                        cursor[w] = 0;
                        stack[top++] = w;
                    } else if (state[w] == 1) {
                        reversed[i] = true;
                    }
                } else {
                    state[v] = 2;
                    top--;
                }
            }
        }
        int[] tails = new int[ranked.size()];
        int[] heads = new int[ranked.size()];
        int[] weights = new int[ranked.size()];
        int[] distinctOut = new int[n];
        int[] firstConsumer = new int[n];
        Arrays.fill(firstConsumer, -1);
        for (int i = 0; i < ranked.size(); i++) {
            int k = ranked.get(i);
            tails[i] = reversed[i] ? to[k] : from[k];
            heads[i] = reversed[i] ? from[k] : to[k];
            int t = tails[i];
            int h = heads[i];
            if (distinctOut[t] == 0) {
                firstConsumer[t] = h;
                distinctOut[t] = 1;
            } else if (distinctOut[t] == 1 && firstConsumer[t] != h) {
                distinctOut[t] = 2;
            }
        }
        for (int i = 0; i < ranked.size(); i++) {
            weights[i] = distinctOut[tails[i]] == 1 ? PRIVATE_EDGE_WEIGHT : 1;
        }
        return LayerAssigner.assign(n, tails, heads, weights);
    }

    /**
     * Positions along the layers: Gauss-Seidel rounds pull every node to the weighted mean of its neighbours, then
     * resolve the order and spacing constraints of the layer exactly (weighted isotonic regression, pool adjacent
     * violators), which never increases the total of weight * distance^2 over all segments.
     */
    private double[] place(LayeredGraph g, double orderExtent) {
        double[] p = new double[g.count];
        for (int[] arr : g.layers) {
            double[] off = offsets(g, arr, orderExtent);
            double half = arr.length == 0 ? 0.0d : off[arr.length - 1] / 2.0d;
            for (int i = 0; i < arr.length; i++) {
                p[arr[i]] = off[i] - half;
            }
        }
        double[][] layerOffsets = new double[g.layers.length][];
        for (int l = 0; l < g.layers.length; l++) {
            layerOffsets[l] = offsets(g, g.layers[l], orderExtent);
        }
        for (int round = 0; round < PLACEMENT_ROUNDS; round++) {
            boolean down = round % 2 == 0;
            double maxDelta = 0.0d;
            for (int i = 0; i < g.layers.length; i++) {
                int l = down ? i : g.layers.length - 1 - i;
                double delta = relax(g, g.layers[l], layerOffsets[l], p);
                if (delta > maxDelta) {
                    maxDelta = delta;
                }
            }
            if (maxDelta < 1.0e-4d) {
                break;
            }
        }
        return p;
    }

    private double relax(LayeredGraph g, int[] arr, double[] off, double[] p) {
        int k = arr.length;
        if (k == 0) {
            return 0.0d;
        }
        double[] target = new double[k];
        double[] weight = new double[k];
        for (int i = 0; i < k; i++) {
            int v = arr[i];
            double sum = 0.0d;
            double sumW = 0.0d;
            for (int j = 0; j < g.left[v].length; j++) {
                sum += g.leftWeight[v][j] * p[g.left[v][j]];
                sumW += g.leftWeight[v][j];
            }
            for (int j = 0; j < g.right[v].length; j++) {
                sum += g.rightWeight[v][j] * p[g.right[v][j]];
                sumW += g.rightWeight[v][j];
            }
            if (sumW == 0.0d) {
                target[i] = p[v] - off[i];
                weight[i] = 1.0e-3d;
            } else {
                target[i] = sum / sumW - off[i];
                weight[i] = sumW;
            }
        }
        // Pool adjacent violators: blocks of equal value, non-decreasing
        int[] blockStart = new int[k];
        double[] blockWeight = new double[k];
        double[] blockMean = new double[k];
        int blocks = 0;
        for (int i = 0; i < k; i++) {
            blockStart[blocks] = i;
            blockWeight[blocks] = weight[i];
            blockMean[blocks] = target[i];
            blocks++;
            while (blocks > 1 && blockMean[blocks - 2] > blockMean[blocks - 1]) {
                double w = blockWeight[blocks - 2] + blockWeight[blocks - 1];
                blockMean[blocks - 2] = (blockMean[blocks - 2] * blockWeight[blocks - 2]
                        + blockMean[blocks - 1] * blockWeight[blocks - 1]) / w;
                blockWeight[blocks - 2] = w;
                blocks--;
            }
        }
        double maxDelta = 0.0d;
        for (int b = 0; b < blocks; b++) {
            int end = b + 1 < blocks ? blockStart[b + 1] : k;
            for (int i = blockStart[b]; i < end; i++) {
                double next = blockMean[b] + off[i];
                double delta = Math.abs(next - p[arr[i]]);
                if (delta > maxDelta) {
                    maxDelta = delta;
                }
                p[arr[i]] = next;
            }
        }
        return maxDelta;
    }

    /** Cumulative minimum distance from the first node of the layer to each node (centre to centre). */
    private double[] offsets(LayeredGraph g, int[] arr, double orderExtent) {
        double[] off = new double[arr.length];
        for (int i = 1; i < arr.length; i++) {
            off[i] = off[i - 1] + separation(g, arr[i - 1], arr[i], orderExtent);
        }
        return off;
    }

    private double separation(LayeredGraph g, int a, int b, double orderExtent) {
        boolean da = g.isDummy(a);
        boolean db = g.isDummy(b);
        if (da && db) {
            return EDGE_LANE_GAP;
        }
        if (da || db) {
            return orderExtent / 2.0d + EDGE_NODE_GAP;
        }
        return orderExtent + siblingGap;
    }

    private static void assignPorts(LayeredGraph g, int[][] chains, int[] from, int[] to, double[] p,
                                    double orderExtent, double[] startOffset, double[] endOffset) {
        int m = chains.length;
        // high side of each node: chains leaving toward higher layers, flat edges and self loops
        // low side: chains arriving from lower layers
        List<List<int[]>> high = new ArrayList<>(g.realCount);
        List<List<int[]>> low = new ArrayList<>(g.realCount);
        for (int v = 0; v < g.realCount; v++) {
            high.add(new ArrayList<>());
            low.add(new ArrayList<>());
        }
        // entry: {edge index, end (0 = start of the chain / from, 1 = end of the chain / to), neighbour}
        for (int k = 0; k < m; k++) {
            int[] chain = chains[k];
            if (chain != null) {
                high.get(chain[0]).add(new int[]{k, 0, chain[1]});
                low.get(chain[chain.length - 1]).add(new int[]{k, 1, chain[chain.length - 2]});
            } else if (from[k] != to[k]) {
                high.get(from[k]).add(new int[]{k, 0, to[k]});
                high.get(to[k]).add(new int[]{k, 1, from[k]});
            }
        }
        double span = orderExtent * 0.5d;
        for (int v = 0; v < g.realCount; v++) {
            for (List<int[]> side : List.of(high.get(v), low.get(v))) {
                int count = side.size();
                if (count < 2) {
                    continue;
                }
                side.sort((a, b) -> {
                    int c = Double.compare(p[a[2]], p[b[2]]);
                    if (c != 0) {
                        return c;
                    }
                    c = Integer.compare(a[2], b[2]);
                    return c != 0 ? c : Integer.compare(a[0], b[0]);
                });
                // Edges sharing a trunk dummy hop share the port; parallel direct edges get separate ports
                int[] slot = new int[count];
                for (int i = 1; i < count; i++) {
                    int nb = side.get(i)[2];
                    boolean sharedTrunk = nb == side.get(i - 1)[2] && g.isDummy(nb);
                    slot[i] = slot[i - 1] + (sharedTrunk ? 0 : 1);
                }
                int slots = slot[count - 1] + 1;
                if (slots < 2) {
                    continue;
                }
                double step = Math.min(PORT_STEP, span / (slots - 1));
                for (int i = 0; i < count; i++) {
                    int[] entry = side.get(i);
                    double offset = (slot[i] - (slots - 1) / 2.0d) * step;
                    int k = entry[0];
                    if (entry[1] == 0) {
                        startOffset[k] = offset;
                    } else {
                        endOffset[k] = offset;
                    }
                }
            }
        }
    }

    /**
     * Control points of one edge, from its {@code from} node to its {@code to} node, in (u, v) coordinates.
     * For a chain the offsets belong to its lower end ({@code startOffset}) and its higher end ({@code endOffset}).
     */
    private List<double[]> route(LayeredGraph g, int[] chain, int a, int b, int[] rank, double[] p,
                                 double rankExtent, double startOffset, double endOffset) {
        List<double[]> pts = new ArrayList<>();
        if (a == b) {
            double uR = layerStart(rank[a], rankExtent) + rankExtent;
            double vc = p[a];
            double reach = Math.min(40.0d, layerGap * 0.55d);
            pts.add(new double[]{uR, vc - 8.0d});
            pts.add(new double[]{uR + reach, vc - 30.0d});
            pts.add(new double[]{uR + reach, vc + 30.0d});
            pts.add(new double[]{uR, vc + 8.0d});
            return pts;
        }
        if (chain == null) {
            // Same layer: a short arc into the gap on the high side of the layer
            double uR = layerStart(rank[a], rankExtent) + rankExtent;
            double va = p[a] + startOffset;
            double vb = p[b] + endOffset;
            double reach = layerGap * 0.6d;
            pts.add(new double[]{uR, va});
            pts.add(new double[]{uR + reach, va});
            pts.add(new double[]{uR + reach, vb});
            pts.add(new double[]{uR, vb});
            return pts;
        }
        int lo = chain[0];
        int last = chain.length - 1;
        double ua = layerStart(rank[lo], rankExtent) + rankExtent;
        double va = p[lo] + startOffset;
        pts.add(new double[]{ua, va});
        for (int j = 1; j <= last; j++) {
            int c = chain[j];
            double ub = layerStart(g.layer[c], rankExtent);
            double vb = p[c] + (j == last ? endOffset : 0.0d);
            double h = (ub - ua) / 2.0d;
            pts.add(new double[]{ua + h, va});
            pts.add(new double[]{ub - h, vb});
            pts.add(new double[]{ub, vb});
            if (j < last) {
                double ue = ub + rankExtent;
                pts.add(new double[]{ub + rankExtent / 3.0d, vb});
                pts.add(new double[]{ub + rankExtent * 2.0d / 3.0d, vb});
                pts.add(new double[]{ue, vb});
                ua = ue;
                va = vb;
            }
        }
        if (lo != a) {
            Collections.reverse(pts);
        }
        return pts;
    }

    private double layerStart(int layer, double rankExtent) {
        return layer * (rankExtent + layerGap);
    }

    private static boolean isFeedback(EdgeKind kind) {
        return kind == EdgeKind.FEEDBACK_CYCLE || kind == EdgeKind.BYPRODUCT_REUSE;
    }
}
