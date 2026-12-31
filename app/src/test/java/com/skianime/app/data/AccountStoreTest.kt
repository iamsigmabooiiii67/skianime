package com.skianime.app.data

import android.app.Application
import android.content.Context
import java.io.File
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [25], application = Application::class)
class AccountStoreTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        File(context.noBackupFilesDir, "accounts.enc").delete()
        context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun theDeviceKeyStaysEncryptedAndIndependentOfAccountEdits() {
        val settings = SettingsStore(context, testAccounts(context))
        val key = "skd_" + java.util.UUID.randomUUID().toString().replace("-", "")
        settings.replaceDeviceKey(key)
        settings.accounts.save(TrackService.MAL, AccountSession("fixture"))
        assertFalse(File(context.noBackupFilesDir, "accounts.enc").readBytes().toString(Charsets.ISO_8859_1).contains(key))
        assertFalse(context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).all.values.contains(key))
        val restored = SettingsStore(context, testAccounts(context))
        assertTrue(restored.sourceApiToken == key && restored.playbackRelayToken.value == key)
        restored.replaceDeviceKey("")
        assertTrue(restored.playbackRelayToken.value.isEmpty())
        assertTrue(testAccounts(context).sourceDeviceKey.isEmpty())
        assertEquals("fixture", testAccounts(context).session(TrackService.MAL)?.accessToken)
    }

    @Test
    fun encryptsTokensOutsideBackupsAndRestoresTheAccount() {
        val accounts = testAccounts(context)
        val session = AccountSession("private-access", "private-refresh", 123456789, "viewer")
        accounts.save(TrackService.MAL, session)

        val file = File(context.noBackupFilesDir, "accounts.enc")
        val ciphertext = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(ciphertext.contains("private-access"))
        assertFalse(ciphertext.contains("private-refresh"))
        assertEquals(session, testAccounts(context).session(TrackService.MAL))
    }

    @Test
    fun migratesLegacyTokensAndRemovesTheirPlaintextCopies() {
        val prefs = context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE)
        prefs.edit().putString("anilist_token", "legacy-access").putString("anilist_user", "legacy-user")
            .putString("mal_token", "legacy-mal").commit()

        val settings = SettingsStore(context, testAccounts(context))

        assertEquals("legacy-access", settings.anilistToken.value)
        assertEquals("legacy-user", settings.anilistUser.value)
        assertEquals("legacy-mal", settings.malToken.value)
        assertFalse(prefs.contains("anilist_token"))
        assertFalse(prefs.contains("mal_token"))
        assertEquals("legacy-access", testAccounts(context).session(TrackService.ANILIST)?.accessToken)
    }

    @Test
    fun pendingSignInSurvivesProcessRestartAndCanBeConsumedOnlyOnce() {
        testAccounts(context).begin(PendingLogin(TrackService.MAL, "random-state", "pkce-verifier", 1000))
        val restored = testAccounts(context)

        val attempt = restored.consumeLogin(TrackService.MAL, "random-state", 2000)
        assertEquals("pkce-verifier", attempt.login.verifier)
        assertTrue(runCatching { restored.consumeLogin(TrackService.MAL, "random-state", 2000) }.isFailure)
    }

    @Test
    fun wrongStateDoesNotConsumeTheRealRequestAndExpiredRequestsFail() {
        val accounts = testAccounts(context)
        accounts.begin(PendingLogin(TrackService.ANILIST, "expected", "", 1000))
        assertTrue(runCatching { accounts.consumeLogin(TrackService.ANILIST, "wrong", 2000) }.isFailure)
        assertNotNull(accounts.consumeLogin(TrackService.ANILIST, "expected", 2000))
        accounts.begin(PendingLogin(TrackService.ANILIST, "new-state", "", 1000))
        assertTrue(runCatching { accounts.consumeLogin(TrackService.ANILIST, "new-state", 1_000_000) }.isFailure)
    }

    @Test
    fun disconnectPreventsAnInFlightRefreshOrSignInFromRestoringTheAccount() {
        val accounts = testAccounts(context)
        accounts.save(TrackService.MAL, AccountSession("old"))
        val snapshot = accounts.snapshot(TrackService.MAL)
        accounts.save(TrackService.MAL, null)

        assertFalse(accounts.saveIfCurrent(TrackService.MAL, snapshot.version, AccountSession("new")))
        assertNull(testAccounts(context).session(TrackService.MAL))
    }

    @Test
    fun backgroundRefreshPreservesPendingBrowserSignIn() {
        val accounts = testAccounts(context)
        accounts.save(TrackService.MAL, AccountSession("old", "refresh"))
        accounts.begin(PendingLogin(TrackService.MAL, "expected", "verifier", 1000))
        val snapshot = accounts.snapshot(TrackService.MAL)

        assertTrue(accounts.renewIfCurrent(snapshot.version, "old", AccountSession("renewed", "rotated")))
        val login = accounts.consumeLogin(TrackService.MAL, "expected", 2000)
        assertTrue(accounts.saveIfCurrent(TrackService.MAL, login.version, AccountSession("browser-account")))
        assertEquals("browser-account", accounts.session(TrackService.MAL)?.accessToken)
    }

    @Test
    fun tamperedCiphertextRequiresReconnection() {
        testAccounts(context).save(TrackService.MAL, AccountSession("secret"))
        val file = File(context.noBackupFilesDir, "accounts.enc")
        val bytes = file.readBytes()
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        file.writeBytes(bytes)

        assertNull(testAccounts(context).session(TrackService.MAL))
    }
}

internal fun testAccounts(context: Context): AccountStore = AccountStore(
    context,
    AccountVault(context) { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
)
