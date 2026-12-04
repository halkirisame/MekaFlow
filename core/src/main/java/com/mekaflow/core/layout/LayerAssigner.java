package com.mekaflow.core.layout;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Layer assignment by the network simplex method (Gansner, Koutsofios, North and Vo, "A Technique for Drawing
 * Directed Graphs", 1993): minimizes the sum of {@code weight * (rank(head) - rank(tail))} subject to
 * {@code rank(head) - rank(tail) >= 1} on every edge, so each node sits as close to all of its neighbours as the
 * flow direction allows instead of being pushed against the sources (longest path) or the sinks.
 *
 * <p>Nodes whose incoming and outgoing weights are equal can move within their slack without changing the total;
 * they are then moved to the least crowded layer in that range ("balancing").</p>
 */
final class LayerAssigner {

    private LayerAssigner() {
    }

    /**
     * @param n       node count
     * @param tails   edge tails; together with {@code heads} the edges must be acyclic and free of self loops
     * @param heads   edge heads
     * @param weights edge weights, positive
     * @return the rank of every node; each weakly connected component spans from rank 0 or later up to the highest
     * rank of the whole graph, so sinks of every component line up on the same last layer
     */
    static int[] assign(int n, int[] tails, int[] heads, int[] weights) {
        Graph g = Graph.merged(n, tails, heads, weights);
        int[] rank = longestPath(g);

        int[] component = components(g);
        int componentCount = 0;
        for (int c : component) {
            componentCount = Math.max(componentCount, c + 1);
        }
        List<List<Integer>> nodesOf = new ArrayList<>(componentCount);
        List<List<Integer>> edgesOf = new ArrayList<>(componentCount);
        for (int c = 0; c < componentCount; c++) {
            nodesOf.add(new ArrayList<>());
            edgesOf.add(new ArrayList<>());
        }
        for (int v = 0; v < n; v++) {
            nodesOf.get(component[v]).add(v);
        }
        for (int e = 0; e < g.m; e++) {
            edgesOf.get(component[g.tail[e]]).add(e);
        }

        NetworkSimplex simplex = new NetworkSimplex(g, rank);
        int globalMax = 0;
        for (int c = 0; c < componentCount; c++) {
            int[] nodes = toArray(nodesOf.get(c));
            int[] edges = toArray(edgesOf.get(c));
            if (edges.length > 0) {
                simplex.solve(nodes, edges);
            }
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int v : nodes) {
                min = Math.min(min, rank[v]);
                max = Math.max(max, rank[v]);
            }
            for (int v : nodes) {
                rank[v] -= min;
            }
            globalMax = Math.max(globalMax, max - min);
        }
        for (int c = 0; c < componentCount; c++) {
            int max = 0;
            for (int v : nodesOf.get(c)) {
                max = Math.max(max, rank[v]);
            }
            int shift = globalMax - max;
            for (int v : nodesOf.get(c)) {
                rank[v] += shift;
            }
        }
        balance(g, rank, globalMax);
        return rank;
    }

    /** Ranks from the sources: every node one past its highest predecessor (a feasible start). */
    private static int[] longestPath(Graph g) {
        int[] rank = new int[g.n];
        int[] inDegree = new int[g.n];
        for (int e = 0; e < g.m; e++) {
            inDegree[g.head[e]]++;
        }
        Deque<Integer> queue = new ArrayDeque<>();
        for (int v = 0; v < g.n; v++) {
            if (inDegree[v] == 0) {
                queue.add(v);
            }
        }
        int processed = 0;
        while (!queue.isEmpty()) {
            int u = queue.poll();
            processed++;
            for (int e : g.incident[u]) {
                if (g.tail[e] != u) {
                    continue;
                }
                int v = g.head[e];
                rank[v] = Math.max(rank[v], rank[u] + 1);
                if (--inDegree[v] == 0) {
                    queue.add(v);
                }
            }
        }
        if (processed != g.n) {
            throw new IllegalArgumentException("layer assignment needs an acyclic graph");
        }
        return rank;
    }

    private static int[] components(Graph g) {
        int[] parent = new int[g.n];
        for (int v = 0; v < g.n; v++) {
            parent[v] = v;
        }
        for (int e = 0; e < g.m; e++) {
            int a = find(parent, g.tail[e]);
            int b = find(parent, g.head[e]);
            if (a != b) {
                parent[Math.max(a, b)] = Math.min(a, b);
            }
        }
        int[] component = new int[g.n];
        Map<Integer, Integer> ids = new HashMap<>();
        for (int v = 0; v < g.n; v++) {
            component[v] = ids.computeIfAbsent(find(parent, v), k -> ids.size());
        }
        return component;
    }

    private static int find(int[] parent, int v) {
        while (parent[v] != v) {
            parent[v] = parent[parent[v]];
            v = parent[v];
        }
        return v;
    }

    private static void balance(Graph g, int[] rank, int maxRank) {
        int[] count = new int[maxRank + 1];
        for (int r : rank) {
            count[r]++;
        }
        for (int v = 0; v < g.n; v++) {
            if (g.incident[v].length == 0) {
                continue;
            }
            int inWeight = 0;
            int outWeight = 0;
            int lo = 0;
            int hi = maxRank;
            for (int e : g.incident[v]) {
                if (g.head[e] == v) {
                    inWeight += g.weight[e];
                    lo = Math.max(lo, rank[g.tail[e]] + 1);
                } else {
                    outWeight += g.weight[e];
                    hi = Math.min(hi, rank[g.head[e]] - 1);
                }
            }
            if (inWeight != outWeight) {
                continue;
            }
            int best = rank[v];
            for (int r = lo; r <= hi; r++) {
                if (count[r] < count[best]) {
                    best = r;
                }
            }
            if (best != rank[v]) {
                count[rank[v]]--;
                count[best]++;
                rank[v] = best;
            }
        }
    }

    private static int[] toArray(List<Integer> list) {
        int[] out = new int[list.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = list.get(i);
        }
        return out;
    }

    /** Directed graph with parallel edges merged (weights summed) and per-node incident edge lists. */
    private static final class Graph {
        final int n;
        final int m;
        final int[] tail;
        final int[] head;
        final int[] weight;
        final int[][] incident;

        private Graph(int n, int[] tail, int[] head, int[] weight) {
            this.n = n;
            this.m = tail.length;
            this.tail = tail;
            this.head = head;
            this.weight = weight;
            int[] degree = new int[n];
            for (int e = 0; e < m; e++) {
                degree[tail[e]]++;
                degree[head[e]]++;
            }
            incident = new int[n][];
            for (int v = 0; v < n; v++) {
                incident[v] = new int[degree[v]];
            }
            int[] fill = new int[n];
            for (int e = 0; e < m; e++) {
                incident[tail[e]][fill[tail[e]]++] = e;
                incident[head[e]][fill[head[e]]++] = e;
            }
        }

        static Graph merged(int n, int[] tails, int[] heads, int[] weights) {
            Map<Long, Integer> byPair = new HashMap<>();
            List<int[]> merged = new ArrayList<>();
            for (int i = 0; i < tails.length; i++) {
                if (tails[i] == heads[i]) {
                    throw new IllegalArgumentException("self loop in layer assignment");
                }
                long key = (long) tails[i] * n + heads[i];
                Integer existing = byPair.get(key);
                if (existing == null) {
                    byPair.put(key, merged.size());
                    merged.add(new int[]{tails[i], heads[i], weights[i]});
                } else {
                    merged.get(existing)[2] += weights[i];
                }
            }
            int[] t = new int[merged.size()];
            int[] h = new int[merged.size()];
            int[] w = new int[merged.size()];
            for (int e = 0; e < merged.size(); e++) {
                t[e] = merged.get(e)[0];
                h[e] = merged.get(e)[1];
                w[e] = merged.get(e)[2];
            }
            return new Graph(n, t, h, w);
        }
    }

    /** Network simplex on one weakly connected component; works on the shared rank array in place. */
    private static final class NetworkSimplex {
        private final Graph g;
        private final int[] rank;
        private final boolean[] inTree;
        private final boolean[] treeEdge;
        private final int[] parent;
        private final int[] parentEdge;
        private final int[] low;
        private final int[] lim;
        private final int[] cut;
        private final int[] cursor;

        NetworkSimplex(Graph g, int[] rank) {
            this.g = g;
            this.rank = rank;
            this.inTree = new boolean[g.n];
            this.treeEdge = new boolean[g.m];
            this.parent = new int[g.n];
            this.parentEdge = new int[g.n];
            this.low = new int[g.n];
            this.lim = new int[g.n];
            this.cut = new int[g.m];
            this.cursor = new int[g.n];
        }

        void solve(int[] nodes, int[] edges) {
            int root = nodes[0];
            feasibleTree(nodes, edges, root);
            int[] postorder = new int[nodes.length];
            parent[root] = -1;
            parentEdge[root] = -1;
            number(root, 1, postorder);
            cutValues(postorder);
            int limit = 200 + 20 * nodes.length;
            int scan = 0;
            for (int iteration = 0; iteration < limit; iteration++) {
                int leave = -1;
                for (int i = 0; i < edges.length; i++) {
                    int e = edges[(scan + i) % edges.length];
                    if (treeEdge[e] && cut[e] < 0) {
                        leave = e;
                        scan = (scan + i + 1) % edges.length;
                        break;
                    }
                }
                if (leave < 0) {
                    return;
                }
                int enter = enterEdge(leave, edges);
                if (enter < 0) {
                    return;
                }
                exchange(leave, enter, postorder);
            }
        }

        /**
         * Replaces tree edge {@code e} by {@code f} with local updates (as in Graphviz's network simplex): shift the
         * subtree cut off by {@code e} so {@code f} becomes tight, adjust the cut values on the tree paths from the
         * ends of {@code f} up to their common ancestor, and renumber only that ancestor's subtree.
         */
        private void exchange(int e, int f, int[] scratch) {
            int delta = slack(f);
            if (delta > 0) {
                int child = lim[g.tail[e]] < lim[g.head[e]] ? g.tail[e] : g.head[e];
                shiftSubtree(child, e, child == g.tail[e] ? -delta : delta, scratch);
            }
            int value = cut[e];
            int lca = treeUpdate(g.tail[f], g.head[f], value, true);
            treeUpdate(g.head[f], g.tail[f], value, false);
            cut[f] = -value;
            cut[e] = 0;
            treeEdge[e] = false;
            treeEdge[f] = true;
            number(lca, low[lca], scratch);
        }

        /** Adds {@code delta} to the rank of every node on {@code child}'s side of tree edge {@code cutEdge}. */
        private void shiftSubtree(int child, int cutEdge, int delta, int[] stack) {
            int top = 0;
            stack[top++] = child;
            rank[child] += delta;
            while (top > 0) {
                int v = stack[--top];
                for (int e : g.incident[v]) {
                    if (!treeEdge[e] || e == cutEdge || e == parentEdge[v]) {
                        continue;
                    }
                    int w = g.tail[e] == v ? g.head[e] : g.tail[e];
                    rank[w] += delta;
                    stack[top++] = w;
                }
            }
        }

        private int treeUpdate(int v, int w, int value, boolean dir) {
            while (!(low[v] <= lim[w] && lim[w] <= lim[v])) {
                int pe = parentEdge[v];
                boolean d = v == g.tail[pe] == dir;
                cut[pe] += d ? value : -value;
                v = lim[g.tail[pe]] > lim[g.head[pe]] ? g.tail[pe] : g.head[pe];
            }
            return v;
        }

        private int slack(int e) {
            return rank[g.head[e]] - rank[g.tail[e]] - 1;
        }

        private void feasibleTree(int[] nodes, int[] edges, int root) {
            inTree[root] = true;
            int size = 1;
            while (true) {
                size += growTight(nodes);
                if (size >= nodes.length) {
                    return;
                }
                int best = -1;
                int bestSlack = Integer.MAX_VALUE;
                for (int e : edges) {
                    if (inTree[g.tail[e]] != inTree[g.head[e]]) {
                        int s = slack(e);
                        if (s < bestSlack) {
                            bestSlack = s;
                            best = e;
                        }
                    }
                }
                int delta = inTree[g.tail[best]] ? bestSlack : -bestSlack;
                for (int v : nodes) {
                    if (inTree[v]) {
                        rank[v] += delta;
                    }
                }
            }
        }

        /** Adds every node reachable from the tree over tight edges; returns how many were added. */
        private int growTight(int[] nodes) {
            Deque<Integer> stack = new ArrayDeque<>();
            for (int v : nodes) {
                if (inTree[v]) {
                    stack.push(v);
                }
            }
            int added = 0;
            while (!stack.isEmpty()) {
                int x = stack.pop();
                for (int e : g.incident[x]) {
                    int y = g.tail[e] == x ? g.head[e] : g.tail[e];
                    if (!inTree[y] && slack(e) == 0) {
                        inTree[y] = true;
                        treeEdge[e] = true;
                        added++;
                        stack.push(y);
                    }
                }
            }
            return added;
        }

        /**
         * Post-order numbering of the subtree of {@code start} (its parent stays), lims counting from
         * {@code startLow}: low/lim bound each subtree and the parents are recorded. Writes the post-order into
         * {@code postorder}.
         */
        private void number(int start, int startLow, int[] postorder) {
            int[] stack = new int[postorder.length];
            int top = 0;
            int nextLim = startLow;
            int written = 0;
            stack[top++] = start;
            low[start] = nextLim;
            cursor[start] = 0;
            while (top > 0) {
                int v = stack[top - 1];
                int[] inc = g.incident[v];
                boolean descended = false;
                while (cursor[v] < inc.length) {
                    int e = inc[cursor[v]++];
                    if (!treeEdge[e] || e == parentEdge[v]) {
                        continue;
                    }
                    int w = g.tail[e] == v ? g.head[e] : g.tail[e];
                    parent[w] = v;
                    parentEdge[w] = e;
                    low[w] = nextLim;
                    cursor[w] = 0;
                    stack[top++] = w;
                    descended = true;
                    break;
                }
                if (!descended) {
                    lim[v] = nextLim++;
                    postorder[written++] = v;
                    top--;
                }
            }
        }

        private void cutValues(int[] postorder) {
            for (int i = 0; i < postorder.length - 1; i++) {
                int child = postorder[i];
                int te = parentEdge[child];
                int par = parent[child];
                boolean childIsTail = g.tail[te] == child;
                int value = g.weight[te];
                for (int e : g.incident[child]) {
                    if (e == te) {
                        continue;
                    }
                    boolean isOut = g.tail[e] == child;
                    int other = isOut ? g.head[e] : g.tail[e];
                    if (other == par) {
                        continue;
                    }
                    boolean pointsToHead = isOut == childIsTail;
                    value += pointsToHead ? g.weight[e] : -g.weight[e];
                    if (treeEdge[e]) {
                        value += pointsToHead ? -cut[e] : cut[e];
                    }
                }
                cut[te] = value;
            }
        }

        private int enterEdge(int leave, int[] edges) {
            int v = g.tail[leave];
            int w = g.head[leave];
            int tailSide = v;
            boolean flip = false;
            if (lim[v] > lim[w]) {
                tailSide = w;
                flip = true;
            }
            int best = -1;
            int bestSlack = Integer.MAX_VALUE;
            for (int e : edges) {
                if (treeEdge[e]) {
                    continue;
                }
                if (flip == isDescendant(g.tail[e], tailSide) && flip != isDescendant(g.head[e], tailSide)) {
                    int s = slack(e);
                    if (s < bestSlack) {
                        bestSlack = s;
                        best = e;
                    }
                }
            }
            return best;
        }

        private boolean isDescendant(int v, int subtreeRoot) {
            return low[subtreeRoot] <= lim[v] && lim[v] <= lim[subtreeRoot];
        }
    }
}
