package com.slyph.cloverchat.feature.censor;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.List;

/** Detached on the server thread. The compiler and readers never touch Bukkit configuration. */
final class CensorSettings {
    final boolean enabled, dictionaries, masking, unicode, fold, visual, invisible, repeats, separators, colors, hex;
    final boolean transliteration, morphology, fuzzy, exceptions;
    final int minimumLength, distance, twoEditsFrom, candidates;
    final List<String> files;
    final List<String> words;
    final List<String> additionalFiles;

    CensorSettings(ConfigurationSection config) {
        enabled = config.getBoolean("censor.enabled", true);
        dictionaries = config.getBoolean("censor.dictionaries.enabled", true);
        masking = config.getBoolean("censor.masking.enabled", true);
        String n = "censor.normalization.";
        boolean normalize = config.getBoolean(n + "enabled", true);
        unicode = normalize && config.getBoolean(n + "unicode", true);
        fold = normalize && config.getBoolean(n + "case-insensitive", true);
        visual = normalize && config.getBoolean(n + "confusables", true);
        invisible = normalize && config.getBoolean(n + "invisible-characters", true);
        repeats = normalize && config.getBoolean(n + "repeated-characters", true);
        separators = normalize && config.getBoolean(n + "separated-characters", true);
        colors = normalize && config.getBoolean(n + "minecraft-formatting", true);
        hex = colors && config.getBoolean("hex-colors", true);
        transliteration = config.getBoolean("censor.transliteration.enabled", true);
        morphology = config.getBoolean("censor.morphology.enabled", true);
        exceptions = config.getBoolean("censor.exceptions.enabled", true);
        String f = "censor.fuzzy-matching.";
        minimumLength = clamp(config.getInt(f + "min-word-length", 5), 3, FuzzyMatcher.MAX_LENGTH);
        distance = clamp(config.getInt(f + "max-edit-distance", 1), 0, 2);
        twoEditsFrom = clamp(config.getInt(f + "two-edits-from", 10), Math.max(8, minimumLength), FuzzyMatcher.MAX_LENGTH);
        candidates = clamp(config.getInt(f + "max-candidates", 32), 1, 64);
        fuzzy = distance > 0 && config.getBoolean(f + "enabled", true);
        List<String> selected = new ArrayList<>();
        select(config, selected, "russian-profanity", "ru-profanity");
        select(config, selected, "russian-rude", "ru-rude");
        select(config, selected, "russian-insults", "ru-insults");
        select(config, selected, "english-profanity", "en-profanity");
        select(config, selected, "english-insults", "en-insults");
        select(config, selected, "custom", "custom");
        files = List.copyOf(selected);
        additionalFiles = List.copyOf(config.getStringList("censor.dictionaries.additional-files"));
        words = List.copyOf(config.getStringList("censor.words"));
    }

    private static void select(ConfigurationSection c, List<String> files, String key, String file) {
        if (c.getBoolean("censor.dictionaries." + key, !key.equals("russian-rude"))) {
            files.add(file + ".txt");
        }
    }

    private static int clamp(int value, int lower, int upper) {
        return Math.max(lower, Math.min(value, upper));
    }
}
