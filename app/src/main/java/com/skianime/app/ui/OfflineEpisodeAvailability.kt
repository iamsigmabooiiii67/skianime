package com.skianime.app.ui

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.annotation.OptIn
import androidx.media3.common.util.UriUtil
import androidx.media3.common.util.UnstableApi
import com.skianime.app.data.EpisodeSources
import com.skianime.app.data.PlaybackKind
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

internal data class OfflineValidationLimits(
    val maxPlaylistBytes: Int = 1_048_576,
    val maxTotalPlaylistBytes: Int = 8_388_608,
    val maxResources: Int = 20_000,
    val maxDepth: Int = 8,
    val maxUriLength: Int = 16_384
) {
    init {
        require(maxPlaylistBytes > 0 && maxTotalPlaylistBytes > 0)
        require(maxResources > 0 && maxDepth >= 0 && maxUriLength > 0)
    }
}

internal data class OfflineByteRange(val offset: Long, val length: Long) {
    val valid: Boolean get() = offset >= 0 && length > 0 && offset <= Long.MAX_VALUE - length
}

internal data class OfflineHlsReference(
    val url: String,
    val playlist: Boolean = false,
    val range: OfflineByteRange? = null,
    val exactBytes: Int? = null
)

@OptIn(UnstableApi::class)
internal suspend fun isOfflineEpisodeAvailable(
    context: Context,
    source: EpisodeSources,
    limits: OfflineValidationLimits = OfflineValidationLimits()
): Boolean = withContext(Dispatchers.IO) {
    currentCoroutineContext().ensureActive()
    if (source.kind == PlaybackKind.EMBED) return@withContext false
    val signal = CancellationSignal()
    // Binder opens need an Android cancellation signal as well as thread interruption.
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            signal.cancel()
        }
    }
    val inspector = OfflineEpisodeInspector(context, limits, signal)
    try {
        if (!inspector.inspect(OfflineHlsReference(source.url, source.kind == PlaybackKind.HLS))) {
            return@withContext false
        }
        for (subtitle in source.subtitles) {
            currentCoroutineContext().ensureActive()
            if (subtitle.url.isEmpty() && subtitle.embeddedTrack != null) continue
            val playlist = subtitle.format?.lowercase(Locale.ROOT) in setOf("m3u8", "application/x-mpegurl", "application/vnd.apple.mpegurl")
            if (!inspector.inspect(OfflineHlsReference(subtitle.url, playlist))) return@withContext false
        }
        currentCoroutineContext().ensureActive()
        true
    } catch (_: IOException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: SecurityException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: IllegalArgumentException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: URISyntaxException) {
        currentCoroutineContext().ensureActive()
        false
    } catch (_: OperationCanceledException) {
        currentCoroutineContext().ensureActive()
        false
    } finally {
        cancellation.cancel()
    }
}

@OptIn(UnstableApi::class)
private class OfflineEpisodeInspector(
    private val context: Context,
    private val limits: OfflineValidationLimits,
    private val signal: CancellationSignal
) {
    private var checkedResources = 0
    private var playlistBytes = 0
    private val mediaLengths = mutableMapOf<String, Long>()
    private val validatedKeys = mutableSetOf<Pair<String, Int>>()
    private val playlistHeights = mutableMapOf<Uri, Int>()
    private val activePlaylists = mutableSetOf<String>()

    suspend fun inspect(reference: OfflineHlsReference): Boolean = inspectHeight(reference, 0, null) != null

    // A shared playlist can be reached at different depths. Its deepest child must fit on every path.
    private suspend fun inspectHeight(reference: OfflineHlsReference, depth: Int, baseUri: String?): Int? {
        currentCoroutineContext().ensureActive()
        if (depth > limits.maxDepth || ++checkedResources > limits.maxResources) return null
        val uri = localUri(reference.url, baseUri) ?: return null
        val playlist = reference.playlist || (reference.exactBytes == null &&
            uri.lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true)
        if (!playlist) return if (probe(uri, reference)) 0 else null
        if (reference.range != null) return null
        val cachedHeight = playlistHeights[uri]
        if (cachedHeight != null) return cachedHeight.takeIf { it <= limits.maxDepth - depth }
        if (depth == limits.maxDepth || checkedResources == limits.maxResources) return null
        val identity = if (uri.scheme == "file") File(requireNotNull(uri.path)).canonicalPath else uri.toString()
        if (!activePlaylists.add(identity)) return null
        try {
            val contents = readPlaylist(uri) ?: return null
            val references = offlineHlsReferences(uri, contents, limits.maxResources - checkedResources) ?: return null
            var height = 0
            for (child in references) {
                val childHeight = inspectHeight(child, depth + 1, uri.toString()) ?: return null
                height = maxOf(height, childHeight + 1)
            }
            currentCoroutineContext().ensureActive()
            playlistHeights[uri] = height
            return height
        } finally {
            activePlaylists.remove(identity)
        }
    }

    private fun localUri(reference: String, baseUri: String?): Uri? {
        if (reference.isEmpty() || reference.length > limits.maxUriLength || reference.contains("{$") ||
            reference.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
        val relative = URI(reference)
        if (relative.rawFragment != null) return null
        val resolved = if (baseUri == null) reference else UriUtil.resolve(baseUri, reference)
        if (resolved.length > limits.maxUriLength) return null
        val strict = URI(resolved).normalize()
        val scheme = strict.scheme?.lowercase(Locale.ROOT)
        if (strict.isOpaque || strict.rawUserInfo != null || strict.rawFragment != null ||
            strict.rawPath.isNullOrEmpty() || !strict.rawPath.startsWith('/')) return null
        when (scheme) {
            "file" -> if (!strict.rawAuthority.isNullOrEmpty() || strict.rawQuery != null) return null
            "content" -> if (strict.rawAuthority.isNullOrBlank()) return null
            else -> return null
        }
        return Uri.parse(strict.toASCIIString()).normalizeScheme()
    }

    private suspend fun readPlaylist(uri: Uri): String? {
        val coroutineContext = currentCoroutineContext()
        val bytes = read(uri) { input, length ->
            val remaining = minOf(limits.maxPlaylistBytes, limits.maxTotalPlaylistBytes - playlistBytes)
            if (remaining <= 0 || (length != null && length > remaining)) return@read null
            val contents = readOfflinePlaylist(input, remaining) { coroutineContext.ensureActive() } ?: return@read null
            playlistBytes += contents.size
            contents
        } ?: return null
        return bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
    }

    private suspend fun probe(uri: Uri, reference: OfflineHlsReference): Boolean {
        val coroutineContext = currentCoroutineContext()
        val identity = uri.toString()
        val range = reference.range
        if (range != null && !range.valid) return false
        val exact = reference.exactBytes
        if (exact == null) {
            // A successful probe proves presence even when the provider reports an unknown length.
            mediaLengths[identity]?.let { return range == null || it >= range.offset + range.length }
        } else if ((identity to exact) in validatedKeys) return true
        return read(uri) { input, length ->
            // Unknown provider lengths cannot establish that a byte range is present without a full read.
            if (range != null && (length == null || length < range.offset + range.length)) {
                return@read false
            }
            if (exact == null) {
                val present = input.read() >= 0
                coroutineContext.ensureActive()
                if (present) mediaLengths[identity] = length ?: -1L
                return@read present
            }
            if (length != null && length != exact.toLong()) return@read false
            var count = 0
            while (count <= exact) {
                coroutineContext.ensureActive()
                if (input.read() < 0) break
                count++
            }
            coroutineContext.ensureActive()
            if (count == exact) validatedKeys += identity to exact
            count == exact
        } ?: false
    }

    private suspend fun <T> read(uri: Uri, block: (InputStream, Long?) -> T): T? {
        val coroutineContext = currentCoroutineContext()
        return runInterruptible {
            coroutineContext.ensureActive()
            when (uri.scheme) {
                "file" -> {
                    val file = File(requireNotNull(uri.path))
                    if (!file.isFile || !file.canRead()) return@runInterruptible null
                    file.inputStream().use { block(it, file.length()) }
                }
                "content" -> context.contentResolver.openAssetFileDescriptor(uri, "r", signal)?.use { asset ->
                    asset.createInputStream().use { block(it, asset.length.takeIf { size -> size >= 0 }) }
                }
                else -> null
            }
        }
    }
}

internal fun readOfflinePlaylist(input: InputStream, maxBytes: Int, checkActive: () -> Unit): ByteArray? {
    require(maxBytes > 0)
    val output = ByteArrayOutputStream(minOf(maxBytes, 8_192))
    val buffer = ByteArray(minOf(maxBytes, 8_192))
    var count = 0
    while (true) {
        checkActive()
        // Read one byte past the budget to distinguish an exact fit from a truncated playlist.
        val size = minOf(buffer.size.toLong(), maxBytes.toLong() - count + 1).toInt()
        val read = input.read(buffer, 0, size)
        checkActive()
        if (read < 0) return output.toByteArray()
        if (read == 0) {
            val byte = input.read()
            checkActive()
            if (byte < 0) return output.toByteArray()
            if (count == maxBytes) return null
            count++
            output.write(byte)
        } else {
            if (read > maxBytes - count) return null
            count += read
            output.write(buffer, 0, read)
        }
    }
}
