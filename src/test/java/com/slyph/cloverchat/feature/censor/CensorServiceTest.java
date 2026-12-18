package com.slyph.cloverchat.feature.censor;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

final class CensorServiceTest {
    private static CensorEngine engine(YamlConfiguration config, List<String> words, String... exceptions) {
        return new CensorEngine(new CensorSettings(config), words, List.of(exceptions));
    }

    private static CensorEngine engine(String... words) {
        return engine(new YamlConfiguration(), List.of(words));
    }

    @Test
    void censorsConfiguredWordsCaseInsensitively() {
        assertEquals("Это Д***К и д***к", engine("дурак").censor("Это ДУРАК и дурак"));
    }

    @Test
    void censorsWordsSplitByColorCodes() {
        assertEquals("д***к", engine("дурак").censor("д&cу&#FF0000рак"));
        assertEquals("§aд***к§r", engine("дурак").censor("§aд§x§a§0§B§1§C§2урак§r"));
    }

    @Test
    void doesNotCensorInsideAnotherWord() {
        assertEquals("полудуракский", engine("дурак").censor("полудуракский"));
    }

    @Test
    void checksVisibleBoundariesAndPreservesSurroundingFormatting() {
        CensorEngine engine = engine("дурак", "тест");
        assertEquals("&cд***к&r &ab12efт**т д***к", engine.censor("&cдурак&r &ab12efтест д&112233урак"));
        assertEquals("т**т д***к", engine.censor("тест ду\u200Bрак"));
        assertEquals("полу&cдурак", engine.censor("полу&cдурак"));
        YamlConfiguration config = new YamlConfiguration();
        config.set("hex-colors", false);
        assertEquals("д&112233урак", engine(config, List.of("дурак")).censor("д&112233урак"));
    }

    @Test
    void preservesSourcePositionsCaseAndSurrogatePairsAcrossNfkc() {
        CensorEngine engine = engine("fuck", "дурак", "хуй", "office", "𐐀а𐐁");
        assertEquals("🤝 Ｆ**Ｋ и д***к 🍀", engine.censor("🤝 ＦＵＣＫ и д\u200dу\u2060ра\ufeffк 🍀"));
        assertEquals("o**e х*и\u0306", engine.censor("oﬃce хуи\u0306"));
        assertEquals("𐐀*𐐁", engine.censor("𐐀а𐐁"));
        String clean = "§aｔｅｘｔ 👩‍💻 — не меняй е\u0308 &r";
        assertSame(clean, engine.censor(clean));
    }

    @Test
    void transliteratesWholeWordsAndMixedScripts() {
        CensorEngine engine = engine("сука", "блять", "пиздец", "дурак", "хуй", "fuck");
        assertEquals("s**a b***t p****c d***k", engine.censor("suka blyat pizdec durak"));
        assertEquals("Д***k c**a х**й f**k", engine.censor("Дyрak cyka хууй fuсk"));
        assertEquals("b***t b***t", engine.censor("blуat bliat"));
        assertEquals("b***t p*****s k**y", engine.censor("blyat pizdets khuy"));
    }

    @Test
    void joinsSeparatedLettersAndRemovesTechnicalCharactersOnlyInside() {
        CensorEngine engine = engine("дурак", "сука", "fuck", "asshole");
        assertEquals("🍀 &dд***к&r!", engine.censor("🍀 &dд . у-Р_а.к&r!"));
        assertEquals("с**а f**k", engine.censor("с у к а f.u.c.k"));
        assertEquals("д*****к", engine.censor("дууурак"));
        assertEquals("a******e", engine.censor("assshole"));
        assertEquals("д***к", engine.censor("ду рак"));
        assertEquals("п****ц", engine("пиздец").censor("пиз дец"));
        assertEquals("да рак", engine.censor("да рак"));
    }

    @Test
    void morphologyUsesOnlyAnEnabledLemmaAndCompleteEndings() {
        CensorEngine engine = engine("дурак", "ебать", "идиот", "хуй", "пиздеть", "fuck");
        for (String word : List.of("дураки", "дураками", "дурачок", "дурацкий", "заебали", "отъебись",
                "ебёшь", "идиотка", "идиотов", "пиздели", "хуйня", "fucked")) {
            assertNotEquals(word, engine.censor(word), word);
        }
        for (String word : List.of("страхуй", "подстрахуй", "полудуракский", "грабля", "команда", "сучок", "мудрость")) {
            assertEquals(word, engine.censor(word), word);
        }
        assertEquals("дураками", engine("идиот").censor("дураками"));
    }

    @Test
    void matchesEditsButHonorsBothLengthThresholds() {
        CensorEngine engine = engine("дурак", "пиздец", "сука", "abcdefghij");
        for (String word : List.of("дуарк", "дурок", "дураак", "дутрак", "пизец", "пиздецц")) {
            assertNotEquals(word, engine.censor(word), word);
        }
        assertEquals("дурк сумка суна", engine.censor("дурк сумка суна"));
        assertEquals("abdcefghji", engine.censor("abdcefghji"));
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.fuzzy-matching.max-edit-distance", 2);
        engine = engine(config, List.of("abcdefghij", "дурак"));
        assertEquals("a********i", engine.censor("abdcefghji"));
        assertEquals("дитак", engine.censor("дитак"));
    }

    @Test
    void allowsWordsPhrasesAndStageSpecificExceptions() {
        CensorEngine engine = engine(new YamlConfiguration(), List.of("мудак", "дурак", "плохой", "сука"),
                "мудак", "плохой пример", "fuzzy:судак", "translit:suka", "morph:дураки");
        String clean = "Судак мудак плохой пример ДУРАКИ suka";
        assertEquals(clean, engine.censor(clean));
        assertEquals("с**а д***к", engine.censor("сука дурак"));
        YamlConfiguration config = new YamlConfiguration();
        config.set("censor.exceptions.enabled", false);
        assertEquals("д***к", engine(config, List.of("дурак"), "дурак").censor("дурак"));
    }

    @Test
    void mergesOverlappingPhrasesAndQuotesPunctuationLiterally() {
        CensorEngine engine = engine("red blue", "blue green", "blue", "a+b");
        assertEquals("!r**********n! **", engine.censor("!red blue green! a+b"));
        assertEquals("aab", engine.censor("aab"));
    }

    @Test
    void stagesCanBeSwitchedOffIndependently() {
        for (String[] test : List.of(
                new String[]{"enabled", "дурак"}, new String[]{"dictionaries.enabled", "дурак"},
                new String[]{"masking.enabled", "дурак"}, new String[]{"normalization.enabled", "ДУРАК"},
                new String[]{"normalization.unicode", "ＦＵＣＫ"}, new String[]{"normalization.case-insensitive", "ДУРАК"},
                new String[]{"normalization.repeated-characters", "дуууурак"},
                new String[]{"normalization.separated-characters", "д у р а к"},
                new String[]{"normalization.invisible-characters", "д\u200bур\u200bак"},
                new String[]{"normalization.minecraft-formatting", "д&cу&cрак"},
                new String[]{"normalization.confusables", "дyрaк"},
                new String[]{"transliteration.enabled", "durak"}, new String[]{"morphology.enabled", "дураками"},
                new String[]{"fuzzy-matching.enabled", "дуарк"})) {
            YamlConfiguration config = new YamlConfiguration();
            config.set("censor." + test[0], false);
            assertEquals(test[1], engine(config, List.of("дурак", "fuck")).censor(test[1]), test[0]);
        }
    }

    @Test
    void indexesTenThousandWordsDeduplicatesAndSupportsConcurrentQueries() {
        List<String> words = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) words.add("custom" + i);
        words.add("CUSTOM9999");
        CensorEngine engine = engine(new YamlConfiguration(), words);
        assertEquals(10_000, engine.size());
        IntStream.range(0, 2048).parallel().forEach(i ->
                assertEquals("c********9 ok", engine.censor("custom9999 ok")));
        assertEquals("c********9", engine.censor("custoX9999"));
    }

    @Test
    void keepsLongAndAdversarialInputsBounded() {
        CensorEngine engine = engine("дурак", "сука", "(a+)+$", "fuck");
        String noise = "x.".repeat(15_000);
        assertEquals(noise + " д***к", engine.censor(noise + " дурак"));
        assertEquals("д" + "*".repeat(202) + "к", engine.censor("д" + "у".repeat(200) + "рак"));
        assertEquals("x*x", engine("xxx").censor("x x x"));
        assertEquals("а".repeat(8192), engine.censor("а".repeat(8192)));
        assertEquals("", engine.censor(null));
        assertEquals("", engine.censor(""));
        assertEquals("**", engine("xx").censor("xx"));
    }
}
