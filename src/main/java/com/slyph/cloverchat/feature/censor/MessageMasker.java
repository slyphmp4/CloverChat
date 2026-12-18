package com.slyph.cloverchat.feature.censor;

import java.util.Arrays;

/** Analysis intervals are merged in source order before any replacement is emitted. */
final class MessageMasker {
    private final UnicodeNormalizer.Text text;
    private int[] ends;
    private boolean[] allowed;

    MessageMasker(UnicodeNormalizer.Text text) {
        this.text = text;
    }

    void protect(int start, int end) {
        if (allowed == null) allowed = new boolean[text.value.length()];
        Arrays.fill(allowed, start, end, true);
    }

    boolean protectedAt(int start) {
        return allowed != null && allowed[start];
    }

    void match(int start, int end) {
        if (allowed != null) {
            for (int i = start; i < end; i++) if (allowed[i]) return;
        }
        if (ends == null) ends = new int[text.value.length()];
        ends[start] = Math.max(ends[start], end);
    }

    String render() {
        if (ends == null) return text.original;
        StringBuilder out = new StringBuilder(text.original.length());
        int copied = 0;
        for (int i = 0; i < ends.length;) {
            if (ends[i] == 0) {
                i++;
                continue;
            }
            int start = i;
            int end = ends[i++];
            while (i < ends.length && (i < end || text.start(i) < text.end(end))) {
                end = Math.max(end, ends[i++]);
            }
            int left = text.start(start);
            int right = text.end(end);
            out.append(text.original, copied, left);
            appendMask(out, start, end, left, right);
            copied = right;
        }
        return out.append(text.original, copied, text.original.length()).toString();
    }

    private void appendMask(StringBuilder out, int start, int end, int left, int right) {
        int count = 0;
        int firstEnd = left, lastStart = right;
        for (int i = start; i < end;) {
            int cp = text.value.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (Character.isLetterOrDigit(cp) && text.start(i) >= firstEnd
                    && (count == 0 || text.start(i) != lastStart)) {
                if (count++ == 0) firstEnd = text.end(next);
                lastStart = text.start(i);
            }
            i = next;
        }
        if (count <= 2) {
            out.append("*".repeat(Math.max(1, count)));
        } else {
            out.append(text.original, left, firstEnd);
            out.append("*".repeat(count - 2));
            out.append(text.original, lastStart, right);
        }
    }
}
