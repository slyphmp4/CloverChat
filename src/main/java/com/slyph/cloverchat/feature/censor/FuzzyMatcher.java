package com.slyph.cloverchat.feature.censor;

import java.util.Arrays;
import java.util.Set;

/**
 * Delete signatures narrow the search before banded optimal string alignment.
 * The low 16 bits identify an entry. Hash collisions only add candidates,
 * never matches. Indexes are sorted primitive arrays owned by one snapshot.
 */
final class FuzzyMatcher {
    static final int MAX_LENGTH = 24;
    private static final long MASK = ~0xffffL;
    private final int[][] words;
    private final long[] signatures;
    private final CensorSettings settings;

    static final class Budget {
        int signatures = 1536;
        int comparisons = 256;
        int visits = 2048;
        final int[] seen = new int[64];
        final int[][] rows = new int[3][MAX_LENGTH + 1];
    }

    FuzzyMatcher(Set<String> entries, CensorSettings settings) {
        this.settings = settings;
        words = entries.stream().filter(s -> s.length() >= settings.minimumLength && s.length() <= MAX_LENGTH * 2)
                .map(s -> s.codePoints().toArray())
                .filter(w -> w.length >= settings.minimumLength && w.length <= MAX_LENGTH)
                .toArray(int[][]::new);
        int size = 0;
        for (int[] w : words) {
            size += 1 + w.length;
            if (twoEdits(w.length)) size += w.length * (w.length - 1) / 2;
        }
        signatures = new long[size];
        int next = 0;
        for (int id = 0; id < words.length; id++) {
            int[] w = words[id];
            signatures[next++] = key(w, -1, -1) | id;
            for (int i = 0; i < w.length; i++) {
                signatures[next++] = key(w, i, -1) | id;
                if (twoEdits(w.length)) {
                    for (int j = i + 1; j < w.length; j++) signatures[next++] = key(w, i, j) | id;
                }
            }
        }
        Arrays.sort(signatures);
    }

    private boolean twoEdits(int length) {
        return settings.distance == 2 && length >= settings.twoEditsFrom;
    }

    private static long key(int[] w, int first, int second) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < w.length; i++) {
            if (i != first && i != second) h = (h ^ w[i]) * 0x100000001b3L;
        }
        return (h ^ (h << 32)) & MASK;
    }

    boolean matches(String input, Budget budget) {
        if (input.length() < settings.minimumLength || input.length() > MAX_LENGTH * 2
                || budget.comparisons <= 0 || budget.signatures <= 0 || budget.visits <= 0) return false;
        int[] token = input.codePoints().toArray();
        if (token.length < settings.minimumLength || token.length > MAX_LENGTH) return false;
        int count = 0;
        // First probe unchanged and one-deletion keys. Two-deletion probes are opt-in.
        for (int round = 1; round <= (twoEdits(token.length) ? 2 : 1); round++) {
            for (int i = round == 1 ? -1 : 0; i < token.length; i++) {
                for (int j = round == 1 ? -1 : i + 1; j < (round == 1 ? 0 : token.length); j++) {
                    if (budget.signatures-- <= 0) return false;
                    long key = key(token, i, j);
                    int pos = lowerBound(key);
                    while (pos < signatures.length && (signatures[pos] & MASK) == key) {
                        if (budget.visits-- <= 0) return false;
                        int index = (int) (signatures[pos++] & 0xffffL);
                        int[] other = words[index];
                        int threshold = twoEdits(Math.min(token.length, other.length)) ? 2 : 1;
                        if (Math.abs(token.length - other.length) > threshold) continue;
                        int k = 0;
                        while (k < count && budget.seen[k] != index) k++;
                        if (k < count) continue;
                        if (count == settings.candidates || budget.comparisons-- <= 0) return false;
                        budget.seen[count++] = index;
                        if (within(token, other, threshold, budget.rows)) return true;
                    }
                }
            }
        }
        return false;
    }

    private int lowerBound(long key) {
        int lo = 0, hi = signatures.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (signatures[mid] < key) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    static boolean within(int[] a, int[] b, int limit, int[][] rows) {
        if (Math.abs(a.length - b.length) > limit) return false;
        for (int j = 0; j <= b.length; j++) rows[0][j] = j;
        for (int i = 1; i <= a.length; i++) {
            int[] prev = rows[(i - 1) % 3], curr = rows[i % 3];
            int lo = Math.max(1, i - limit), hi = Math.min(b.length, i + limit);
            curr[0] = i;
            if (lo > 1) curr[lo - 1] = limit + 1;
            if (hi < b.length) curr[hi + 1] = limit + 1;
            int best = curr[0];
            for (int j = lo; j <= hi; j++) {
                int sub = prev[j - 1] + (a[i - 1] == b[j - 1] ? 0 : 1);
                int value = Math.min(sub, 1 + Math.min(prev[j], curr[j - 1]));
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = Math.min(value, rows[(i - 2) % 3][j - 2] + 1);
                }
                best = Math.min(best, value);
                curr[j] = value;
            }
            if (best > limit) return false;
        }
        return rows[a.length % 3][b.length] <= limit;
    }
}
