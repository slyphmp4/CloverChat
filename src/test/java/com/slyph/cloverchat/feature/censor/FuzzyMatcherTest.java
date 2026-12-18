package com.slyph.cloverchat.feature.censor;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.LinkedHashSet;
import java.util.Set;

import org.bukkit.configuration.file.YamlConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FuzzyMatcherTest {
    @Test
    void reusedBandedRowsMatchTheFullDistanceMatrix() {
        int[][] rows = new FuzzyMatcher.Budget().rows;
        Random source = new Random(749);
        for (int i = 0; i < 10_000; i++) {
            int[] first = source.ints(1 + source.nextInt(20), 0, 4).toArray();
            int[] second = source.ints(1 + source.nextInt(20), 0, 4).toArray();
            int distance = reference(first, second);
            for (int limit = 1; limit <= 2; limit++) {
                assertEquals(distance <= limit, FuzzyMatcher.within(first, second, limit, rows));
            }
        }
    }

    @Test
    void collisionBucketsAndPerMessageWorkAreBounded() {
        Set<String> terms = new LinkedHashSet<>();
        for (int cp = 0x410; cp < 0x450; cp++) terms.add("prefix" + (char) cp);
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.fuzzy-matching.max-candidates", 1);
        FuzzyMatcher matcher = new FuzzyMatcher(terms, new CensorSettings(config));
        FuzzyMatcher.Budget budget = new FuzzyMatcher.Budget();
        // All candidate terms share a deletion key. Only one DP call is permitted per token.
        int before = budget.comparisons;
        matcher.matches("prefixz", budget);
        assertEquals(1, before - budget.comparisons);
        for (int i = 0; i < 2048; i++) matcher.matches("prefixz", budget);
        assertTrue(budget.signatures >= -1 && budget.visits >= -1 && budget.comparisons >= -1);
        assertTrue(budget.signatures <= 0 || budget.visits <= 0 || budget.comparisons <= 0);
    }

    private static int reference(int[] a, int[] b) {
        int[][] dp = new int[a.length + 1][b.length + 1];
        for (int i = 0; i <= a.length; i++) dp[i][0] = i;
        for (int j = 0; j <= b.length; j++) dp[0][j] = j;
        for (int i = 1; i <= a.length; i++) {
            for (int j = 1; j <= b.length; j++) {
                int best = 1 + Math.min(dp[i - 1][j], dp[i][j - 1]);
                best = Math.min(best, dp[i - 1][j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1));
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = Math.min(best, dp[i - 2][j - 2] + 1);
                }
                dp[i][j] = best;
            }
        }
        return dp[a.length][b.length];
    }
}
