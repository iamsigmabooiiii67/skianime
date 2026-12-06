package com.skianime.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ProviderHealthTest {
    private var time = 1_000_000L
    private val health = ProviderHealth(now = { time })
    private val providers = listOf("A", "B", "C")

    @Test
    fun playbackSuccessOutranksUntestedProvidersOnlyForItsAudio() {
        health.resolved("B", AudioPreference.SUB, 300)
        health.played("B", AudioPreference.SUB)
        assertEquals("B", health.order(providers, AudioPreference.SUB).first())
        assertEquals(providers, health.order(providers, AudioPreference.DUB))
    }

    @Test
    fun repeatedFailuresTemporarilyOverridePreviousPlaybackSuccess() {
        health.played("A", AudioPreference.SUB)
        health.failed("A", AudioPreference.SUB)
        health.failed("A", AudioPreference.SUB)
        assertEquals("A", health.order(providers, AudioPreference.SUB).last())
        time += 60_001
        assertEquals("A", health.order(providers, AudioPreference.SUB).first())
    }

    @Test
    fun oldMeasurementsExpireAndPlaybackClearsCooldown() {
        health.failed("B", AudioPreference.SUB)
        health.failed("B", AudioPreference.SUB)
        health.played("B", AudioPreference.SUB)
        assertEquals("B", health.order(providers, AudioPreference.SUB).first())
        time += 8 * 86_400_000L
        assertEquals(providers, health.order(providers, AudioPreference.SUB))
    }
}
