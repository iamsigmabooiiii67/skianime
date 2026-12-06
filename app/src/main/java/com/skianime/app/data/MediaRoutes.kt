package com.skianime.app.data

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

class MediaRoutes(client: OkHttpClient) {
    private val client = client.newBuilder().connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS).callTimeout(3, TimeUnit.SECONDS).build()
    private data class Route(val relay: Boolean, val at: Long)
    private val routes = ConcurrentHashMap<String, Route>()

    suspend fun useRelay(source: EpisodeSources, relay: String, token: String): Boolean {
        if (relay.isBlank() || source.kind == PlaybackKind.EMBED || source.url.toHttpUrlOrNull() == null) return false
        val key = key(source)
        routes[key]?.takeIf { System.nanoTime() - it.at < 180_000_000_000L }?.let { return it.relay }
        val chosen = supervisorScope {
            val direct = async { probe(source, "", "") }
            val routed = async { delay(250); probe(source, relay, token) }
            try {
                val first = select<Pair<Boolean, Boolean>> {
                    direct.onAwait { false to it }
                    routed.onAwait { true to it }
                }
                if (first.second) first.first
                else if (first.first) { direct.await(); false } else routed.await()
            } finally {
                direct.cancel()
                routed.cancel()
            }
        }
        if (routes.size >= 64) routes.clear()
        routes[key] = Route(chosen, System.nanoTime())
        return chosen
    }

    fun invalidate(source: EpisodeSources?) {
        source?.let { routes.remove(key(it)) }
    }

    private suspend fun probe(source: EpisodeSources, relay: String, token: String): Boolean =
        withContext(Dispatchers.IO) {
            sourceResult(3_000) {
                val request = Request.Builder().url(mediaRelayUrl(source.url, source.pageUrl, relay))
                    .header("Referer", source.pageUrl)
                    .header("User-Agent", if (relay.isBlank()) "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36" else SOURCE_PROXY_USER_AGENT)
                    .header("Range", "bytes=0-1023")
                source.pageUrl.toHttpUrlOrNull()?.let { request.header("Origin", "${it.scheme}://${it.host}") }
                if (relay.isNotBlank() && token.isNotBlank()) request.header("Authorization", "Bearer $token")
                client.newCall(request.build()).executeSource().use { response ->
                    if (!response.isSuccessful) throw IOException("Media route HTTP ${response.code}")
                    val prefix = response.peekBody(1024).bytes()
                    when (source.kind) {
                        PlaybackKind.HLS -> prefix.toString(Charsets.UTF_8).trimStart().startsWith("#EXTM3U")
                        PlaybackKind.PROGRESSIVE -> prefix.size >= 12 &&
                            prefix.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp"
                        PlaybackKind.EMBED -> false
                    }
                }
            }.getOrDefault(false)
        }

    private fun key(source: EpisodeSources) = "${source.provider}|${source.audio}|${source.pageUrl.toHttpUrlOrNull()?.host}|" +
        "${source.url.toHttpUrlOrNull()?.host}|${source.kind}"
}
