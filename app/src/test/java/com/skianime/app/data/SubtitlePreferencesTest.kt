package com.skianime.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitlePreferencesTest {
    private val english = Subtitle("https://example/en.vtt", "English", "en-US", isDefault = false)
    private val spanish = Subtitle("https://example/es.vtt", "Spanish", "es", isDefault = true)

    @Test fun languageSurvivesTrackOrderChanges() {
        val prefs = SubtitlePreferences(language = "en-GB")
        assertEquals(english, preferredSubtitle(listOf(spanish, english), prefs))
        assertEquals(english, preferredSubtitle(listOf(english, spanish), prefs))
    }

    @Test fun offRemainsOffAndAutomaticUsesDeclaredDefault() {
        assertNull(preferredSubtitle(listOf(english), SubtitlePreferences(enabled = false)))
        assertEquals(spanish, preferredSubtitle(listOf(english, spanish), SubtitlePreferences()))
    }
}
