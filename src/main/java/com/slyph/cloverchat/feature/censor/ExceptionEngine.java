package com.slyph.cloverchat.feature.censor;

import java.util.HashSet;
import java.util.Set;

/** Unqualified entries protect complete original tokens or phrases. */
final class ExceptionEngine {
    final DictionaryIndex allowed = new DictionaryIndex();
    final Set<String> morphology = new HashSet<>();
    final Set<String> transliteration = new HashSet<>();
    final Set<String> fuzzy = new HashSet<>();

    void add(String line, UnicodeNormalizer normalizer) {
        Set<String> scope = null;
        int colon = line.indexOf(':');
        if (colon > 0) {
            switch (line.substring(0, colon)) {
                case "morph": scope = morphology; break;
                case "translit": scope = transliteration; break;
                case "fuzzy": scope = fuzzy; break;
                default: break;
            }
        }
        String term = normalizer.analyze(scope == null ? line : line.substring(colon + 1).strip()).value;
        if (scope == null) {
            allowed.add(term);
        } else {
            if (term.isEmpty() || !term.codePoints().allMatch(DictionaryIndex::letter)
                    || term.codePointCount(0, term.length()) > DictionaryIndex.MAX_TERM) {
                throw new IllegalArgumentException("Expected a single word after an exception prefix");
            }
            scope.add(term);
        }
    }
}
