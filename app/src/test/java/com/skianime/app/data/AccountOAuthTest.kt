package com.skianime.app.data

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class AccountOAuthTest {
    private val server = MockWebServer()
    private lateinit var context: Context
    private lateinit var accounts: AccountStore
    private lateinit var oauth: AccountOAuth
    private val now = 1_000_000L

    @Before
    fun setUp() {
        server.start()
        context = RuntimeEnvironment.getApplication()
        File(context.noBackupFilesDir, "accounts.enc").delete()
        context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).edit().clear().commit()
        accounts = testAccounts(context)
        val settings = SettingsStore(context, accounts)
        val client = OkHttpClient.Builder().callTimeout(3, TimeUnit.SECONDS).build()
        val tokens = MalTokenClient(client, server.url("/token").toString()) { now }
        oauth = AccountOAuth(
            accounts,
            AniListApi(client, settings, server.url("/graphql").toString()),
            MalApi(client, settings, tokens, server.url("/v2/").toString()) { now },
            tokens
        ) { now }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun pairedSessionPreservesRefreshAndExpiryAndCannotUndoDisconnect() = runBlocking {
        val version = accounts.snapshot(TrackService.MAL).version
        val session = AccountSession("paired-access", "paired-refresh", now + 50_000)
        server.enqueue(MockResponse().setBody("{\"name\":\"paired-user\"}"))
        oauth.importPairedSessions(mapOf(TrackService.MAL to session), mapOf(TrackService.MAL to version))
        assertEquals(session.copy(userName = "paired-user"), accounts.session(TrackService.MAL))
        val beforeDisconnect = accounts.snapshot(TrackService.MAL).version
        oauth.disconnect(TrackService.MAL)
        server.enqueue(MockResponse().setBody("{\"name\":\"paired-user\"}"))
        assertTrue(runCatching {
            oauth.importPairedSessions(mapOf(TrackService.MAL to session), mapOf(TrackService.MAL to beforeDisconnect))
        }.isFailure)
        assertNull(accounts.session(TrackService.MAL))
    }

    @Test
    fun invalidPairedAccountCannotPartiallyReplaceOtherAccounts() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("original"))
        val versions = TrackService.entries.associateWith { accounts.snapshot(it).version }
        server.enqueue(MockResponse().setBody("{\"data\":{\"Viewer\":{\"name\":\"alice\"}}}"))
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(runCatching {
            oauth.importPairedSessions(linkedMapOf(
                TrackService.ANILIST to AccountSession("new-anilist"), TrackService.MAL to AccountSession("invalid-mal")
            ), versions)
        }.isFailure)
        assertEquals("original", accounts.session(TrackService.ANILIST)?.accessToken)
        assertNull(accounts.session(TrackService.MAL))
    }

    @Test
    fun createsFreshStateAndPkceWithoutClientSecrets() {
        val first = oauth.authorizationUrl(TrackService.MAL).toHttpUrl()
        val second = oauth.authorizationUrl(TrackService.MAL).toHttpUrl()

        assertEquals(MAL_CLIENT_ID, first.queryParameter("client_id"))
        assertEquals(MAL_REDIRECT, first.queryParameter("redirect_uri"))
        assertEquals("plain", first.queryParameter("code_challenge_method"))
        assertTrue(first.queryParameter("code_challenge")!!.matches(Regex("[A-Za-z0-9_-]{43,128}")))
        assertNotEquals(first.queryParameter("state"), second.queryParameter("state"))
        assertNotEquals(first.queryParameter("code_challenge"), second.queryParameter("code_challenge"))
        assertNull(first.queryParameter("client_secret"))
    }

    @Test
    fun aniListImplicitLoginUsesItsRegisteredRedirectAndKeepsFreshState() {
        val first = oauth.authorizationUrl(TrackService.ANILIST).toHttpUrl()
        val second = oauth.authorizationUrl(TrackService.ANILIST).toHttpUrl()

        assertEquals("https://anilist.co/api/v2/oauth/authorize", first.newBuilder().query(null).build().toString())
        assertEquals(setOf("client_id", "response_type", "state"), first.queryParameterNames)
        assertEquals("59042", first.queryParameter("client_id"))
        assertEquals("token", first.queryParameter("response_type"))
        assertNull("AniList rejects a redirect_uri override after browser sign-in", first.queryParameter("redirect_uri"))
        assertTrue(first.queryParameter("state")!!.matches(Regex("[A-Za-z0-9_-]{43,128}")))
        assertNotEquals(first.queryParameter("state"), second.queryParameter("state"))
    }

    @Test
    fun connectsAniListFromItsFragmentAndRejectsReplay() = runBlocking {
        val url = oauth.authorizationUrl(TrackService.ANILIST).toHttpUrl()
        assertEquals("59042", url.queryParameter("client_id"))
        val callback = "$ANILIST_REDIRECT#access_token=anilist-access&token_type=Bearer&expires_in=3600&state=${url.queryParameter("state")}"
        server.enqueue(MockResponse().setBody("""{"data":{"Viewer":{"name":"Alice"}}}"""))

        oauth.complete(callback)

        assertEquals("Alice", accounts.session(TrackService.ANILIST)?.userName)
        assertEquals(now + 3_600_000, accounts.session(TrackService.ANILIST)?.expiresAt)
        assertEquals("Bearer anilist-access", server.takeRequest().getHeader("Authorization"))
        oauth.complete(callback)
        assertEquals(1, server.requestCount)
        assertEquals("anilist-access", accounts.session(TrackService.ANILIST)?.accessToken)
        assertFalse(oauth.state.value.busy)
    }

    @Test
    fun aniListStillRejectsMissingOrMismatchedState() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("existing"))
        val url = oauth.authorizationUrl(TrackService.ANILIST).toHttpUrl()
        val token = "access_token=untrusted&token_type=Bearer&expires_in=3600"

        oauth.complete("$ANILIST_REDIRECT#$token")
        oauth.complete("$ANILIST_REDIRECT#$token&state=wrong")

        assertEquals(0, server.requestCount)
        assertEquals("existing", accounts.session(TrackService.ANILIST)?.accessToken)
        server.enqueue(MockResponse().setBody("""{"data":{"Viewer":{"name":"Alice"}}}"""))
        oauth.complete("$ANILIST_REDIRECT#$token&state=${url.queryParameter("state")}")
        assertEquals("Alice", accounts.session(TrackService.ANILIST)?.userName)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun exchangesMalCodeWithTheOriginalVerifierThenValidatesTheUser() = runBlocking {
        val url = oauth.authorizationUrl(TrackService.MAL).toHttpUrl()
        server.enqueue(MockResponse().setBody("""{"access_token":"mal-access","refresh_token":"mal-refresh","token_type":"Bearer","expires_in":3600}"""))
        server.enqueue(MockResponse().setBody("""{"name":"Bob"}"""))

        oauth.complete("$MAL_REDIRECT?code=returned-code&state=${url.queryParameter("state")}")

        val request = server.takeRequest()
        val form = ("https://form.test/?" + request.body.readUtf8()).toHttpUrl()
        assertEquals("/token", request.path)
        assertEquals(MAL_CLIENT_ID, form.queryParameter("client_id"))
        assertEquals(MAL_REDIRECT, form.queryParameter("redirect_uri"))
        assertEquals(url.queryParameter("code_challenge"), form.queryParameter("code_verifier"))
        assertEquals("returned-code", form.queryParameter("code"))
        assertNull(form.queryParameter("client_secret"))
        assertEquals("Bearer mal-access", server.takeRequest().getHeader("Authorization"))
        assertEquals("mal-refresh", accounts.session(TrackService.MAL)?.refreshToken)
        assertEquals("Bob", accounts.session(TrackService.MAL)?.userName)
    }

    @Test
    fun wrongStateOrDeniedSignInLeavesTheExistingAccountUntouched() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("existing", userName = "Existing"))
        val url = oauth.authorizationUrl(TrackService.MAL).toHttpUrl()
        oauth.complete("$MAL_REDIRECT?code=untrusted&state=wrong")
        assertEquals(0, server.requestCount)
        oauth.complete("$MAL_REDIRECT?error=access_denied&state=${url.queryParameter("state")}")

        assertEquals(0, server.requestCount)
        assertEquals("existing", accounts.session(TrackService.MAL)?.accessToken)
        assertTrue(oauth.state.value.message.orEmpty().contains("cancelled"))
    }

    @Test
    fun invalidAccountTokenDoesNotReplaceAnExistingConnection() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("existing"))
        server.enqueue(MockResponse().setResponseCode(401).setBody("private provider error"))

        oauth.importToken(TrackService.ANILIST, "rejected")

        assertEquals("existing", accounts.session(TrackService.ANILIST)?.accessToken)
        assertFalse(oauth.state.value.message.orEmpty().contains("private provider error"))
        assertFalse(oauth.state.value.message.orEmpty().contains("rejected"))
    }

    @Test
    fun rejectsSpoofedCallbacksAndDuplicateParameters() {
        val invalid = listOf(
            "https://oauth/mal?code=x&state=y",
            "com.skianime.app://oauth.evil/mal?code=x&state=y",
            "com.skianime.app://user@oauth/mal?code=x&state=y",
            "com.skianime.app://oauth:123/mal?code=x&state=y",
            "com.skianime.app://oauth/mal/extra?code=x&state=y",
            "$MAL_REDIRECT#code=x&state=y",
            "$MAL_REDIRECT?code=x&state=a&state=b",
            "$ANILIST_REDIRECT?state=a#access_token=x&state=a"
        )
        invalid.forEach { assertTrue(it, runCatching { parseAccountCallback(it) }.isFailure) }
    }

    @Test
    fun androidResolvesBothRegisteredCallbacksToSkianime() {
        for (callback in listOf(ANILIST_REDIRECT, MAL_REDIRECT)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(callback)).addCategory(Intent.CATEGORY_BROWSABLE)
            val activities = context.packageManager.queryIntentActivities(intent, 0)
            val activity = activities.firstOrNull { it.activityInfo.name == "com.skianime.app.MainActivity" }?.activityInfo
            assertEquals(callback, ActivityInfo.LAUNCH_SINGLE_TASK, activity?.launchMode)
        }
    }
}
