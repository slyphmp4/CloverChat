package com.slyph.cloverchat.feature.censor;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class DictionaryLoaderTest {
    @TempDir Path temp;

    @Test
    void createsMissingFilesAndHonorsLegacyWordsCustomExceptionsAndCategoryFlags() throws IOException {
        DictionaryLoader loader = new DictionaryLoader(temp);
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.words", List.of("тестовый"));
        CensorEngine first = loader.load(new CensorSettings(config));
        Path dir = temp.resolve("dictionaries");
        try (var files = Files.list(dir)) {
            assertEquals(7, files.count());
        }
        assertEquals("т******й д***к хрен f**k", first.censor("тестовый дурак хрен fuck"));
        Files.writeString(dir.resolve("custom.txt"), "\ufeff# header\r\nзапрет\r\nЗАПРЕТ\r\n");
        Files.writeString(dir.resolve("exceptions.txt"), "дурак\n");
        Files.delete(dir.resolve("en-insults.txt"));
        config.set("censor.dictionaries.russian-rude", true);
        config.set("censor.dictionaries.english-profanity", false);
        CensorEngine second = loader.load(new CensorSettings(config));
        assertEquals("з****т дурак х**н fuck", second.censor("запрет дурак хрен fuck"));
        assertTrue(Files.exists(dir.resolve("en-insults.txt")));
        assertEquals("дурак\n", Files.readString(dir.resolve("exceptions.txt")));
        config.set("censor.dictionaries.custom", false);
        assertEquals("запрет", loader.load(new CensorSettings(config)).censor("запрет"));
    }

    @Test
    void additionalFilesAreConfinedAndDeduplicated() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        DictionaryLoader loader = new DictionaryLoader(temp);
        loader.load(new CensorSettings(config));
        Files.writeString(temp.resolve("dictionaries/server.txt"), "добавка\n");
        config.set("censor.dictionaries.additional-files", List.of("server.txt", "server.txt"));
        assertEquals("д*****а", loader.load(new CensorSettings(config)).censor("добавка"));
        for (String invalid : List.of("../server.txt", "exceptions.txt", "file.dat", "missing.txt")) {
            config.set("censor.dictionaries.additional-files", List.of(invalid));
            assertThrows(IOException.class, () -> loader.load(new CensorSettings(config)));
        }
        config.set("censor.dictionaries.custom", false);
        assertEquals("добавка", loader.load(new CensorSettings(config)).censor("добавка"));
    }

    @Test
    void defaultCorpusLeavesOrdinaryChatAlone() throws IOException {
        CensorEngine e = new DictionaryLoader(temp).load(new CensorSettings(new YamlConfiguration()));
        for (String line : List.of("class classic grass glass assignment passion assistance Scunthorpe hue",
                "Switch the clock, place a block, build a bridge and check the chest",
                "Can you pitch a tent where the birch trees grow? My shirt is white.",
                "The witch is fishing for rocks, socks, clocks and locks",
                "Подстрахуй меня, это хороший способ. У нас есть судак и сумка",
                "страхуй бляха рубля сабля грабля корабля команда сучок дуба",
                "Мой ник Player_123, я из города Москва. Координаты 140 70 -320",
                "§a%player_name% &rПривет, @CloverTwo! https://example.com/grass")) {
            assertEquals(line, e.censor(line));
        }
    }

    @Test
    void eachCategoryIsIndependentAndLegacyWordsRemainAvailable() throws Exception {
        DictionaryLoader loader = new DictionaryLoader(temp);
        String[] flags = {"russian-profanity", "russian-rude", "russian-insults",
                "english-profanity", "english-insults", "custom"};
        String[] probes = {"пиздец", "хрен", "дурак", "fuck", "moron", "шаблон"};
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.words", List.of("наследие"));
        loader.load(new CensorSettings(config));
        Files.writeString(temp.resolve("dictionaries/custom.txt"), "шаблон\n");
        for (int selected = 0; selected < flags.length; selected++) {
            for (int i = 0; i < flags.length; i++) config.set("censor.dictionaries." + flags[i], i == selected);
            CensorEngine engine = loader.load(new CensorSettings(config));
            for (int i = 0; i < flags.length; i++) {
                assertEquals(i == selected, !engine.censor(probes[i]).equals(probes[i]), flags[i]);
            }
            assertEquals("н******е", engine.censor("наследие"));
        }
    }

    @Test
    void invalidFilesNeverReplaceWorkingRulesAndRapidReloadsCoalesce() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.words", List.of("старый"));
        Queue<Runnable> tasks = new ArrayDeque<>();
        List<String> warnings = new ArrayList<>();
        CensorService service = new CensorService(new DictionaryLoader(temp), () -> new CensorSettings(config),
                tasks::add, s -> {}, warnings::add);
        Path file = temp.resolve("dictionaries/custom.txt");
        Files.write(file, new byte[]{(byte) 0xc3, (byte) 0x28});
        service.reload();
        tasks.remove().run();
        assertEquals(1, warnings.size());
        assertEquals("с****й новый", service.censor("старый новый"));
        Files.writeString(file, "другой\n");
        for (int i = 0; i < 20; i++) {
            config.set("censor.words", List.of("промежуток" + i));
            service.reload();
        }
        config.set("censor.words", List.of("новый"));
        service.reload();
        config.set("censor.words", List.of("позже"));
        assertEquals(1, tasks.size());
        assertEquals("с****й новый", service.censor("старый новый"));
        tasks.remove().run();
        assertEquals("старый н***й д****й позже", service.censor("старый новый другой позже"));
        service.close();
        service.reload();
        assertTrue(tasks.isEmpty());
    }

    @Test
    void concurrentReadersSeeOnlyCompleteSnapshots() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.words", List.of("альфа"));
        CensorService service = new CensorService(new DictionaryLoader(temp), () -> new CensorSettings(config),
                Runnable::run, s -> {}, s -> fail(s));
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<String> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            do {
                String output = service.censor("альфа бета");
                if (!output.equals("а***а бета") && !output.equals("альфа б**а")) failure.set(output);
            } while (running.get());
        });
        thread.start();
        try {
            for (int i = 0; i < 30; i++) {
                config.set("censor.words", List.of(i % 2 == 0 ? "бета" : "альфа"));
                service.reload();
            }
        } finally {
            running.set(false);
            thread.join();
        }
        assertNull(failure.get());
    }

    @Test
    void rejectsOversizeNulAndInvalidEntriesAndPreservesDiskOnStartup() throws IOException {
        DictionaryLoader loader = new DictionaryLoader(temp);
        YamlConfiguration config = new YamlConfiguration();
        CensorSettings settings = new CensorSettings(config);
        loader.load(settings);
        Path file = temp.resolve("dictionaries/custom.txt");
        for (String bad : List.of("a".repeat(513 * 1024), "a".repeat(65), "ok\0bad", "\u200b")) {
            Files.writeString(file, bad);
            assertThrows(Exception.class, () -> loader.load(settings));
        }
        List<String> warnings = new ArrayList<>();
        CensorService service = new CensorService(loader, () -> settings, Runnable::run, s -> {}, warnings::add);
        assertEquals(1, warnings.size());
        assertEquals("д***к", service.censor("дурак"));
        assertEquals("\u200b", Files.readString(file));
    }
}
