package com.slyph.cloverchat.feature.censor;

import java.text.Normalizer;
import java.util.Arrays;

/** Analysis text with a UTF-16 source interval for every output unit, including expansions. */
final class UnicodeNormalizer {
    private final CensorSettings settings;

    UnicodeNormalizer(CensorSettings settings) {
        this.settings = settings;
    }

    static final class Text {
        final String original;
        String value;
        private int[] from, to;

        Text(String original) {
            this.original = original;
        }

        int start(int pos) { return from == null ? pos : from[pos]; }
        int end(int pos) { return to == null ? pos : to[pos - 1]; }

        void map(int out, int length, int start, int end) {
            if (from == null) {
                if (out == start && length == end - start) return;
                int size = Math.max(original.length(), out + length);
                from = new int[size];
                to = new int[size];
                for (int i = 0; i < out; i++) {
                    from[i] = i;
                    to[i] = i + 1;
                }
            } else if (out + length > from.length) {
                int size = Math.max(out + length, from.length * 2);
                from = Arrays.copyOf(from, size);
                to = Arrays.copyOf(to, size);
            }
            Arrays.fill(from, out, out + length, start);
            Arrays.fill(to, out, out + length, end);
        }
    }

    Text analyze(String source) {
        Text text = new Text(source);
        StringBuilder out = new StringBuilder(source.length());
        for (int i = 0; i < source.length();) {
            int cp = source.codePointAt(i);
            int next = i + Character.charCount(cp);
            if (settings.colors && (cp == '&' || cp == '§')) {
                int skip = formattingLength(source, i);
                if (skip > 0) {
                    i += skip;
                    continue;
                }
            }
            if (settings.invisible && invisible(cp)) {
                i = next;
                continue;
            }
            // Keep canonical composition (including decomposed Cyrillic й and ё).
            int cluster = next;
            if (settings.unicode) {
                while (cluster < source.length() && cluster - i < 32) {
                    int mark = source.codePointAt(cluster);
                    if (!isMark(mark) && !(jamo(cp) && jamo(mark))) break;
                    cluster += Character.charCount(mark);
                }
            }
            int start = out.length();
            if (settings.unicode && (cluster != next || needsNfkc(cp))) {
                String folded = Normalizer.normalize(source.substring(i, cluster), Normalizer.Form.NFKC);
                for (int j = 0; j < folded.length();) {
                    int part = folded.codePointAt(j);
                    if (!settings.invisible || !invisible(part)) append(out, part);
                    j += Character.charCount(part);
                }
            } else {
                append(out, cp);
            }
            text.map(start, out.length() - start, i, cluster);
            i = cluster;
        }
        text.value = out.toString();
        return text;
    }

    private void append(StringBuilder out, int cp) {
        out.appendCodePoint(settings.fold ? Character.toLowerCase(cp) : cp);
    }

    private static boolean needsNfkc(int cp) {
        return cp > 127 && !(cp >= 'А' && cp <= 'я') && cp != 'ё' && cp != 'Ё';
    }

    private static boolean jamo(int cp) {
        return cp >= 0x1100 && cp <= 0x11ff;
    }

    static boolean isMark(int cp) {
        int type = Character.getType(cp);
        return type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }

    private static boolean invisible(int cp) {
        return Character.getType(cp) == Character.FORMAT || cp == 0x034f
                || (cp >= 0xfe00 && cp <= 0xfe0f) || (cp >= 0xe0100 && cp <= 0xe01ef);
    }

    private int formattingLength(String s, int start) {
        if (start + 1 >= s.length()) return 0;
        char code = Character.toLowerCase(s.charAt(start + 1));
        if (code == 'x' && start + 14 <= s.length() && (settings.hex || s.charAt(start) == '§')) {
            for (int j = start + 2; j < start + 14; j += 2) {
                if (s.charAt(j) != s.charAt(start) || !hexDigit(s.charAt(j + 1))) return 0;
            }
            return 14;
        }
        if (settings.hex && s.charAt(start) == '&') {
            int digits = start + (code == '#' ? 2 : 1);
            int pos = digits;
            while (pos < s.length() && pos < digits + 6 && hexDigit(s.charAt(pos))) pos++;
            if (pos == digits + 6) return pos - start;
        }
        return hexDigit(code) || (code >= 'k' && code <= 'o') || code == 'r' ? 2 : 0;
    }

    private static boolean hexDigit(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F';
    }
}
