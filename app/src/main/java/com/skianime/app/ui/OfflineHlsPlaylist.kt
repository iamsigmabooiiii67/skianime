package com.skianime.app.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private data class OfflineHlsAttribute(val value: String, val quoted: Boolean)

private val playlistUriTags = setOf(
    "#EXT-X-MEDIA", "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-IMAGE-STREAM-INF", "#EXT-X-RENDITION-REPORT"
)
private val requiredUriTags = setOf(
    "#EXT-X-MAP", "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-IMAGE-STREAM-INF", "#EXT-X-PART", "#EXT-X-RENDITION-REPORT"
)
private val attributeTags = playlistUriTags + requiredUriTags + setOf(
    "#EXT-X-KEY", "#EXT-X-SESSION-KEY", "#EXT-X-SESSION-DATA", "#EXT-X-STREAM-INF", "#EXT-X-DATERANGE"
)
private val uriAttribute = Regex("(?:^|,)\\s*(?:[A-Z0-9]+-)*URI\\b")
private val encryptionIv = Regex("0[xX][0-9a-fA-F]{1,32}")

@OptIn(UnstableApi::class)
internal suspend fun offlineHlsReferences(
    uri: Uri,
    contents: String,
    maxReferences: Int
): List<OfflineHlsReference>? {
    val references = mutableListOf<OfflineHlsReference>()
    var header = false
    var pendingPlaylist: Boolean? = null
    var pendingRange: OfflineByteRange? = null
    var implicitOffset = false
    var previousRangeUrl: String? = null
    var previousRangeEnd: Long? = null
    var ended = false
    for (line in contents.lineSequence()) {
        currentCoroutineContext().ensureActive()
        val value = line.trim()
        if (value.isEmpty()) continue
        if (!header) {
            if (value != "#EXTM3U") return null
            header = true
            continue
        }
        if (!value.startsWith('#')) {
            val playlist = pendingPlaylist ?: return null
            if (ended) return null
            val range = pendingRange?.let { parsed ->
                if (playlist) return null
                if (!implicitOffset) return@let parsed
                if (previousRangeUrl != value) return null
                parsed.copy(offset = previousRangeEnd ?: return null).takeIf { it.valid } ?: return null
            }
            references += OfflineHlsReference(value, playlist, range)
            previousRangeUrl = value
            previousRangeEnd = range?.let { it.offset + it.length }
            pendingPlaylist = null
            pendingRange = null
        } else {
            val tag = value.substringBefore(':')
            val payload = value.substringAfter(':', "")
            when (tag) {
                "#EXTM3U", "#EXT-X-GAP", "#EXT-X-SKIP", "#EXT-X-PRELOAD-HINT", "#EXT-X-DEFINE",
                "#EXT-X-CONTENT-STEERING" -> return null
                "#EXT-X-ENDLIST" -> {
                    if (value != tag || pendingPlaylist != null || pendingRange != null) return null
                    ended = true
                }
                "#EXTINF" -> {
                    val duration = payload.substringBefore(',').toDoubleOrNull() ?: return null
                    if (pendingPlaylist != null || ended || !duration.isFinite() || duration <= 0) return null
                    pendingPlaylist = false
                }
                "#EXT-X-STREAM-INF" -> {
                    if (pendingPlaylist != null || ended) return null
                    pendingPlaylist = true
                }
                "#EXT-X-BYTERANGE" -> {
                    if (pendingRange != null || ended) return null
                    pendingRange = offlineHlsByteRange(payload) ?: return null
                    implicitOffset = '@' !in payload
                }
            }
            if (tag !in attributeTags && !uriAttribute.containsMatchIn(payload)) continue
            val attributes = offlineHlsAttributes(payload) ?: return null
            if (attributes.keys.any { it.endsWith("-URI") || it == "X-ASSET-LIST" }) return null
            val target = attributes["URI"]
            if (target != null && (!target.quoted || target.value.isBlank() || ended)) return null
            if (target == null && tag in requiredUriTags) return null
            var exactBytes: Int? = null
            var range: OfflineByteRange? = null
            when (tag) {
                "#EXT-X-STREAM-INF" -> if (target != null) return null
                "#EXT-X-MAP", "#EXT-X-PART" -> attributes["BYTERANGE"]?.let {
                    if (!it.quoted) return null
                    if (tag == "#EXT-X-PART" && '@' !in it.value) return null
                    range = offlineHlsByteRange(it.value) ?: return null
                }
                "#EXT-X-KEY", "#EXT-X-SESSION-KEY" -> {
                    when (attributes["METHOD"]?.value) {
                        "NONE" -> if (tag == "#EXT-X-SESSION-KEY" || target != null) return null
                        "AES-128" -> {
                            if (target == null || attributes["KEYFORMAT"]?.value?.let { it != "identity" } == true) {
                                return null
                            }
                            if (attributes["IV"]?.value?.let { !encryptionIv.matches(it) } == true) return null
                            exactBytes = 16
                        }
                        else -> return null
                    }
                }
                "#EXT-X-MEDIA" -> when (attributes["TYPE"]?.value) {
                    "SUBTITLES" -> if (target == null) return null
                    "CLOSED-CAPTIONS" -> if (target != null) return null
                    "AUDIO", "VIDEO" -> Unit
                    else -> return null
                }
            }
            if (target != null) {
                references += OfflineHlsReference(target.value, tag in playlistUriTags, range, exactBytes)
            }
        }
        if (references.size > maxReferences) return null
    }
    if (!header || pendingPlaylist != null || pendingRange != null || references.isEmpty()) return null
    currentCoroutineContext().ensureActive()
    val parsed = contents.byteInputStream().use { HlsPlaylistParser().parse(uri, it) }
    currentCoroutineContext().ensureActive()
    when (parsed) {
        is HlsMultivariantPlaylist -> if (parsed.variants.isEmpty()) return null
        is HlsMediaPlaylist -> {
            if (!parsed.hasEndTag || parsed.segments.isEmpty() || parsed.targetDurationUs <= 0 ||
                parsed.protectionSchemes != null) return null
            val seen by lazy(LazyThreadSafetyMode.NONE) { references.toMutableSet() }
            for (segment in parsed.segments) {
                currentCoroutineContext().ensureActive()
                if (segment.hasGapTag) return null
                if (segment.initializationSegment == null && segment.byteRangeLength <= 0) continue
                for (part in listOfNotNull(segment.initializationSegment, segment)) {
                    if (part.byteRangeLength <= 0) continue
                    val range = OfflineByteRange(part.byteRangeOffset, part.byteRangeLength)
                    if (!range.valid) return null
                    val reference = OfflineHlsReference(part.url, range = range)
                    if (seen.add(reference)) references += reference
                    if (references.size > maxReferences) return null
                }
            }
        }
        else -> return null
    }
    return references
}

private fun offlineHlsByteRange(value: String): OfflineByteRange? {
    val separator = value.indexOf('@')
    val lengthText = if (separator < 0) value else value.substring(0, separator)
    val offsetText = if (separator < 0) "0" else value.substring(separator + 1)
    if (lengthText.isEmpty() || offsetText.isEmpty() ||
        lengthText.any { it !in '0'..'9' } || offsetText.any { it !in '0'..'9' }) return null
    val length = lengthText.toLongOrNull() ?: return null
    val offset = offsetText.toLongOrNull() ?: return null
    return OfflineByteRange(offset, length).takeIf { it.valid }
}

private fun offlineHlsAttributes(payload: String): Map<String, OfflineHlsAttribute>? {
    val attributes = mutableMapOf<String, OfflineHlsAttribute>()
    var start = 0
    while (start < payload.length) {
        val equals = payload.indexOf('=', start)
        if (equals < 0) return null
        val name = payload.substring(start, equals).trim()
        if (name.isEmpty() || name.any { it !in 'A'..'Z' && it !in '0'..'9' && it != '-' } || name in attributes) {
            return null
        }
        var end = equals + 1
        while (end < payload.length && payload[end] == ' ') end++
        val quoted = payload.getOrNull(end) == '"'
        val value: String
        if (quoted) {
            val close = payload.indexOf('"', end + 1)
            if (close < 0) return null
            value = payload.substring(end + 1, close)
            end = close + 1
            while (end < payload.length && payload[end] == ' ') end++
            if (end < payload.length && payload[end] != ',') return null
        } else {
            end = payload.indexOf(',', end).takeIf { it >= 0 } ?: payload.length
            value = payload.substring(equals + 1, end).trim()
            if (value.isEmpty() || value.any { it.isWhitespace() || it == '"' }) return null
        }
        attributes[name] = OfflineHlsAttribute(value, quoted)
        if (end == payload.length) break
        start = end + 1
        if (start == payload.length) return null
    }
    return attributes.takeIf { it.isNotEmpty() }
}
