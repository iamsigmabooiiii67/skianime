package com.skianime.app.data

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class PairingCryptoTest {
    @Test fun completeSessionsRoundTripWithoutTokensInEnvelope() {
        val tv = PairingCrypto()
        val phone = PairingCrypto()
        val id = "test-pairing-id"
        val challenge = tv.challenge(id, tv.publicKey, phone.publicKey)
        assertEquals(challenge, phone.challenge(id, tv.publicKey, phone.publicKey))
        val sessions = mapOf(TrackService.MAL to AccountSession("fixture-access", "fixture-refresh", 2_000_000_000_000))
        val envelope = phone.encrypt(id, tv.publicKey, challenge, sessions)
        assertFalse(envelope.toString().contains("fixture-access"))
        assertFalse(envelope.toString().contains("fixture-refresh"))
        assertEquals(sessions, tv.decrypt(id, phone.publicKey, challenge, envelope))
        assertTrue(runCatching { tv.decrypt("different-id", phone.publicKey, challenge, envelope) }.isFailure)
        assertTrue(runCatching { tv.decrypt(id, phone.publicKey, "000000" + challenge, envelope) }.isFailure)
        assertTrue(runCatching { PairingCrypto().decrypt(id, phone.publicKey, challenge, envelope) }.isFailure)
    }
}
