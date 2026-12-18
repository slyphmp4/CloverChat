package com.slyph.cloverchat.feature.censor;

import com.slyph.cloverchat.CloverChatPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class CensorService {

    private static final String LEGACY_OR_INVISIBLE =
            "§x(?:§[0-9a-f]){6}|[&§][0-9a-fk-or]|[\\u200B-\\u200D\\u2060\\uFEFF]";
    private static final Pattern STRIP_LEGACY = Pattern.compile(LEGACY_OR_INVISIBLE, Pattern.CASE_INSENSITIVE);
    private static final Pattern STRIP_INVISIBLE_OR_COLOR = Pattern.compile(
            "&#?[0-9a-f]{6}|" + LEGACY_OR_INVISIBLE, Pattern.CASE_INSENSITIVE);

    private final CloverChatPlugin plugin;
    private volatile Pattern pattern;

    public CensorService(CloverChatPlugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        pattern = compilePatterns(plugin.configuration().getStringList("censor.words"));
    }

    public String censor(String message) {
        if (message == null || message.isEmpty() || !plugin.configuration().getBoolean("censor.enabled", true)) {
            return message == null ? "" : message;
        }

        return censorWithPatterns(message, pattern, plugin.configuration().getBoolean("hex-colors", true));
    }

    static String censorWithPatterns(String message, Pattern activePattern) {
        return censorWithPatterns(message, activePattern, true);
    }

    static String censorWithPatterns(String message, Pattern activePattern, boolean hex) {
        if (message == null || message.isEmpty() || activePattern == null) {
            return message == null ? "" : message;
        }
        // Match word boundaries in visible text. Keep offsets so colors before or
        // after a word survive and formatting inside a masked word cannot leak out.
        Matcher codes = (hex ? STRIP_INVISIBLE_OR_COLOR : STRIP_LEGACY).matcher(message);
        int[] offsets = new int[message.length()];
        StringBuilder visible = new StringBuilder(message.length());
        int source = 0;
        while (codes.find()) {
            while (source < codes.start()) {
                offsets[visible.length()] = source;
                visible.append(message.charAt(source++));
            }
            source = codes.end();
        }
        while (source < message.length()) {
            offsets[visible.length()] = source;
            visible.append(message.charAt(source++));
        }
        StringBuilder result = new StringBuilder();
        int last = 0;
        Matcher matcher = activePattern.matcher(visible);
        while (matcher.find()) {
            int start = offsets[matcher.start()];
            int end = offsets[matcher.end() - 1] + 1;
            result.append(message, last, start).append(mask(matcher.group()));
            last = end;
        }
        return last == 0 ? message : result.append(message, last, message.length()).toString();
    }

    static Pattern compilePatterns(List<String> words) {
        if (words == null || words.isEmpty()) {
            return null;
        }

        List<String> compiled = new ArrayList<>();
        for (String rawWord : words) {
            if (rawWord == null) {
                continue;
            }
            String word = STRIP_INVISIBLE_OR_COLOR.matcher(rawWord.trim()).replaceAll("");
            int[] codePoints = word.codePoints().toArray();
            if (codePoints.length == 0 || codePoints.length > 64 || compiled.size() >= 256) {
                continue;
            }

            compiled.add(Pattern.quote(word));
        }
        if (compiled.isEmpty()) {
            return null;
        }
        String expression = "(?<![\\p{L}\\p{N}_])(?:" + String.join("|", compiled) + ")(?![\\p{L}\\p{N}_])";
        return Pattern.compile(expression, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    static String mask(String value) {
        int[] codePoints = value.codePoints().toArray();
        if (codePoints.length == 0) {
            return "";
        }
        if (codePoints.length <= 2) {
            return "*".repeat(codePoints.length);
        }

        StringBuilder result = new StringBuilder();
        result.appendCodePoint(codePoints[0]);
        result.append("*".repeat(codePoints.length - 2));
        result.appendCodePoint(codePoints[codePoints.length - 1]);
        return result.toString();
    }
}
