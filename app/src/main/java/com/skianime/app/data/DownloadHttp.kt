package com.skianime.app.data

import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal data class DownloadRange(val offset: Long, val length: Long)
internal class DownloadEntityChanged : IOException("Media changed; restarting this file safely")

internal class DownloadHttp(
    private val client: OkHttpClient,
    relayUrl: String,
    private val relayToken: String
) {
    private val relay = relayUrl.takeIf { it.isNotBlank() }?.toHttpUrl()
    private var bypassRelay = false

    fun originalUrl(url: String): String {
        return directMediaUrl(url, relay?.toString().orEmpty())
    }

    suspend fun text(url: String, referer: String): String = read(url, referer) { response ->
        val source = response.body?.source() ?: throw IOException("Empty response")
        source.request(MAX_TEXT_BYTES + 1)
        if (source.buffer.size > MAX_TEXT_BYTES) throw IOException("Playlist or subtitles are too large")
        source.readUtf8()
    }

    suspend fun copy(
        url: String,
        referer: String,
        range: DownloadRange?,
        output: () -> OutputStream,
        onBytes: suspend (Long, Long) -> Unit
    ): Long = read(url, referer, range) { response ->
        val body = response.body ?: throw IOException("Empty download")
        val length = range?.length ?: body.contentLength()
        body.byteStream().use { input ->
            if (range != null && response.code == 200) {
                var remaining = range.offset
                val scratch = ByteArray(16 * 1024)
                while (remaining > 0) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(scratch, 0, minOf(remaining, scratch.size.toLong()).toInt())
                    if (count < 0) throw EOFException("Stream ended before the requested range")
                    remaining -= count
                }
            } else if (range != null) {
                val start = response.header("Content-Range")?.substringAfter("bytes ")
                    ?.substringBefore('-')?.toLongOrNull()
                if (start != range.offset) throw IOException("Server returned the wrong byte range")
            }
            output().use { out ->
                val buffer = ByteArray(32 * 1024)
                var copied = 0L
                var lastUpdate = 0L
                while (length < 0 || copied < length) {
                    currentCoroutineContext().ensureActive()
                    val wanted = if (length < 0) buffer.size
                    else minOf(buffer.size.toLong(), length - copied).toInt()
                    val count = input.read(buffer, 0, wanted)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    copied += count
                    val now = System.nanoTime()
                    if (now - lastUpdate >= 500_000_000L) {
                        onBytes(copied, length)
                        lastUpdate = now
                    }
                }
                if (copied == 0L || (length >= 0 && copied != length)) {
                    throw EOFException("Download ended early")
                }
                onBytes(copied, length)
                copied
            }
        }
    }

    suspend fun copyResumable(
        url: String,
        referer: String,
        range: DownloadRange?,
        previous: SavedResource?,
        actualSize: Long,
        output: (Boolean) -> OutputStream,
        onHeaders: (SavedResource) -> Unit,
        onBytes: suspend (Long, Long) -> Unit
    ): Long {
        val offset = actualSize.takeIf { it > 0 && previous?.validator != null && previous.complete == false &&
            (range == null || it < range.length) && (previous.total < 0 || it < previous.total) } ?: 0L
        val remaining = range?.length?.minus(offset) ?: -1L
        val requestRange = if (offset > 0 || range != null) DownloadRange((range?.offset ?: 0L) + offset, remaining) else null
        return read(url, referer, requestRange, ifRange = previous?.validator?.takeIf { offset > 0 }, retryBodyFailure = false) { response ->
            val body = response.body ?: throw IOException("Empty download")
            val append = offset > 0 && response.code == 206
            if (response.code == 206) {
                val requested = requestRange ?: throw DownloadEntityChanged()
                val match = response.header("Content-Range")?.let { CONTENT_RANGE.matchEntire(it) }
                    ?: throw DownloadEntityChanged()
                val (start, end, size) = match.destructured
                val first = start.toLongOrNull() ?: throw DownloadEntityChanged()
                val last = end.toLongOrNull() ?: throw DownloadEntityChanged()
                val full = size.toLongOrNull() ?: throw DownloadEntityChanged()
                if (first != requested.offset || last < first || last >= full ||
                    (requested.length > 0 && last - first + 1 != requested.length) ||
                    (range == null && last != full - 1) ||
                    (body.contentLength() >= 0 && body.contentLength() != last - first + 1)) throw DownloadEntityChanged()
                if (append) {
                    val prior = previous ?: throw DownloadEntityChanged()
                    val validator = if (prior.etag?.startsWith("W/") == false) response.header("ETag") else response.header("Last-Modified")
                    if (validator != prior.validator ||
                        (range == null && prior.total >= 0 && prior.total != full)) throw DownloadEntityChanged()
                }
            }
            val kept = if (append) offset else 0L
            val length = range?.length?.minus(kept) ?: body.contentLength()
            val total = if (length < 0) -1L else kept + length
            val saved = SavedResource(previous?.uri.orEmpty(), kept, total, response.header("ETag"), response.header("Last-Modified"))
            body.byteStream().use { input ->
                if (range != null && response.code == 200 && range.offset > 0) {
                    var skip = range.offset
                    val scratch = ByteArray(16 * 1024)
                    while (skip > 0) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(scratch, 0, minOf(skip, scratch.size.toLong()).toInt())
                        if (count < 0) throw EOFException("Media ended before the requested range")
                        skip -= count
                    }
                }
                output(append).use { out ->
                    onHeaders(saved)
                    val buffer = ByteArray(32 * 1024)
                    var copied = 0L
                    var updated = 0L
                    while (length < 0 || copied < length) {
                        currentCoroutineContext().ensureActive()
                        val wanted = if (length < 0) buffer.size else minOf(buffer.size.toLong(), length - copied).toInt()
                        val count = input.read(buffer, 0, wanted)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                        copied += count
                        val now = System.nanoTime()
                        if (now - updated >= 500_000_000L) { onBytes(kept + copied, total); updated = now }
                    }
                    if (copied == 0L || (length >= 0 && copied != length)) throw EOFException("Download ended early")
                    onBytes(kept + copied, total)
                    kept + copied
                }
            }
        }
    }

    suspend fun unchanged(url: String, referer: String, range: DownloadRange?, previous: SavedResource): Boolean {
        val validator = previous.validator ?: return false
        return try {
            read(url, referer, DownloadRange(range?.offset ?: 0L, 1), ifRange = validator) { response ->
                val match = response.header("Content-Range")?.let { CONTENT_RANGE.matchEntire(it) }
                val actualValidator = if (previous.etag?.startsWith("W/") == false) response.header("ETag") else response.header("Last-Modified")
                response.code == 206 && actualValidator == validator && match != null &&
                    match.groupValues[1].toLongOrNull() == (range?.offset ?: 0L) &&
                    match.groupValues[2] == match.groupValues[1] &&
                    (range != null || match.groupValues[3].toLongOrNull() == previous.bytes)
            }
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            false
        }
    }

    private suspend fun <T> read(
        url: String,
        referer: String,
        range: DownloadRange? = null,
        ifRange: String? = null,
        retryBodyFailure: Boolean = true,
        consume: suspend (Response) -> T
    ): T {
        currentCoroutineContext().ensureActive()
        val upstream = originalUrl(url)
        if (relay != null && !bypassRelay) {
            val routed = mediaRelayUrl(upstream, referer, relay.toString())
            var consumed = false
            try {
                return fetch(routed, referer, range, ifRange, useRelay = true) { response ->
                    consumed = true
                    consume(response)
                }
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                bypassRelay = true
                if (failure is DownloadEntityChanged) throw failure
                if (consumed && !retryBodyFailure) throw IOException("Transfer interrupted; partial download retained")
            }
        }
        return fetch(upstream, referer, range, ifRange, useRelay = false, consume)
    }

    private suspend fun <T> fetch(
        url: String,
        referer: String,
        range: DownloadRange?,
        ifRange: String?,
        useRelay: Boolean,
        consume: suspend (Response) -> T
    ): T {
        val request = Request.Builder().url(url)
            .header("User-Agent", if (useRelay) SOURCE_PROXY_USER_AGENT else MEDIA_USER_AGENT)
            .header("Accept", "*/*")
        if (referer.isNotBlank()) {
            request.header("Referer", referer)
            val page = referer.toHttpUrl()
            request.header("Origin", "${page.scheme}://${page.host}")
        }
        if (useRelay && relayToken.isNotBlank()) request.header("Authorization", "Bearer $relayToken")
        range?.let { request.header("Range", if (it.length < 0) "bytes=${it.offset}-" else "bytes=${it.offset}-${it.offset + it.length - 1}") }
        ifRange?.let { request.header("If-Range", it) }
        return client.newCall(request.build()).executeSource().use { response ->
            if (response.code == 416) throw DownloadEntityChanged()
            if (!response.isSuccessful) throw IOException("Download HTTP ${response.code}")
            consume(response)
        }
    }

    private companion object {
        val CONTENT_RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")
        const val MAX_TEXT_BYTES = 4L * 1024 * 1024
        const val MEDIA_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/139.0.0.0 Safari/537.36"
    }
}
