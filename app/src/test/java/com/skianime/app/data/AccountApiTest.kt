package com.skianime.app.data

import android.app.Application
import android.content.Context
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AccountApiTest {
    private val server = MockWebServer()
    private lateinit var accounts: AccountStore
    private lateinit var mal: MalApi
    private lateinit var anilist: AniListApi
    private val now = 10_000_000L

    @Before
    fun setUp() {
        server.start()
        val context = RuntimeEnvironment.getApplication()
        File(context.noBackupFilesDir, "accounts.enc").delete()
        context.getSharedPreferences("skianime_settings", Context.MODE_PRIVATE).edit().clear().commit()
        accounts = testAccounts(context)
        val settings = SettingsStore(context, accounts)
        val client = OkHttpClient.Builder().callTimeout(4, TimeUnit.SECONDS).build()
        val tokens = MalTokenClient(client, server.url("/token").toString()) { now }
        mal = MalApi(client, settings, tokens, server.url("/v2/").toString()) { now }
        anilist = AniListApi(client, settings, server.url("/graphql").toString())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun cachedDetailIsReadableOfflineAcrossApiInstances() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val cache = context.cacheDir.resolve("test-details")
        val endpoint = server.url("/graphql").toString()
        fun api() = AniListApi(OkHttpClient(), SettingsStore(context, accounts), endpoint, cache)
        server.enqueue(MockResponse().setBody("""{"data":{"Media":{"id":42,"idMal":13,"title":{"english":"Example"}}}}"""))
        assertEquals("Example", api().media(42).displayTitle)
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(13, api().media(42).idMal)
    }

    @Test
    fun calendarReadsBeyondFiftyWithoutLoadingDetailFields() = runBlocking {
        for (page in 1..2) {
            val entries = (if (page == 1) 1..50 else 50..51).joinToString(",") {
                """{"episode":$it,"airingAt":123,"media":{"id":42}}"""
            }
            server.enqueue(MockResponse().setBody("""{"data":{"Page":{
                "pageInfo":{"currentPage":$page,"hasNextPage":${page == 1}},"airingSchedules":[$entries]}}}"""))
        }
        assertEquals((1..51).toList(), anilist.schedule(100, 200).map { it.episode })
        for (page in 1..2) {
            val body = JSONObject(server.takeRequest().body.readUtf8())
            val query = body.getString("query")
            assertFalse(query.contains("recommendations"))
            assertFalse(query.contains("relations"))
            assertTrue(query.contains("hasNextPage"))
            val variables = body.getJSONObject("variables")
            assertEquals(page, variables.getInt("page"))
            assertEquals(100, variables.getInt("start"))
            assertEquals(200, variables.getInt("end"))
        }
    }

    @Test
    fun trackedPagesKeepMalIdsAndOnlyNotifyPreviouslyScheduledFinales() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("fixture", "", 0, "Viewer"))
        server.enqueue(MockResponse().setBody("""{"data":{"Viewer":{"id":7}}}"""))
        for (page in 1..2) {
            server.enqueue(MockResponse().setBody("""{"data":{"Page":{
                "pageInfo":{"currentPage":$page,"hasNextPage":${page == 1}},
                "mediaList":[{"progress":11,"media":{"id":$page,"idMal":${page + 10},"episodes":12,"status":"FINISHED"}}]}}}"""))
        }
        val entries = anilist.trackedAiring()
        assertEquals(listOf(11, 12), entries.map { it.idMal })
        server.takeRequest()
        for (page in 1..2) {
            val request = server.takeRequest()
            assertEquals("Bearer fixture", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertTrue(body.getString("query").contains("idMal"))
            assertEquals(page, body.getJSONObject("variables").getInt("page"))
        }
        val last = entries.last()
        assertNull(last.latestAired(0, 0, 1000))
        assertNull(last.latestAired(12, 2000, 1000))
        assertNull(last.latestAired(11, 900, 1000))
        assertEquals(12, last.latestAired(12, 900, 1000))
    }

    @Test
    fun refreshesExpiredMalTokenAndPersistsRotatedTokens() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("old", "refresh", now - 1, "Bob"))
        server.enqueue(MockResponse().setBody(tokenResponse))
        server.enqueue(MockResponse().setBody("""{"name":"Bob"}"""))

        assertEquals("Bob", mal.viewerName())

        val refresh = server.takeRequest()
        val form = ("https://form.test/?" + refresh.body.readUtf8()).toHttpUrl()
        assertEquals("refresh_token", form.queryParameter("grant_type"))
        assertEquals("refresh", form.queryParameter("refresh_token"))
        assertNull(form.queryParameter("client_secret"))
        assertEquals("Bearer renewed", server.takeRequest().getHeader("Authorization"))
        assertEquals("rotated", accounts.session(TrackService.MAL)?.refreshToken)
        assertEquals("Bob", accounts.session(TrackService.MAL)?.userName)
        assertEquals(now + 3_600_000, accounts.session(TrackService.MAL)?.expiresAt)
    }

    @Test
    fun refreshesAfterUnauthorizedOnlyOnce() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("old", "refresh"))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody(tokenResponse))
        server.enqueue(MockResponse().setResponseCode(401))

        val failure = runCatching { mal.viewerName() }.exceptionOrNull()

        assertTrue(failure is AccountHttpException)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun simultaneousRequestsShareOneRefresh() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("old", "refresh", now - 1))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = if (request.path == "/token") {
                MockResponse().setBody(tokenResponse)
            } else MockResponse().setBody("""{"name":"Bob"}""")
        }
        val first = async(Dispatchers.IO) { mal.viewerName() }
        val second = async(Dispatchers.IO) { mal.viewerName() }
        assertEquals("Bob", first.await())
        assertEquals("Bob", second.await())
        assertEquals(1, List(3) { server.takeRequest() }.count { it.path == "/token" })
    }

    @Test
    fun disconnectDuringRefreshDoesNotRecreateTheAccount() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("old", "refresh", now - 1))
        val requested = CountDownLatch(1)
        val finish = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requested.countDown()
                return if (finish.await(3, TimeUnit.SECONDS)) MockResponse().setBody(tokenResponse)
                else MockResponse().setResponseCode(500)
            }
        }
        val request = async(Dispatchers.IO) { runCatching { mal.viewerName() } }
        assertTrue(requested.await(3, TimeUnit.SECONDS))
        accounts.save(TrackService.MAL, null)
        finish.countDown()

        assertTrue(request.await().isFailure)
        assertNull(accounts.session(TrackService.MAL))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun changingTrackingStatusOmitsProgressForBothServices() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani"))
        accounts.save(TrackService.MAL, AccountSession("mal"))
        server.enqueue(MockResponse().setBody("""{"data":{}}"""))
        server.enqueue(MockResponse().setBody("{}"))

        anilist.saveEntry(1, TrackStatus.PAUSED)
        mal.update(1, TrackStatus.PAUSED)

        val ani = JSONObject(server.takeRequest().body.readUtf8())
        assertFalse(ani.getJSONObject("variables").has("progress"))
        assertFalse(ani.getString("query").contains("progress:"))
        val form = ("https://form.test/?" + server.takeRequest().body.readUtf8()).toHttpUrl()
        assertNull(form.queryParameter("num_watched_episodes"))
        assertEquals("on_hold", form.queryParameter("status"))
        assertNull(trackingProgress(Anime(1, episodes = 24), TrackStatus.WATCHING))
        assertNull(trackingProgress(Anime(1), TrackStatus.COMPLETED))
        assertEquals(24, trackingProgress(Anime(1, episodes = 24), TrackStatus.COMPLETED))
    }

    @Test
    fun completingAKnownSeriesSendsItsEpisodeCount() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani"))
        accounts.save(TrackService.MAL, AccountSession("mal"))
        server.enqueue(MockResponse().setBody("""{"data":{}}"""))
        server.enqueue(MockResponse().setBody("{}"))
        anilist.saveEntry(1, TrackStatus.COMPLETED, 24)
        mal.update(1, TrackStatus.COMPLETED, 24)
        assertEquals(24, JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("variables").getInt("progress"))
        val form = ("https://form.test/?" + server.takeRequest().body.readUtf8()).toHttpUrl()
        assertEquals("24", form.queryParameter("num_watched_episodes"))
    }

    @Test
    fun publicBrowsingDoesNotSendAnExpiredAccountToken() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("expired-token", expiresAt = 1))
        server.enqueue(MockResponse().setBody("""{"data":{"Page":{"media":[]}}}"""))
        assertTrue(anilist.search("Test").isEmpty())
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun automaticAniListSyncAddsWatchingWithoutInventingCompletedEpisodes() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani", userName = "Alice"))
        server.enqueue(MockResponse().setBody("""{"data":{"Media":{"id":42,"episodes":12,"mediaListEntry":null}}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{}}"""))

        anilist.syncWatch(42, null, 12, "alice")

        assertEquals("Bearer ani", server.takeRequest().getHeader("Authorization"))
        val variables = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("variables")
        assertEquals(42, variables.getInt("mediaId"))
        assertEquals("CURRENT", variables.getString("status"))
        assertEquals(0, variables.getInt("progress"))
    }

    @Test
    fun automaticSyncNeverLowersEitherServicesRemoteProgress() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani", userName = "Alice"))
        accounts.save(TrackService.MAL, AccountSession("mal", userName = "Bob"))
        server.enqueue(MockResponse().setBody("""{"data":{"Media":{"id":42,"episodes":12,"mediaListEntry":{"progress":8,"status":"PAUSED"}}}}"""))
        server.enqueue(MockResponse().setBody("""{"data":{}}"""))
        anilist.syncWatch(42, 3, 12, "alice")
        server.takeRequest()
        val variables = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("variables")
        assertEquals(8, variables.getInt("progress"))
        assertEquals("CURRENT", variables.getString("status"))

        server.enqueue(MockResponse().setBody("""{"id":52,"num_episodes":12,"my_list_status":{"num_episodes_watched":8,"status":"on_hold"}}"""))
        server.enqueue(MockResponse().setBody("{}"))
        mal.syncWatch(52, 3, 12, "bob")
        assertEquals("/v2/anime/52?fields=my_list_status,num_episodes", server.takeRequest().path)
        val form = ("https://form.test/?" + server.takeRequest().body.readUtf8()).toHttpUrl()
        assertEquals("8", form.queryParameter("num_watched_episodes"))
        assertEquals("watching", form.queryParameter("status"))
    }

    @Test
    fun automaticSyncPreservesCompletedAndRewatchingLists() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani", userName = "Alice"))
        accounts.save(TrackService.MAL, AccountSession("mal", userName = "Bob"))
        server.enqueue(MockResponse().setBody("""{"data":{"Media":{"id":42,"episodes":12,"mediaListEntry":{"progress":12,"status":"COMPLETED"}}}}"""))
        anilist.syncWatch(42, 2, 12, "alice")
        server.enqueue(MockResponse().setBody("""{"data":{"Media":{"id":42,"episodes":12,"mediaListEntry":{"progress":2,"status":"REPEATING"}}}}"""))
        anilist.syncWatch(42, 3, 12, "alice")
        server.enqueue(MockResponse().setBody("""{"id":52,"num_episodes":12,"my_list_status":{"num_episodes_watched":2,"status":"watching","is_rewatching":true}}"""))
        mal.syncWatch(52, 3, 12, "bob")

        assertEquals(3, server.requestCount)
    }

    @Test
    fun automaticMalSyncRenewsAfterUnauthorizedAndMarksCompleted() = runBlocking {
        accounts.save(TrackService.MAL, AccountSession("old", "refresh", userName = "Bob"))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setBody(tokenResponse))
        server.enqueue(MockResponse().setBody("""{"id":52,"num_episodes":12,"my_list_status":{"num_episodes_watched":11,"status":"watching"}}"""))
        server.enqueue(MockResponse().setBody("{}"))

        mal.syncWatch(52, 12, 12, "bob")

        assertEquals("Bearer old", server.takeRequest().getHeader("Authorization"))
        assertEquals("/token", server.takeRequest().path)
        assertEquals("Bearer renewed", server.takeRequest().getHeader("Authorization"))
        val update = server.takeRequest()
        assertEquals("Bearer renewed", update.getHeader("Authorization"))
        val form = ("https://form.test/?" + update.body.readUtf8()).toHttpUrl()
        assertEquals("12", form.queryParameter("num_watched_episodes"))
        assertEquals("completed", form.queryParameter("status"))
    }

    @Test
    fun automaticSyncStopsIfTheAccountChangesDuringTheRead() = runBlocking {
        accounts.save(TrackService.ANILIST, AccountSession("ani", userName = "Alice"))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                accounts.save(TrackService.ANILIST, null)
                return MockResponse().setBody("""{"data":{"Media":{"id":42,"episodes":12}}}""")
            }
        }

        val failure = runCatching { anilist.syncWatch(42, 3, 12, "alice") }.exceptionOrNull()

        assertEquals("Account changed.", failure?.message)
        assertEquals(1, server.requestCount)
        assertNull(accounts.session(TrackService.ANILIST))
    }

    private val tokenResponse = """{"access_token":"renewed","refresh_token":"rotated","token_type":"Bearer","expires_in":3600}"""
}
