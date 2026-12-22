package com.skianime.app.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@OptIn(UnstableApi::class)
internal suspend fun preloadNextMedia(
    context: Context,
    cache: PlaybackCache,
    source: EpisodeSources,
    relayUrl: String,
    relayToken: String
): Boolean {
    currentCoroutineContext().ensureActive()
    if (source.kind == PlaybackKind.EMBED) return false

    val effectiveRelay = relayUrl.toHttpUrlOrNull()
        ?.toString()
        .orEmpty()

    val lease = cache.acquire()
    try {
        val loaded = try {
            runInterruptible(Dispatchers.IO) {
                val http = mediaHttpDataSourceFactory(source.pageUrl, effectiveRelay, relayToken)
                val factory = lease.factory(DefaultDataSource.Factory(context, http))
                preloadMediaRoute(factory, source, effectiveRelay)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
        currentCoroutineContext().ensureActive()
        if (loaded || effectiveRelay.isBlank()) return loaded
        val directLoaded = try {
            runInterruptible(Dispatchers.IO) {
                val http = mediaHttpDataSourceFactory(source.pageUrl, "", "")
                val factory = lease.factory(DefaultDataSource.Factory(context, http))
                preloadMediaRoute(factory, source, relayUrl = "")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            false
        }
        currentCoroutineContext().ensureActive()
        return directLoaded
    } finally {
        lease.release()
    }
}

@OptIn(UnstableApi::class)
internal fun preloadMediaRoute(
    dataSourceFactory: DataSource.Factory,
    source: EpisodeSources,
    relayUrl: String
): Boolean {
    val routedSource = mediaRelayUrl(source.url, source.pageUrl, relayUrl)
    return when (source.kind) {
        PlaybackKind.PROGRESSIVE -> transfer(
            dataSourceFactory,
            Uri.parse(routedSource),
            PREFETCH_BYTES,
            collect = false
        ).byteCount > 0
        PlaybackKind.HLS -> preloadHls(dataSourceFactory, source.url, source.pageUrl, relayUrl)
        PlaybackKind.EMBED -> false
    }
}

@OptIn(UnstableApi::class)
private fun preloadHls(
    dataSourceFactory: DataSource.Factory,
    sourceUrl: String,
    referer: String,
    relayUrl: String
): Boolean {
    var playlist = loadPlaylist(dataSourceFactory, sourceUrl, referer, relayUrl)
    val master = playlist as? HlsMultivariantPlaylist
    if (master != null) {
        val variant = master.variants.firstOrNull() ?: return false
        playlist = loadPlaylist(dataSourceFactory, variant.url.toString(), referer, relayUrl, master)
    }
    val media = playlist as? HlsMediaPlaylist ?: return false
    val segment = media.segments.firstOrNull { !it.hasGapTag }
        ?: media.trailingParts.firstOrNull { !it.hasGapTag && !it.isPreload }
        ?: return false

    var remaining = PREFETCH_BYTES
    var loaded = 0
    segment.initializationSegment?.let { init ->
        val bytes = preloadSegment(dataSourceFactory, media.baseUri, init, referer, relayUrl, remaining)
        remaining -= bytes
        loaded += bytes
    }
    if (remaining > 0) {
        loaded += preloadSegment(dataSourceFactory, media.baseUri, segment, referer, relayUrl, remaining)
    }
    return loaded > 0
}

@OptIn(UnstableApi::class)
private fun loadPlaylist(
    dataSourceFactory: DataSource.Factory,
    url: String,
    referer: String,
    relayUrl: String,
    master: HlsMultivariantPlaylist? = null
): HlsPlaylist {
    val uri = routedUri(url, referer, relayUrl)
    val response = transfer(
        dataSourceFactory,
        uri,
        PLAYLIST_BYTES + 1,
        collect = true,
        flags = DataSpec.FLAG_ALLOW_GZIP,
        dataSpecLength = C.LENGTH_UNSET.toLong()
    )
    if (response.bytes.size > PLAYLIST_BYTES) throw IOException("HLS playlist exceeds preload limit")
    if (response.bytes.isEmpty()) throw IOException("Empty HLS playlist")
    val parser = master?.let { HlsPlaylistParser(it, null) } ?: HlsPlaylistParser()
    return parser.parse(response.uri, response.bytes.inputStream())
}

@OptIn(UnstableApi::class)
private fun preloadSegment(
    dataSourceFactory: DataSource.Factory,
    baseUri: String,
    segment: HlsMediaPlaylist.SegmentBase,
    referer: String,
    relayUrl: String,
    limit: Int
): Int {
    if (limit <= 0 || segment.byteRangeLength == 0L) return 0
    val url = Uri.parse(UriUtil.resolve(baseUri, segment.url))
    val length = segment.byteRangeLength.takeIf { it > 0L }
        ?.coerceAtMost(limit.toLong())?.toInt() ?: limit
    return transfer(
        dataSourceFactory,
        routedUri(url.toString(), referer, relayUrl),
        length,
        collect = false,
        position = segment.byteRangeOffset.coerceAtLeast(0L)
    ).byteCount
}

@OptIn(UnstableApi::class)
private fun transfer(
    dataSourceFactory: DataSource.Factory,
    uri: Uri,
    limit: Int,
    collect: Boolean,
    position: Long = 0L,
    flags: Int = 0,
    dataSpecLength: Long = limit.toLong()
): TransferResult {
    val dataSource = dataSourceFactory.createDataSource()
    val output = if (collect) ByteArrayOutputStream(limit) else null
    val buffer = ByteArray(READ_BUFFER_BYTES)
    val spec = DataSpec.Builder()
        .setUri(uri)
        .setPosition(position)
        .setLength(dataSpecLength)
        .setFlags(flags)
        .build()
    var count = 0
    var responseUri = uri
    try {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Preload cancelled")
        dataSource.open(spec)
        responseUri = dataSource.uri ?: uri
        while (count < limit) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Preload cancelled")
            val read = dataSource.read(buffer, 0, minOf(buffer.size, limit - count))
            if (read == C.RESULT_END_OF_INPUT) break
            if (read == 0) continue
            output?.write(buffer, 0, read)
            count += read
        }
    } finally {
        dataSource.close()
    }
    return TransferResult(output?.toByteArray() ?: ByteArray(0), responseUri, count)
}

private fun routedUri(url: String, referer: String, relayUrl: String): Uri =
    Uri.parse(mediaRelayUrl(url, referer, relayUrl))

private data class TransferResult(val bytes: ByteArray, val uri: Uri, val byteCount: Int)

private const val PREFETCH_BYTES = 512 * 1024
private const val PLAYLIST_BYTES = 64 * 1024
private const val READ_BUFFER_BYTES = 16 * 1024
