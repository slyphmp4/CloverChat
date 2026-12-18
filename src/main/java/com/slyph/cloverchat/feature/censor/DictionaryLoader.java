package com.slyph.cloverchat.feature.censor;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;

/** Only the bootstrap and reload worker use this class. Never retains an open stream. */
final class DictionaryLoader {
    private static final String[] RESOURCES = {"ru-profanity.txt", "ru-rude.txt", "ru-insults.txt",
            "en-profanity.txt", "en-insults.txt", "custom.txt", "exceptions.txt"};
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_LINES = 24_000;
    private static final int MAX_UNITS = 256 * 1024;
    private final Path directory;

    DictionaryLoader(Path dataFolder) {
        directory = dataFolder.resolve("dictionaries");
    }

    CensorEngine load(CensorSettings settings) throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("dictionaries must be a regular directory");
        }
        for (String name : RESOURCES) {
            Path path = directory.resolve(name);
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                try (InputStream source = resource(name)) {
                    Files.copy(source, path);
                } catch (FileAlreadyExistsException ignored) {
                    // A concurrent administrator edit wins.
                }
            }
        }
        return compile(settings, false, settings.words);
    }

    CensorEngine bundled(CensorSettings settings) throws IOException {
        return compile(settings, true, settings.words);
    }

    CensorEngine defaultsOnly(CensorSettings settings) throws IOException {
        return compile(settings, true, List.of());
    }

    private CensorEngine compile(CensorSettings settings, boolean bundled, List<String> legacy) throws IOException {
        List<String> entries = new ArrayList<>(), whitelist = new ArrayList<>();
        if (settings.enabled && settings.dictionaries) {
            int units = 0;
            for (String line : legacy) {
                String word = line.strip();
                if (word.isEmpty()) continue;
                units = checkSize("censor.words", entries.size(), units, word);
                entries.add(word);
            }
            for (String name : settings.files) {
                units = read(name, bundled, entries, units);
            }
            if (!bundled && settings.files.contains("custom.txt")) {
                if (settings.additionalFiles.size() > 8) throw new IOException("More than 8 additional dictionaries");
                for (String file : new LinkedHashSet<>(settings.additionalFiles)) {
                    if (!file.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,47}[.]txt")) {
                        throw new IOException("Additional dictionaries require simple .txt filenames");
                    }
                    for (String builtin : RESOURCES) {
                        if (file.equalsIgnoreCase(builtin)) throw new IOException("Reserved dictionary name " + file);
                    }
                    units = read(file, false, entries, units);
                }
            }
            if (settings.exceptions) read("exceptions.txt", bundled, whitelist, 0);
        }
        return new CensorEngine(settings, entries, whitelist);
    }

    private static InputStream resource(String name) throws IOException {
        InputStream input = DictionaryLoader.class.getResourceAsStream("/dictionaries/" + name);
        if (input == null) throw new IOException("Missing built-in dictionary " + name);
        return input;
    }

    private int read(String name, boolean bundled, List<String> list, int units) throws IOException {
        Path path = directory.resolve(name);
        if (!bundled && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException(name + " must be a regular file without links");
        }
        byte[] bytes;
        try (InputStream input = bundled ? resource(name) : Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException(name + " exceeds 512 KiB");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw new IOException(name + " contains invalid UTF-8", ex);
        }
        if (text.startsWith("\ufeff")) text = text.substring(1);
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i < text.length() && text.charAt(i) != '\n' && text.charAt(i) != '\r') continue;
            String line = text.substring(start, i).strip();
            start = i + 1;
            if (line.isEmpty() || line.startsWith("#")) continue;
            units = checkSize(name, list.size(), units, line);
            list.add(line);
        }
        return units;
    }

    private static int checkSize(String name, int count, int before, String line) throws IOException {
        if (count >= MAX_LINES || line.length() > 256 || before + line.length() > MAX_UNITS
                || line.codePoints().anyMatch(Character::isISOControl)) {
            throw new IOException("Invalid entry or size limit exceeded in " + name + " (entry " + (count + 1) + ")");
        }
        return before + line.length();
    }
}
