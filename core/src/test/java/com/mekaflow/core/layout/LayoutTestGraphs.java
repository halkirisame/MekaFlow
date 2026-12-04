package com.mekaflow.core.layout;

import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Synthetic charts shaped like a DAG_MERGED modpack chart: a deep chain of tiers toward the root, each tier also
 * pulling in shallow sub-trees from the last few tiers, raw materials shared across the whole chart, a few catalysts,
 * feedback cycles back to an ancestor on the expansion path and byproduct reuse edges.
 */
final class LayoutTestGraphs {

    private static final String CYCLE = "<cycle>";

    private LayoutTestGraphs() {
    }

    static FlowGraph modpackLike(long seed, int tiers, int itemsPerTier, int raws, double cycleChance, int byproducts) {
        Random rnd = new Random(seed);
        Map<String, List<String>> recipes = new LinkedHashMap<>();
        for (int t = 1; t <= tiers; t++) {
            for (int k = 0; k < itemsPerTier; k++) {
                List<String> inputs = new ArrayList<>();
                if (k == 0 && t > 1) {
                    inputs.add(item(t - 1, 0));
                }
                if (t > 1) {
                    int extra = 1 + rnd.nextInt(3);
                    for (int i = 0; i < extra; i++) {
                        int lo = Math.max(1, t - 3);
                        int tier = lo + rnd.nextInt(t - lo);
                        inputs.add(item(tier, rnd.nextInt(itemsPerTier)));
                    }
                }
                int rawCount = (t == 1 ? 1 : 0) + rnd.nextInt(3);
                for (int i = 0; i < rawCount; i++) {
                    double u = rnd.nextDouble();
                    inputs.add("raw" + (int) Math.floor(raws * u * u));
                }
                if (rnd.nextDouble() < 0.12d) {
                    inputs.add("cat" + rnd.nextInt(5));
                }
                if (t > 2 && rnd.nextDouble() < cycleChance) {
                    inputs.add(CYCLE);
                }
                recipes.put(item(t, k), inputs);
            }
        }

        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        List<FlowEdge> edges = new ArrayList<>();
        Set<String> edgeKeys = new LinkedHashSet<>();
        String root = item(tiers, 0);
        expand(root, 0, recipes, nodes, edges, edgeKeys, new ArrayDeque<>(), rnd);

        List<String> production = new ArrayList<>();
        for (FlowNode node : nodes.values()) {
            if (node.kind() == NodeKind.PRODUCTION && !node.nodeId().equals(root)) {
                production.add(node.nodeId());
            }
        }
        List<String> all = new ArrayList<>(nodes.keySet());
        for (int i = 0; i < byproducts && production.size() > 1; i++) {
            String from = production.get(rnd.nextInt(production.size()));
            String to = all.get(rnd.nextInt(all.size()));
            if (!from.equals(to) && edgeKeys.add(from + ">" + to)) {
                edges.add(edge(from, to, EdgeKind.BYPRODUCT_REUSE));
            }
        }
        return new FlowGraph(null, root, nodes, edges, null);
    }

    /** Dense tiers where most intermediates feed several later tiers: the worst case for crossings. */
    static FlowGraph large() {
        return modpackLike(5L, 18, 34, 50, 0.04d, 6);
    }

    /**
     * Shaped like the reported chart (5.png, about 430 nodes): a chain of 26 tiers to the root, each tier pulling in
     * short sub-trees of its own and a few shared intermediates, and about 120 raw materials of which a few (the
     * basic ingots) are used everywhere and most only once or twice.
     */
    static FlowGraph screenshotLike() {
        Random rnd = new Random(7L);
        int tiers = 26;
        int raws = 140;
        Map<String, List<String>> recipes = new LinkedHashMap<>();
        List<String> shared = new ArrayList<>();
        int[] counter = {0};
        for (int t = 1; t <= tiers; t++) {
            List<String> inputs = new ArrayList<>();
            if (t > 1) {
                inputs.add(item(t - 1, 0));
            }
            int branches = 2 + rnd.nextInt(3);
            for (int b = 0; b < branches; b++) {
                if (!shared.isEmpty() && rnd.nextDouble() < 0.35d) {
                    inputs.add(shared.get(rnd.nextInt(shared.size())));
                } else {
                    String sub = subTree(1 + rnd.nextInt(4), recipes, rnd, raws, counter);
                    inputs.add(sub);
                    if (rnd.nextDouble() < 0.3d) {
                        shared.add(sub);
                    }
                }
            }
            if (rnd.nextDouble() < 0.5d) {
                inputs.add(rawPick(rnd, raws));
            }
            if (t > 3 && rnd.nextDouble() < 0.15d) {
                inputs.add(CYCLE);
            }
            recipes.put(item(t, 0), inputs);
        }
        Map<String, FlowNode> nodes = new LinkedHashMap<>();
        List<FlowEdge> edges = new ArrayList<>();
        Set<String> edgeKeys = new LinkedHashSet<>();
        String root = item(tiers, 0);
        expand(root, 0, recipes, nodes, edges, edgeKeys, new ArrayDeque<>(), rnd);
        return new FlowGraph(null, root, nodes, edges, null);
    }

    /** A private processing chain of the given depth (dust -> ingot -> plate ...), sometimes with a side input. */
    private static String subTree(int depth, Map<String, List<String>> recipes, Random rnd, int raws, int[] counter) {
        String id = "s" + counter[0]++;
        List<String> inputs = new ArrayList<>();
        if (depth <= 1) {
            inputs.add(rawPick(rnd, raws));
            if (rnd.nextDouble() < 0.4d) {
                inputs.add(rawPick(rnd, raws));
            }
        } else {
            inputs.add(subTree(depth - 1, recipes, rnd, raws, counter));
            if (rnd.nextDouble() < 0.45d) {
                inputs.add(subTree(1 + rnd.nextInt(depth - 1), recipes, rnd, raws, counter));
            }
            if (rnd.nextDouble() < 0.5d) {
                inputs.add(rawPick(rnd, raws));
            }
        }
        if (rnd.nextDouble() < 0.08d) {
            inputs.add("cat" + rnd.nextInt(5));
        }
        recipes.put(id, inputs);
        return id;
    }

    private static String rawPick(Random rnd, int raws) {
        double u = rnd.nextDouble();
        return "raw" + (int) Math.floor(raws * u * u * u);
    }

    static FlowGraph medium() {
        return modpackLike(11L, 10, 14, 24, 0.05d, 3);
    }

    static FlowGraph small() {
        return modpackLike(3L, 5, 5, 8, 0.0d, 0);
    }

    private static String expand(String id, int depth, Map<String, List<String>> recipes, Map<String, FlowNode> nodes,
                                 List<FlowEdge> edges, Set<String> edgeKeys, Deque<String> path, Random rnd) {
        if (nodes.containsKey(id)) {
            return id;
        }
        List<String> recipe = recipes.get(id);
        if (recipe == null) {
            nodes.put(id, node(id, id.startsWith("cat") ? NodeKind.CATALYST : NodeKind.RAW_MATERIAL, depth));
            return id;
        }
        nodes.put(id, node(id, NodeKind.PRODUCTION, depth));
        path.push(id);
        for (String input : recipe) {
            if (input.equals(CYCLE)) {
                if (path.size() >= 2) {
                    List<String> ancestors = new ArrayList<>(path);
                    ancestors.remove(0);
                    String ancestor = ancestors.get(rnd.nextInt(ancestors.size()));
                    if (edgeKeys.add(ancestor + ">" + id)) {
                        edges.add(edge(ancestor, id, EdgeKind.FEEDBACK_CYCLE));
                    }
                }
                continue;
            }
            if (path.contains(input)) {
                continue;
            }
            String child = expand(input, depth + 1, recipes, nodes, edges, edgeKeys, path, rnd);
            EdgeKind kind = input.startsWith("cat") ? EdgeKind.CATALYST_LINK : EdgeKind.MATERIAL_FLOW;
            if (edgeKeys.add(child + ">" + id)) {
                edges.add(edge(child, id, kind));
            }
        }
        path.pop();
        return id;
    }

    private static String item(int tier, int k) {
        return "t" + tier + "_" + k;
    }

    static FlowNode node(String id, NodeKind kind, int depth) {
        return new FlowNode(id, ResourceKey.item("test:" + id, id), kind, null, depth, false, false,
                BigRational.ONE, BigRational.ZERO, BigRational.ZERO, BigRational.ONE, BigRational.ONE,
                BigRational.ONE, BigInteger.ONE, BigRational.ZERO, BigRational.ZERO, BigRational.ONE,
                BigRational.ONE, null, null, Map.of());
    }

    static FlowEdge edge(String from, String to, EdgeKind kind) {
        return new FlowEdge(from, to, ResourceKey.item("test:" + from, from), BigRational.ONE, kind);
    }
}
