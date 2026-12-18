package com.slyph.cloverchat.feature.censor;

import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.UnaryOperator;

/** Manual, single-thread comparison. No timing threshold in the test suite. */
public final class CensorBenchmark {
    private static volatile int checksum;

    public static void main(String[] args) {
        CensorSettings settings = new CensorSettings(new YamlConfiguration());
        System.out.println("BENCH Java=" + Runtime.version() + " cores=" + Runtime.getRuntime().availableProcessors());
        System.out.println("BENCH engine entries enabled messages mean_us p50_us p95_us messages_per_s changed");
        for (int count : new int[]{32, 256, 4096, 10000}) {
            List<String> terms = new ArrayList<>(List.of("дурак", "сука", "блять", "пиздец", "idiot", "fuck"));
            Random random = new Random(614);
            while (terms.size() < count) {
                StringBuilder word = new StringBuilder("z");
                for (int j = 0; j < 9; j++) word.append((char) ('a' + random.nextInt(26)));
                terms.add(word.toString());
            }
            String[] samples = {
                    "Привет, кто сегодня строит ферму?", "Can anyone bring diamonds to spawn?",
                    "я у портала, жду вас", "&6[VIP] &fГде сейчас @CloverTwo?",
                    "Кто пойдёт со мной в шахту", "spawn 156 72 -456", "Доброе утро! 🍀",
                    "построим новый дом", "Trade 64 oak logs for 1 emerald", "ты ДУРАК!",
                    "слово д&cу\u200bрак", terms.get(count - 1), "d u r a k", "дураками",
                    "зачем ты это сделал, дуарк", "б.л.я.т.ь"
            };
            var legacy = LegacyCensor.compilePatterns(terms);
            long start = System.nanoTime();
            CensorEngine engine = new CensorEngine(settings, terms, List.of());
            long micros = (System.nanoTime() - start) / 1000;
            System.out.printf("BENCH compile entries=%d time_us=%d%n", engine.size(), micros);
            UnaryOperator<String> old = m -> LegacyCensor.censorWithPatterns(m, legacy);
            UnaryOperator<String> current = engine::censor;
            for (int i = 0; i < (count == 32 ? 10 : 3); i++) {
                measure("warm", old, samples, count, 4000, false);
                measure("warm", current, samples, count, 4000, false);
            }
            for (int volume : new int[]{1000, 10000}) {
                measure("1.12", old, samples, count, volume, true);
                measure("1.13", current, samples, count, volume, true);
            }
            String[] stress = { "д.".repeat(128), "а".repeat(256), "x ".repeat(128), "&#aabbcc".repeat(32) };
            measure("warm", old, stress, count, 1000, false);
            measure("warm", current, stress, count, 1000, false);
            measure("dense-old", old, stress, count, 1000, true);
            measure("dense-new", current, stress, count, 1000, true);
        }
    }

    private static void measure(String label, UnaryOperator<String> engine, String[] samples, int size,
                                int volume, boolean report) {
        long[] times = new long[volume];
        int changed = 0, hash = 0;
        long before = System.nanoTime();
        for (int i = 0; i < volume; i++) {
            String message = samples[i % samples.length];
            long start = System.nanoTime();
            String result = engine.apply(message);
            times[i] = System.nanoTime() - start;
            if (!message.equals(result)) changed++;
            hash = 31 * hash + result.hashCode();
        }
        long elapsed = System.nanoTime() - before;
        checksum = hash;
        if (!report) return;
        Arrays.sort(times);
        int enabled = label.equals("1.12") || label.equals("dense-old") ? Math.min(256, size) : size;
        System.out.printf(Locale.ROOT, "BENCH %s %d %d %d %.3f %.3f %.3f %.0f %d%n",
                label, size, enabled, volume, elapsed / (1000.0 * volume), times[volume / 2] / 1000.0,
                times[volume * 95 / 100] / 1000.0, volume * 1.0e9 / elapsed, changed);
    }
}
