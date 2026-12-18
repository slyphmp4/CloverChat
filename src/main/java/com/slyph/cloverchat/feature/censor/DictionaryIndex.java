package com.slyph.cloverchat.feature.censor;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

/** Whole tokens use a hash index, literal phrases a bounded prefix tree. */
final class DictionaryIndex {
    static final int MAX_ENTRIES = 12_000;
    static final int MAX_TERM = 64;
    private static final int MAX_PHRASE_UNITS = 32_768;
    final Set<String> words = new HashSet<>();
    private final Node root = new Node();
    private int phrases;
    private int phraseUnits;

    private static final class Node {
        final Map<Character, Node> next = new HashMap<>();
        boolean terminal;
    }

    static boolean letter(int cp) {
        return Character.isLetterOrDigit(cp) || UnicodeNormalizer.isMark(cp);
    }

    static boolean boundary(int cp) {
        return cp != '_' && !letter(cp);
    }

    int size() {
        return words.size() + phrases;
    }

    void add(String word) {
        if (word.isEmpty() || word.codePointCount(0, word.length()) > MAX_TERM) {
            throw new IllegalArgumentException("Expected 1 to 64 visible code points");
        }
        if (word.codePoints().allMatch(DictionaryIndex::letter)) {
            words.add(word);
        } else {
            Node n = root;
            for (int i = 0; i < word.length(); i++) {
                char ch = word.charAt(i);
                Node child = n.next.get(ch);
                if (child == null) {
                    if (++phraseUnits > MAX_PHRASE_UNITS) throw new IllegalArgumentException("Phrase index is too large");
                    child = new Node();
                    n.next.put(ch, child);
                }
                n = child;
            }
            if (!n.terminal) phrases++;
            n.terminal = true;
        }
        if (size() > MAX_ENTRIES) throw new IllegalArgumentException("More than 12000 distinct dictionary entries");
    }

    void findPhrases(String text, BiConsumer<Integer, Integer> onMatch) {
        if (phrases == 0) return;
        for (int start = 0; start < text.length(); start += Character.charCount(text.codePointAt(start))) {
            if (start > 0 && !boundary(text.codePointBefore(start))) continue;
            Node node = root;
            for (int pos = start; pos < text.length();) {
                node = node.next.get(text.charAt(pos++));
                if (node == null) break;
                if (node.terminal && (pos == text.length() || boundary(text.codePointAt(pos)))) {
                    onMatch.accept(start, pos);
                }
            }
        }
    }
}
