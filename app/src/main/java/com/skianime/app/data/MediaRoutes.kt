package com.skianime.app.data

import java.io.IOException
import java.security.MessageDigest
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
    private data class Route(val relay: Boolean, val at: Long, val sourceKey: String)
    private val routes = ConcurrentHashMap<String, Route>()
    private val cacheLock = Any()
    private var cacheEpoch = 0L

    suspend fun checkAvailable(source: EpisodeSources, relay: String, token: String): Boolean? {
        if (source.kind == PlaybackKind.EMBED || source.url.toHttpUrlOrNull() == null) return null
        val sourceFingerprint = sourceFingerprint(source)
        val relayValue = relay.trim()
        val relayKey = relayValue.toHttpUrlOrNull()?.toString() ?: relayValue
        val key = routeKey(sourceFingerprint, relayKey, token)
        val epoch: Long
        synchronized(cacheLock) {
            epoch = cacheEpoch
            routes[key]?.takeIf { System.nanoTime() - it.at < ROUTE_CACHE_TTL_NS }?.let {
                return it.relay
            }
        }

        val relayTarget = relayValue.toHttpUrlOrNull()
            ?.toString()
            ?.takeIf { mediaRelayUrl(source.url, source.pageUrl, it) != source.url }
        if (relayTarget == null) {
            if (!probe(source, "", "")) return null
            cacheRoute(epoch, key, sourceFingerprint, false)
            return false
        }
        val chosen = supervisorScope {
            val direct = async { probe(source, "", "") }
            val routed = async { delay(RELAY_PROBE_DELAY_MS); probe(source, relayTarget, token) }
            try {
                val (viaRelay, available) = select {
                    direct.onAwait { false to it }
                    routed.onAwait { true to it }
                }
                when {
                    available -> viaRelay
                    viaRelay && direct.await() -> false
                    !viaRelay && routed.await() -> true
                    else -> null
                }
            } finally {
                direct.cancel()
                routed.cancel()
            }
        }
        if (chosen != null) cacheRoute(epoch, key, sourceFingerprint, chosen)
        return chosen
    }

    suspend fun useRelay(source: EpisodeSources, relay: String, token: String): Boolean =
        if (relay.isBlank() || source.kind == PlaybackKind.EMBED || source.url.toHttpUrlOrNull() == null) {
            false
        } else {
            checkAvailable(source, relay, token) ?: false
        }

    private fun cacheRoute(epoch: Long, key: String, sourceKey: String, relay: Boolean) {
        synchronized(cacheLock) {
            if (cacheEpoch != epoch) return
            val now = System.nanoTime()
            routes.entries.toList().forEach { (candidateKey, route) ->
                if (now - route.at >= ROUTE_CACHE_TTL_NS) routes.remove(candidateKey, route)
            }
            if (routes.size >= MAX_CACHED_ROUTES) {
                routes.entries.minByOrNull { it.value.at }?.let { oldest ->
                    routes.remove(oldest.key, oldest.value)
                }
            }
            routes[key] = Route(relay, now, sourceKey)
        }
    }

    fun invalidate(source: EpisodeSources?) {
        source ?: return
        val sourceFingerprint = sourceFingerprint(source)
        synchronized(cacheLock) {
            cacheEpoch++
            routes.entries.toList().forEach { (key, route) ->
                if (route.sourceKey == sourceFingerprint) routes.remove(key, route)
            }
        }
    }

    private suspend fun probe(source: EpisodeSources, relay: String, token: String): Boolean =
        withContext(Dispatchers.IO) {
            sourceResult(3_000) {
                val url = mediaRelayUrl(source.url, source.pageUrl, relay)
                val request = Request.Builder().url(url)
                    .header("Range", "bytes=0-1023")
                val transport = client.withMediaRequestHeaders(source.pageUrl, relay, token)
                transport.newCall(request.build()).executeSource().use { response ->
                    if (!response.isSuccessful) throw IOException("Media route HTTP ${response.code}")
                    val prefix = response.peekBody(1024).bytes()
                    when (source.kind) {
                        PlaybackKind.HLS -> prefix.toString(Charsets.UTF_8).trimStart()
                            .removePrefix("\uFEFF").trimStart().startsWith("#EXTM3U")
                        PlaybackKind.PROGRESSIVE -> prefix.size >= 12 &&
                            prefix.copyOfRange(4, 8).toString(Charsets.US_ASCII) == "ftyp"
                        PlaybackKind.EMBED -> false
                    }
                }
            }.getOrDefault(false)
        }

    private fun sourceFingerprint(source: EpisodeSources): String = fingerprint(
        listOf(
            source.provider.orEmpty(), source.audio?.name.orEmpty(), source.pageUrl,
            source.url, source.kind.name
        ).joinToString("\u0000")
    )

    private fun routeKey(sourceKey: String, relay: String, token: String): String =
        fingerprint("$sourceKey\u0000$relay\u0000$token")

    private fun fingerprint(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            bytes.forEach { byte ->
                val unsigned = byte.toInt() and 0xff
                append(HEX[unsigned ushr 4])
                append(HEX[unsigned and 0x0f])
            }
        }
    }

    private companion object {
        const val ROUTE_CACHE_TTL_NS = 180_000_000_000L
        const val RELAY_PROBE_DELAY_MS = 250L
        const val MAX_CACHED_ROUTES = 64
        const val HEX = "0123456789abcdef"
    }
}
