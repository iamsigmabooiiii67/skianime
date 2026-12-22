package com.skianime.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRouteTest {
    @Test
    fun bothPlaybackDestinationsShareWindowOwnership() {
        assertTrue(isPlaybackRoute("player/{id}/{ep}"))
        assertTrue(isPlaybackRoute("player/42/2"))
        assertTrue(isPlaybackRoute("offline/{id}"))
        assertTrue(isPlaybackRoute("offline/saved-episode"))
    }

    @Test
    fun nonPlaybackDestinationsRestoreWindowState() {
        for (route in listOf(null, "home", "detail/42", "downloads", "settings", "player-settings", "offline-help")) {
            assertFalse("route=$route", isPlaybackRoute(route))
        }
    }
}
