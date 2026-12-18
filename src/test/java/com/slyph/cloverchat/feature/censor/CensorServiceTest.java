package com.slyph.cloverchat.feature.censor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class CensorServiceTest {

    @Test
    void censorsConfiguredWordsCaseInsensitively() {
        assertEquals(
                "Это Д***К и д***к",
                CensorService.censorWithPatterns(
                        "Это ДУРАК и дурак",
                        CensorService.compilePatterns(List.of("дурак"))
                )
        );
    }

    @Test
    void censorsWordsSplitByColorCodes() {
        assertEquals(
                "д***к",
                CensorService.censorWithPatterns(
                        "д&cу&#FF0000рак",
                        CensorService.compilePatterns(List.of("дурак"))
                )
        );
    }

    @Test
    void doesNotCensorInsideAnotherWord() {
        assertEquals(
                "полудуракский",
                CensorService.censorWithPatterns(
                        "полудуракский",
                        CensorService.compilePatterns(List.of("дурак"))
                )
        );
    }

    @Test
    void checksVisibleBoundariesAndPreservesSurroundingFormatting() {
        var patterns = CensorService.compilePatterns(List.of("дурак", "тест"));
        assertEquals("&cд***к&r &ab12efт**т д***к", CensorService.censorWithPatterns(
                "&cдурак&r &ab12efтест д&112233урак", patterns));
        assertEquals("т**т д***к", CensorService.censorWithPatterns("тест ду\u200Bрак", patterns));
        assertEquals("полу&cдурак", CensorService.censorWithPatterns("полу&cдурак", patterns));
        assertEquals("д&112233урак", CensorService.censorWithPatterns("д&112233урак", patterns, false));
    }
}
