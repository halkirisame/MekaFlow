package com.mekaflow.core.layout;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LayerAssignerTest {

    @Test
    void sourcePullsUpToItsOnlyConsumer() {
        // chain 0 -> 1 -> 2 -> 3 -> 4 and a source 5 -> 4: longest path puts 5 at rank 0 (span 4), the optimum at 3
        int[] tails = {0, 1, 2, 3, 5};
        int[] heads = {1, 2, 3, 4, 4};
        int[] rank = LayerAssigner.assign(6, tails, heads, new int[]{1, 1, 1, 1, 1});
        assertEquals(1, rank[4] - rank[5]);
        assertEquals(5, totalSpan(rank, tails, heads, new int[]{1, 1, 1, 1, 1}));
    }

    @Test
    void heavierEdgesWinOverLighterOnes() {
        // chain 0 -> 1 -> 2 -> 3 -> 4, branch 5 -> 6 -> 4, and 0 also feeds 5. With equal weights the branch may
        // sit anywhere between; with the branch edges weighing 8 and 0 -> 5 weighing 1 it sits next to 4.
        int[] tails = {0, 1, 2, 3, 5, 6, 0};
        int[] heads = {1, 2, 3, 4, 6, 4, 5};
        int[] rank = LayerAssigner.assign(7, tails, heads, new int[]{8, 8, 8, 8, 8, 8, 1});
        assertEquals(rank[4] - 1, rank[6]);
        assertEquals(rank[4] - 2, rank[5]);
        assertEquals(2, rank[5] - rank[0]);
    }

    @Test
    void separateComponentsEndOnTheSameLastLayer() {
        int[] tails = {0, 1, 3};
        int[] heads = {1, 2, 4};
        int[] rank = LayerAssigner.assign(6, tails, heads, new int[]{1, 1, 1});
        assertEquals(2, rank[2]);
        assertEquals(2, rank[4]);
        assertEquals(1, rank[3]);
        assertEquals(2, rank[5], "isolated node");
    }

    @Test
    void randomDagsGetFeasibleRanksNoWorseThanLongestPath() {
        Random rnd = new Random(1L);
        for (int trial = 0; trial < 40; trial++) {
            int n = 20 + rnd.nextInt(60);
            int m = n + rnd.nextInt(3 * n);
            int[] tails = new int[m];
            int[] heads = new int[m];
            int[] weights = new int[m];
            for (int e = 0; e < m; e++) {
                int a = rnd.nextInt(n - 1);
                tails[e] = a;
                heads[e] = a + 1 + rnd.nextInt(n - 1 - a);
                weights[e] = 1 + rnd.nextInt(8);
            }
            int[] rank = LayerAssigner.assign(n, tails, heads, weights);
            for (int e = 0; e < m; e++) {
                assertTrue(rank[heads[e]] - rank[tails[e]] >= 1, "edge " + e + " is not feasible");
            }
            assertTrue(totalSpan(rank, tails, heads, weights) <= totalSpan(longestPath(n, tails, heads), tails, heads, weights));
        }
    }

    private static int[] longestPath(int n, int[] tails, int[] heads) {
        // tails < heads in these graphs, so index order is a topological order
        int[] rank = new int[n];
        for (int v = 0; v < n; v++) {
            for (int e = 0; e < tails.length; e++) {
                if (heads[e] == v) {
                    rank[v] = Math.max(rank[v], rank[tails[e]] + 1);
                }
            }
        }
        return rank;
    }

    private static long totalSpan(int[] rank, int[] tails, int[] heads, int[] weights) {
        long total = 0;
        for (int e = 0; e < tails.length; e++) {
            total += (long) weights[e] * (rank[heads[e]] - rank[tails[e]]);
        }
        return total;
    }
}
