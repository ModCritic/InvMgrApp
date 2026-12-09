package com.modcritic.invmgr.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How a preset's voice keywords are kept, from what was typed or what a room file held. */
class PresetTest {

    @Test
    void typedKeywordsSplitAtCommasAndAreTrimmed() {
        assertEquals(List.of("large", "big one"), Preset.keywordsFrom(" large ,big one, "));
        assertEquals(List.of(), Preset.keywordsFrom(""));
        assertEquals(List.of(), Preset.keywordsFrom((String) null));
    }

    @Test
    void repeatsAreDroppedIgnoringCapitals() {
        assertEquals(List.of("Large"), Preset.keywordsFrom("Large, large, LARGE"));
    }

    @Test
    void longKeywordsAreCutAndExtraOnesDropped() {
        String forty = "a".repeat(40);
        assertEquals(List.of("a".repeat(Preset.MAX_KEYWORD_LENGTH)), Preset.keywordsFrom(forty));
        assertEquals(List.of("a", "b", "c", "d", "e"), Preset.keywordsFrom("a, b, c, d, e, f, g"));
    }

    @Test
    void anythingButTextInAFileIsDropped() {
        assertEquals(List.of("large", "big"), Preset.keywordsFrom(Arrays.asList("large", 5, null, true, " big ")));
    }
}
