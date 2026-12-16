package com.taptrak;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** File and folder names made from what an app shows. */
public class ScreenshotStoreTest {

    @Test
    public void namesLoseCharactersFileSystemsRefuse() {
        assertEquals("a b c d e f g h i", ScreenshotStore.safeName("a\\b/c:d*e?f\"g<h>i", "x"));
        assertEquals("tab and new", ScreenshotStore.safeName("tab\tand\nnew", "x"));
        assertEquals("A B", ScreenshotStore.safeName("  A \n\t B  ", "x"));
    }

    @Test
    public void namesNeverHideOrComeOutEmpty() {
        assertEquals("hidden", ScreenshotStore.safeName("...hidden", "x"));
        assertEquals("Screen", ScreenshotStore.safeName("", "Screen"));
        assertEquals("Screen", ScreenshotStore.safeName(null, "Screen"));
        assertEquals("Screen", ScreenshotStore.safeName(" / : ", "Screen"));
        assertEquals("Screen", ScreenshotStore.safeName("...", "Screen"));
    }

    @Test
    public void longNamesAreCut() {
        String name = ScreenshotStore.safeName("x".repeat(200), "Screen");
        assertTrue(name.length() <= 40);
        assertFalse(name.isEmpty());
    }

    @Test
    public void unicodeAndEmojiSurvive() {
        assertEquals("Réglages · 设置 🔧", ScreenshotStore.safeName("Réglages · 设置 🔧", "x"));
    }
}
