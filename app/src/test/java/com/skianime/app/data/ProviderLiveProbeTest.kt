package com.skianime.app.data

import android.app.Application
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ProviderLiveProbeTest {
    @Before
    fun requireExplicitLiveProbeOptIn() {
        assumeTrue(
            "Live provider requests require SKIANIME_RUN_LIVE_PROBES=true; use the opt-in workflow",
            System.getenv("SKIANIME_RUN_LIVE_PROBES") == "true"
        )
    }

    @Test
    fun resolvesBorutoEpisode92InBothAudioModes() = runBlocking {
        val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build()
        val zone = AniZoneProvider(client)
        val light = AniLightProvider(client)
        val three = OneTwoThreeAnimeProvider(client)
        val anime = Anime(
            id = 97938, idMal = 34566, titleEnglish = "Boruto: Naruto Next Generations",
            titleRomaji = "BORUTO: NARUTO NEXT GENERATIONS", titleNative = "BORUTO-ボルト- NARUTO NEXT GENERATIONS",
            seasonYear = 2017, episodes = 293, format = "TV"
        )
        val slots = Semaphore(2)
        val results = AudioPreference.entries.flatMap { audio ->
            listOf<Pair<String, suspend () -> EpisodeSources>>(
                "AniZone" to { zone.sources(anime, 92, audio) },
                "AniLight" to { light.sources(anime, 92, audio) },
                "123Anime" to { three.sources(anime, 92, audio) }
            ).map { (name, call) ->
                async {
                    slots.withPermit {
                        val start = System.nanoTime()
                        val result = sourceResult(12_000) {
                            call().also { source -> verifyMedia(client, source) }
                        }
                        val ms = (System.nanoTime() - start) / 1_000_000
                        val source = result.getOrNull()
                        val outcome = if (source != null) {
                            "${source.kind}, ${source.subtitles.size} subtitles, host=${java.net.URI(source.url).host}"
                        } else result.exceptionOrNull()?.message.orEmpty().replace(Regex("https?://\\S+"), "[URL]")
                        println("LIVE $name ${audio.label} ep92 ${ms}ms: $outcome")
                        audio to (source != null && source.kind != PlaybackKind.EMBED && source.audio == audio)
                    }
                }
            }
        }.awaitAll()
        for (audio in AudioPreference.entries) {
            assertTrue("No direct ${audio.label} source resolved for Boruto 92", results.any { it.first == audio && it.second })
        }
    }

    private fun verifyMedia(client: OkHttpClient, source: EpisodeSources) {
        val request = Request.Builder().url(source.url)
            .header("Referer", source.pageUrl)
            .header("User-Agent", "Mozilla/5.0")
            .header("Range", "bytes=0-1023")
            .build()
        client.newCall(request).executeSource().use { response ->
            check(response.isSuccessful) { "Media HTTP ${response.code}" }
            val body = response.peekBody(1024).bytes()
            when (source.kind) {
                PlaybackKind.HLS -> check(body.toString(Charsets.UTF_8).trimStart().startsWith("#EXTM3U")) {
                    "Source did not return an HLS playlist"
                }
                PlaybackKind.PROGRESSIVE -> check(body.size >= 12 && body.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp") {
                    "Source did not return MP4 media"
                }
                PlaybackKind.EMBED -> error("Source requires a web player")
            }
        }
    }
}
