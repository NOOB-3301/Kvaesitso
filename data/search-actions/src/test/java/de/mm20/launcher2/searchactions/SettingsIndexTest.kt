package de.mm20.launcher2.searchactions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsIndexTest {
    private val src = listOf(
        SettingsEntry("Refresh rate", "Display", listOf("fps"), "a"),
        SettingsEntry("Display", "Settings", listOf("screen"), "b"),
        SettingsEntry("Night light", "Display", listOf("eye comfort"), "c"),
    )

    @Test fun prefixBeatsKeyword() =
        assertEquals("Display", SettingsIndex.match("dis", source = src).first().title)

    @Test fun wordPrefix() =
        assertEquals("Night light", SettingsIndex.match("light", source = src).first().title)

    @Test fun keywordAndCase() =
        assertEquals("Refresh rate", SettingsIndex.match("FPS", source = src).single().title)

    @Test fun shortOrNoMatch() {
        assertTrue(SettingsIndex.match("d", source = src).isEmpty())
        assertTrue(SettingsIndex.match("zzz", source = src).isEmpty())
    }
}
