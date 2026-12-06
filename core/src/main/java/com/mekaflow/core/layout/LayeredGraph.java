package com.mekaflow.core.layout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Proper layered graph: every edge joins adjacent layers, long edges run through one dummy node per layer they
 * cross. Holds the order of the nodes inside each layer and reduces edge crossings between adjacent layers.
 *
 * <p>Nodes {@code 0..realCount-1} are the chart's nodes, the rest are dummies. {@code left[v]} lists the
 * neighbours in the previous layer, {@code right[v]} those in the next one, each with a straightness weight
 * ({@code leftWeight}/{@code rightWeight}) used later by the coordinate assignment.</p>
 */
final class LayeredGraph {

    private static final int MAX_SWEEPS = 24;
    private static final int PATIENCE = 6;
    private static final int TRANSPOSE_PASSES = 6;

    final int realCount;
    final int count;
    final int[] layer;
    final int[][] left;
    final int[][] right;
    final int[][] leftWeight;
    final int[][] rightWeight;
    final int[][] layers;
    final int[] pos;

    private LayeredGraph(int realCount, int[] layer, int[][] left, int[][] right,
                         int[][] leftWeight, int[][] rightWeight, int layerCount) {
        this.realCount = realCount;
        this.count = layer.length;
        this.layer = layer;
        this.left = left;
        this.right = right;
        this.leftWeight = leftWeight;
        this.rightWeight = rightWeight;
        this.layers = new int[layerCount][];
        this.pos = new int[count];
    }

    boolean isDummy(int v) {
        return v >= realCount;
    }

    /** Collects nodes and the chains of consecutive-layer segments before building the graph. */
    static final class Builder {
        private final int realCount;
        private final int layerCount;
        private final List<Integer> layerOf = new ArrayList<>();
        private final List<int[]> segments = new ArrayList<>();
        private final Set<Long> seenSegments = new HashSet<>();
        private final Map<Integer, List<Integer>> trunks = new HashMap<>();

        Builder(int[] realRanks, int layerCount) {
            this.realCount = realRanks.length;
            this.layerCount = layerCount;
            for (int r : realRanks) {
                layerOf.add(r);
            }
        }

        /** Adds a chain of its own from {@code lo} (lower layer) to {@code hi}; returns it, endpoints included. */
        int[] chain(int lo, int hi) {
            int from = layerOf.get(lo);
            int to = layerOf.get(hi);
            int[] chain = new int[to - from + 1];
            chain[0] = lo;
            for (int l = from + 1; l < to; l++) {
                chain[l - from] = dummy(l);
            }
            chain[chain.length - 1] = hi;
            for (int i = 1; i < chain.length; i++) {
                segment(chain[i - 1], chain[i]);
            }
            return chain;
        }

        /**
         * Adds a chain from {@code lo} to {@code hi} that shares its dummies with every other bundled chain leaving
         * {@code lo}: one trunk runs from {@code lo} toward its farthest consumer and each consumer branches off it,
         * instead of one parallel line per consumer.
         */
        int[] bundledChain(int lo, int hi) {
            int from = layerOf.get(lo);
            int to = layerOf.get(hi);
            List<Integer> trunk = trunks.computeIfAbsent(lo, k -> new ArrayList<>());
            while (trunk.size() < to - from - 1) {
                int d = dummy(from + 1 + trunk.size());
                segment(trunk.isEmpty() ? lo : trunk.get(trunk.size() - 1), d);
                trunk.add(d);
            }
            int[] chain = new int[to - from + 1];
            chain[0] = lo;
            for (int i = 1; i < chain.length - 1; i++) {
                chain[i] = trunk.get(i - 1);
            }
            chain[chain.length - 1] = hi;
            segment(chain[chain.length - 2], hi);
            return chain;
        }

        private int dummy(int layer) {
            layerOf.add(layer);
            return layerOf.size() - 1;
        }

        private void segment(int a, int b) {
            long key = ((long) a << 32) | (b & 0xFFFFFFFFL);
            if (!seenSegments.add(key)) {
                return;
            }
            int dummies = (a >= realCount ? 1 : 0) + (b >= realCount ? 1 : 0);
            segments.add(new int[]{a, b, dummies == 2 ? 8 : dummies == 1 ? 2 : 1});
        }

        LayeredGraph build() {
            int n = layerOf.size();
            int[] layer = new int[n];
            for (int v = 0; v < n; v++) {
                layer[v] = layerOf.get(v);
            }
            int[] leftDegree = new int[n];
            int[] rightDegree = new int[n];
            for (int[] s : segments) {
                rightDegree[s[0]]++;
                leftDegree[s[1]]++;
            }
            int[][] left = new int[n][];
            int[][] right = new int[n][];
            int[][] leftWeight = new int[n][];
            int[][] rightWeight = new int[n][];
            for (int v = 0; v < n; v++) {
                left[v] = new int[leftDegree[v]];
                right[v] = new int[rightDegree[v]];
                leftWeight[v] = new int[leftDegree[v]];
                rightWeight[v] = new int[rightDegree[v]];
            }
            int[] lf = new int[n];
            int[] rf = new int[n];
            for (int[] s : segments) {
                right[s[0]][rf[s[0]]] = s[1];
                rightWeight[s[0]][rf[s[0]]++] = s[2];
                left[s[1]][lf[s[1]]] = s[0];
                leftWeight[s[1]][lf[s[1]]++] = s[2];
            }
            return new LayeredGraph(realCount, layer, left, right, leftWeight, rightWeight, layerCount);
        }
    }

    /**
     * Orders every layer: a depth-first walk from {@code root} toward the inputs gives the initial order (sub-trees
     * stay together, inputs in recipe order), then alternating sweeps run while they still lower the crossing count,
     * once sorting by the barycenter and once by the median of the neighbours, each finished with adjacent swaps.
     * The order with the fewest crossings wins (neither heuristic is better on every chart).
     */
    void order(int root) {
        initialOrder(root);
        long bestCrossings = crossings();
        if (bestCrossings == 0) {
            return;
        }
        int[][] initial = snapshot();
        int[][] best = initial;
        for (boolean median : new boolean[]{false, true}) {
            restore(initial);
            long c = improve(median);
            if (c < bestCrossings) {
                bestCrossings = c;
                best = snapshot();
            }
        }
        restore(best);
    }

    /** Sweeps from the current order; leaves the best order found in place and returns its crossing count. */
    private long improve(boolean median) {
        int[][] best = snapshot();
        long bestCrossings = crossings();
        int sinceBest = 0;
        for (int sweep = 0; sweep < MAX_SWEEPS && bestCrossings > 0 && sinceBest < PATIENCE; sweep++) {
            boolean down = sweep % 2 == 0;
            if (down) {
                for (int l = 1; l < layers.length; l++) {
                    reorder(l, left, median);
                }
            } else {
                for (int l = layers.length - 2; l >= 0; l--) {
                    reorder(l, right, median);
                }
            }
            long c = crossings();
            if (c < bestCrossings) {
                bestCrossings = c;
                best = snapshot();
                sinceBest = 0;
            } else {
                sinceBest++;
            }
        }
        restore(best);
        transpose();
        return crossings();
    }

    private void restore(int[][] snapshot) {
        for (int l = 0; l < layers.length; l++) {
            layers[l] = snapshot[l].clone();
            for (int i = 0; i < layers[l].length; i++) {
                pos[layers[l][i]] = i;
            }
        }
    }

    private void initialOrder(int root) {
        List<List<Integer>> lists = new ArrayList<>(layers.length);
        List<List<Integer>> byLayer = new ArrayList<>(layers.length);
        for (int l = 0; l < layers.length; l++) {
            lists.add(new ArrayList<>());
            byLayer.add(new ArrayList<>());
        }
        for (int v = 0; v < count; v++) {
            byLayer.get(layer[v]).add(v);
        }
        boolean[] seen = new boolean[count];
        int[] stack = new int[count + edgeCount() + 1];
        List<Integer> starts = new ArrayList<>();
        if (root >= 0) {
            starts.add(root);
        }
        for (int l = layers.length - 1; l >= 0; l--) {
            starts.addAll(byLayer.get(l));
        }
        for (int start : starts) {
            if (seen[start]) {
                continue;
            }
            int top = 0;
            stack[top++] = start;
            while (top > 0) {
                int v = stack[--top];
                if (seen[v]) {
                    continue;
                }
                seen[v] = true;
                lists.get(layer[v]).add(v);
                int[] in = left[v];
                for (int i = in.length - 1; i >= 0; i--) {
                    if (!seen[in[i]]) {
                        stack[top++] = in[i];
                    }
                }
            }
        }
        for (int l = 0; l < layers.length; l++) {
            List<Integer> list = lists.get(l);
            layers[l] = new int[list.size()];
            for (int i = 0; i < list.size(); i++) {
                layers[l][i] = list.get(i);
                pos[list.get(i)] = i;
            }
        }
    }

    private int edgeCount() {
        int e = 0;
        for (int[] l : left) {
            e += l.length;
        }
        return e;
    }

    /**
     * Sorts layer {@code l} by the mean (or median) position of each node's neighbours in the reference layer.
     * Nodes without such neighbours keep their slot; the others fill the remaining slots in key order.
     */
    private void reorder(int l, int[][] adjacency, boolean median) {
        int[] arr = layers[l];
        int size = arr.length;
        if (size < 2) {
            return;
        }
        Integer[] movable = new Integer[size];
        double[] key = new double[size];
        int movableCount = 0;
        boolean[] fixed = new boolean[size];
        for (int i = 0; i < size; i++) {
            int v = arr[i];
            int[] nb = adjacency[v];
            if (nb.length == 0) {
                fixed[i] = true;
                continue;
            }
            if (median) {
                int[] ps = new int[nb.length];
                for (int j = 0; j < nb.length; j++) {
                    ps[j] = pos[nb[j]];
                }
                Arrays.sort(ps);
                int mid = ps.length / 2;
                key[i] = ps.length % 2 == 1 ? ps[mid] : (ps[mid - 1] + ps[mid]) / 2.0d;
            } else {
                double sum = 0.0d;
                for (int w : nb) {
                    sum += pos[w];
                }
                key[i] = sum / nb.length;
            }
            movable[movableCount++] = i;
        }
        Integer[] sorted = Arrays.copyOf(movable, movableCount);
        Arrays.sort(sorted, (a, b) -> {
            int c = Double.compare(key[a], key[b]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        int next = 0;
        int[] result = new int[size];
        for (int i = 0; i < size; i++) {
            result[i] = fixed[i] ? arr[i] : arr[sorted[next++]];
        }
        layers[l] = result;
        for (int i = 0; i < size; i++) {
            pos[result[i]] = i;
        }
    }

    /** Swaps neighbouring nodes while that lowers the crossings with both adjacent layers. */
    private void transpose() {
        for (int pass = 0; pass < TRANSPOSE_PASSES; pass++) {
            boolean improved = false;
            for (int[] arr : layers) {
                for (int i = 0; i + 1 < arr.length; i++) {
                    int u = arr[i];
                    int v = arr[i + 1];
                    int keep = pairCrossings(u, v);
                    if (keep == 0) {
                        continue;
                    }
                    if (pairCrossings(v, u) < keep) {
                        arr[i] = v;
                        arr[i + 1] = u;
                        pos[v] = i;
                        pos[u] = i + 1;
                        improved = true;
                    }
                }
            }
            if (!improved) {
                return;
            }
        }
    }

    /** Crossings between the edges of {@code a} and {@code b} when {@code a} is placed before {@code b}. */
    private int pairCrossings(int a, int b) {
        int c = 0;
        for (int x : left[a]) {
            for (int y : left[b]) {
                if (pos[x] > pos[y]) {
                    c++;
                }
            }
        }
        for (int x : right[a]) {
            for (int y : right[b]) {
                if (pos[x] > pos[y]) {
                    c++;
                }
            }
        }
        return c;
    }

    /** Total crossings between all adjacent layer pairs (inversion count with a Fenwick tree per pair). */
    long crossings() {
        long total = 0;
        for (int l = 0; l + 1 < layers.length; l++) {
            int[] upper = layers[l];
            int width = layers[l + 1].length;
            long[] tree = new long[width + 1];
            long inserted = 0;
            for (int v : upper) {
                int[] targets = new int[right[v].length];
                for (int i = 0; i < targets.length; i++) {
                    targets[i] = pos[right[v][i]];
                }
                Arrays.sort(targets);
                for (int t : targets) {
                    long notAfter = 0;
                    for (int i = t + 1; i > 0; i -= i & -i) {
                        notAfter += tree[i];
                    }
                    total += inserted - notAfter;
                    for (int i = t + 1; i <= width; i += i & -i) {
                        tree[i]++;
                    }
                    inserted++;
                }
            }
        }
        return total;
    }

    private int[][] snapshot() {
        int[][] copy = new int[layers.length][];
        for (int l = 0; l < layers.length; l++) {
            copy[l] = layers[l].clone();
        }
        return copy;
    }
}
