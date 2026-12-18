package com.slyph.cloverchat.feature.censor;

import java.util.ArrayList;
import java.util.List;

/** Immutable after construction. A reader retains one snapshot for the entire message. */
final class CensorEngine {
    // Includes the longest vanilla command. Never allocate indexes for arbitrary plugin payloads.
    static final int MAX_INPUT = 32_767;
    private static final int MAX_PARTS = 16;
    private static final int MAX_JOIN_PROBES = 384;
    private final CensorSettings settings;
    private final UnicodeNormalizer normalizer;
    private final DictionaryIndex index = new DictionaryIndex();
    private final ExceptionEngine exceptions = new ExceptionEngine();
    private final Morphology morphology;
    private final FuzzyMatcher fuzzy;
    private final boolean uniformWords;

    CensorEngine(CensorSettings settings, Iterable<String> entries, Iterable<String> whitelist) {
        this.settings = settings;
        normalizer = new UnicodeNormalizer(settings);
        if (settings.enabled && settings.dictionaries) {
            for (String line : entries) {
                if (!line.isBlank()) index.add(normalizer.analyze(line.strip()).value);
            }
            if (settings.exceptions) {
                for (String line : whitelist) if (!line.isBlank()) exceptions.add(line.strip(), normalizer);
            }
        }
        morphology = settings.morphology && !index.words.isEmpty() ? new Morphology(index.words) : null;
        uniformWords = index.words.stream().anyMatch(word -> word.chars().allMatch(c -> c == word.charAt(0)));
        fuzzy = settings.fuzzy && !index.words.isEmpty() ? new FuzzyMatcher(index.words, settings) : null;
    }

    int size() {
        return index.size();
    }

    String censor(String original) {
        if (original == null) return "";
        if (!settings.masking || index.size() == 0 || original.isEmpty() || original.length() > MAX_INPUT) return original;
        UnicodeNormalizer.Text text = normalizer.analyze(original);
        String value = text.value;
        MessageMasker masker = new MessageMasker(text);
        List<Token> tokens = tokenize(value, masker);
        exceptions.allowed.findPhrases(value, masker::protect);
        index.findPhrases(value, masker::match);
        FuzzyMatcher.Budget budget = null;
        int joins = MAX_JOIN_PROBES;
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            if (masker.protectedAt(token.start) || token.word == null
                    || token.start > 0 && value.charAt(token.start - 1) == '_') continue;
            if (token.end == value.length() || value.charAt(token.end) != '_') {
                boolean match = matches(token.word);
                if (!match && fuzzy != null && token.word.length() >= settings.minimumLength
                        && !exceptions.fuzzy.contains(token.word) && !exceptions.morphology.contains(token.word)) {
                    if (budget == null) budget = new FuzzyMatcher.Budget();
                    match = fuzzy.matches(token.word, budget);
                }
                if (match) {
                    masker.match(token.start, token.end);
                    continue;
                }
            }
            if (!settings.separators || joins <= 0 || i + 1 == tokens.size()) continue;
            StringBuilder joined = null;
            boolean hasShortPart = token.word.length() <= 2;
            boolean punctuation = false;
            boolean uniform = !uniformWords && token.word.length() == 1;
            for (int k = i + 1; k < tokens.size() && k < i + MAX_PARTS && joins > 0; k++) {
                Token next = tokens.get(k);
                if (next.word == null || masker.protectedAt(next.start)) break;
                int gap = gap(value, tokens.get(k - 1).end, next.start);
                if (gap < 0) break;
                punctuation |= gap > 0;
                hasShortPart |= next.word.length() <= 2;
                if (!punctuation && !hasShortPart) {
                    // A clean split such as "пиз дец" needs a literal dictionary hit.
                    // Avoid expanding two ordinary words into a family of near matches.
                    if (k == i + 1 && (next.end == value.length() || value.charAt(next.end) != '_')) {
                        String literal = token.word + next.word;
                        joins--;
                        if (index.words.contains(literal) && !exceptions.allowed.words.contains(literal)) {
                            masker.match(token.start, next.end);
                        }
                    }
                    break;
                }
                if (joined == null) joined = new StringBuilder(token.word);
                joined.append(next.word);
                if (joined.length() > DictionaryIndex.MAX_TERM) break;
                // A stream of identical one-letter fragments cannot match a non-uniform term.
                uniform &= token.word.equals(next.word);
                if (uniform || joined.length() < 3 || next.end < value.length() && value.charAt(next.end) == '_') continue;
                joins--;
                // Combining segmentation with fuzzy matching would join unrelated chat words.
                String candidate = joined.toString();
                if (!exceptions.allowed.words.contains(candidate) && matches(candidate)) {
                    masker.match(token.start, next.end);
                }
            }
        }
        return masker.render();
    }

    private List<Token> tokenize(String value, MessageMasker masker) {
        List<Token> tokens = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= value.length();) {
            int cp = i == value.length() ? -1 : value.codePointAt(i);
            if (cp >= 0 && DictionaryIndex.letter(cp)) {
                if (start < 0) start = i;
            } else if (start >= 0) {
                String word = value.substring(start, i);
                if (word.length() > 2 * DictionaryIndex.MAX_TERM) {
                    // A long run can still hide a short term. Collapse once in linear time.
                    if (settings.repeats) word = Transliteration.limitRuns(word, 1);
                    if (word.length() > 2 * DictionaryIndex.MAX_TERM) word = null;
                }
                if (word != null && exceptions.allowed.words.contains(word)) masker.protect(start, i);
                tokens.add(new Token(start, i, word));
                start = -1;
            }
            i += Character.charCount(cp);
        }
        return tokens;
    }

    private static final class Token {
        final int start, end;
        final String word;

        Token(int start, int end, String word) {
            this.start = start;
            this.end = end;
            this.word = word;
        }
    }

    // Negative blocks a join, zero means whitespace, positive means punctuation.
    private static int gap(String text, int from, int to) {
        if (to - from > 8) return -1;
        int result = 0;
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            if (Character.getType(c) == Character.FORMAT || c == '\n' || c == '\r' || c == '@' || c == ':' || c == '/') return -1;
            if (!Character.isWhitespace(c)) result = 1;
        }
        return result;
    }

    private boolean matches(String word) {
        if (direct(word)) return true;
        if (settings.repeats) {
            String single = Transliteration.limitRuns(word, 1);
            if (single != word) {
                if (direct(single)) return true;
                String doubled = Transliteration.limitRuns(word, 2);
                if (doubled != word && direct(doubled)) return true;
            }
        }
        return false;
    }

    private boolean direct(String word) {
        if (literalOrForm(word)) return true;
        if (word.length() < 2 || !Transliteration.hasLatin(word)) return false;
        boolean mixed = Transliteration.hasRussian(word);
        if (settings.visual && (mixed || word.length() >= 4)) {
            String ru = Transliteration.visual(word, true);
            if (ru != word && !Transliteration.hasLatin(ru) && literalOrForm(ru)) return true;
            if (mixed) {
                String latin = Transliteration.visual(word, false);
                if (literalOrForm(latin)) return true;
                if (latin != word && settings.transliteration && word.length() >= 3
                        && !exceptions.transliteration.contains(word) && phonetic(latin)) return true;
            }
        }
        if (!settings.transliteration || word.length() < 3 || exceptions.transliteration.contains(word)) return false;
        return phonetic(word);
    }

    private boolean phonetic(String word) {
        String russian = Transliteration.russian(word);
        if (literalOrForm(russian)) return true;
        return (russian.endsWith("т") || russian.endsWith("д") || russian.endsWith("ч"))
                && literalOrForm(russian + "ь");
    }

    private boolean literalOrForm(String word) {
        if (exceptions.allowed.words.contains(word)) return false;
        return index.words.contains(word) || morphology != null
                && !exceptions.morphology.contains(word) && morphology.contains(word);
    }
}
