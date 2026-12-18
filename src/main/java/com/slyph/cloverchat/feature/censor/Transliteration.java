package com.slyph.cloverchat.feature.censor;

/** Fixed passes only. Never enumerate combinations of ambiguous letters. */
final class Transliteration {
    private static final String LATIN = "abcdefghijklmnopqrstuvwxyz";
    private static final String SOUNDS = "абцдефгхийклмнопкрстуввхыз";
    private static final String LOOKS = "abcehkmoptxy";
    private static final String CYRILLIC = "авсенкмортху";
    private static final String[] PAIRS = {"shch", "sch", "zh", "kh", "ch", "sh", "ts", "yo", "yu", "ya", "ye", "ja", "ju", "jo", "iy", "yy"};
    private static final String PAIR_SOUNDS = "щщжхчшцёюяеяюёйы";

    private Transliteration() {}

    static boolean hasLatin(String word) {
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if (c >= 'a' && c <= 'z') return true;
        }
        return false;
    }

    static boolean hasRussian(String word) {
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            if ((c >= 'а' && c <= 'я') || c == 'ё') return true;
        }
        return false;
    }

    static String visual(String word, boolean toRussian) {
        String source = toRussian ? LOOKS : CYRILLIC;
        String target = toRussian ? CYRILLIC : LOOKS;
        StringBuilder out = null;
        for (int i = 0; i < word.length(); i++) {
            int at = source.indexOf(word.charAt(i));
            if (at >= 0) {
                if (out == null) out = new StringBuilder(word);
                out.setCharAt(i, target.charAt(at));
            }
        }
        return out == null ? word : out.toString();
    }

    static String russian(String word) {
        StringBuilder out = new StringBuilder(word.length());
        for (int i = 0; i < word.length();) {
            char ch = word.charAt(i);
            int index = LATIN.indexOf(ch);
            if (index < 0) {
                out.append(ch);
                i++;
                continue;
            }
            int pair = -1;
            if (i + 1 < word.length() && "szkctyji".indexOf(ch) >= 0) {
                for (int p = 0; p < PAIRS.length; p++) {
                    if (word.startsWith(PAIRS[p], i)) {
                        pair = p;
                        break;
                    }
                }
            }
            if (pair >= 0) {
                out.append(PAIR_SOUNDS.charAt(pair));
                i += PAIRS[pair].length();
            } else {
                if (ch == 'y' && i == word.length() - 1 && i > 0 && "auoe".indexOf(word.charAt(i - 1)) >= 0) out.append('й');
                else out.append(SOUNDS.charAt(index));
                i++;
            }
        }
        String result = out.toString();
        if (result.equals("хуи") && !word.endsWith("и")) return "хуй";
        if (result.equals("блиат") || result.equals("блиад")) return "бля" + result.charAt(4);
        return result;
    }

    static String limitRuns(String word, int limit) {
        int last = -1, run = 0;
        StringBuilder out = null;
        for (int i = 0; i < word.length();) {
            int cp = word.codePointAt(i);
            run = cp == last ? run + 1 : 1;
            if (run > limit) {
                if (out == null) out = new StringBuilder(word.substring(0, i));
            } else if (out != null) {
                out.appendCodePoint(cp);
            }
            last = cp;
            i += Character.charCount(cp);
        }
        return out == null ? word : out.toString();
    }
}
