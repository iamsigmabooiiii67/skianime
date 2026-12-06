package com.skianime.app.data

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@OptIn(UnstableApi::class)
internal class EpisodeMediaSaver(
    private val context: Context,
    private val http: DownloadHttp,
    private val folder: DocumentFile,
    private val referer: String,
    private val checkpoint: DownloadCheckpoint? = null,
    private val onProgress: suspend (Int, Long) -> Unit
) {
    private var bytes = 0L
    private var completed = 0
    private var total = 0
    private var fileNumber = 0
    private val resources = mutableMapOf<String, String>()
    private val playlistIdentities = mutableMapOf<String, String>()
    private var resourceScope = ""
    private val files by lazy { folder.listFiles().associateBy { it.name }.toMutableMap() }

    suspend fun save(source: EpisodeSources, quality: String): EpisodeSources {
        val localUrl = when (source.kind) {
            PlaybackKind.HLS -> saveHls(source.url, quality, source.audio ?: AudioPreference.SUB)
            PlaybackKind.PROGRESSIVE -> resource(source.url, "video.mp4", "video/mp4", reportPercent = true)
            PlaybackKind.EMBED -> throw IOException("This source cannot be downloaded")
        }
        val subtitles = mutableListOf<Subtitle>()
        for ((index, subtitle) in source.subtitles.withIndex()) {
            currentCoroutineContext().ensureActive()
            try {
                val format = subtitle.format?.lowercase()
                    ?: subtitle.url.substringBefore('?').substringAfterLast('.', "vtt").lowercase()
                val extension = format.takeIf { it in setOf("srt", "ass", "ssa") } ?: "vtt"
                val text = http.text(subtitle.url, referer)
                if (text.trimStart().startsWith("#EXTM3U")) continue
                val file = textFile("sub-$index.$extension", text, "text/plain")
                subtitles += subtitle.copy(url = file, format = extension)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                // A missing optional subtitle must not discard a completed episode.
            }
        }
        onProgress(100, bytes)
        return source.copy(url = localUrl, pageUrl = "", subtitles = subtitles, provider = null)
    }

    private suspend fun saveHls(url: String, quality: String, audio: AudioPreference): String {
        val playlist = playlist(url)
        if (playlist is HlsMediaPlaylist) {
            total = playlist.segments.size
            return mediaPlaylist(playlist, "video.m3u8")
        }
        val master = playlist as? HlsMultivariantPlaylist ?: throw IOException("Invalid HLS playlist")
        if (master.variants.isEmpty()) throw IOException("No video qualities found")
        val index = qualityIndex(
            master.variants.map { it.format.height },
            master.variants.map { it.format.bitrate },
            quality
        )
        val variant = master.variants[index]
        val video = playlist(variant.url.toString(), master) as? HlsMediaPlaylist
            ?: throw IOException("Invalid video playlist")
        val audioOptions = master.audios.filter { it.groupId == variant.audioGroupId && it.url != null }
        val languages = if (audio == AudioPreference.DUB) listOf("en", "eng") else listOf("ja", "jpn")
        val chosenAudio = audioOptions.firstOrNull { rendition ->
            languages.any { rendition.format.language?.substringBefore('-') == it }
        } ?: audioOptions.firstOrNull { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
            ?: audioOptions.firstOrNull()
        val audioPlaylist = chosenAudio?.url?.let { playlist(it.toString(), master) as? HlsMediaPlaylist }
        if (chosenAudio != null && audioPlaylist == null) throw IOException("Invalid audio playlist")
        val subtitleOptions = master.subtitles.filter { it.groupId == variant.subtitleGroupId && it.url != null }
        val subtitlePlaylists = subtitleOptions.map { rendition ->
            val parsed = playlist(requireNotNull(rendition.url).toString(), master) as? HlsMediaPlaylist
                ?: throw IOException("Invalid subtitle playlist")
            rendition to parsed
        }
        total = video.segments.size + (audioPlaylist?.segments?.size ?: 0) +
            subtitlePlaylists.sumOf { it.second.segments.size }
        val videoUri = mediaPlaylist(video, "video.m3u8")
        val audioUri = audioPlaylist?.let { mediaPlaylist(it, "audio.m3u8") }
        val subtitleUris = subtitlePlaylists.mapIndexed { i, (rendition, media) ->
            rendition to mediaPlaylist(media, "captions-$i.m3u8")
        }
        val text = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:7")
            if (audioUri != null) {
                appendLine("#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"${quoted(chosenAudio?.name ?: "Audio")}\",DEFAULT=YES,AUTOSELECT=YES,URI=\"$audioUri\"")
            }
            subtitleUris.forEach { (rendition, uri) ->
                val default = if (rendition.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0) "YES" else "NO"
                appendLine("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"subs\",NAME=\"${quoted(rendition.name)}\",LANGUAGE=\"${quoted(rendition.format.language ?: "und")}\",DEFAULT=$default,AUTOSELECT=YES,URI=\"$uri\"")
            }
            append("#EXT-X-STREAM-INF:BANDWIDTH=${variant.format.bitrate.coerceAtLeast(1)}")
            if (variant.format.width > 0 && variant.format.height > 0) {
                append(",RESOLUTION=${variant.format.width}x${variant.format.height}")
            }
            variant.format.codecs?.let { append(",CODECS=\"${quoted(it)}\"") }
            if (audioUri != null) append(",AUDIO=\"audio\"")
            if (subtitleUris.isNotEmpty()) append(",SUBTITLES=\"subs\"")
            appendLine()
            appendLine(videoUri)
        }
        return textFile("master.m3u8", text)
    }

    private suspend fun playlist(url: String, master: HlsMultivariantPlaylist? = null): HlsPlaylist {
        val upstream = http.originalUrl(url)
        val text = http.text(upstream, referer)
        val parser = if (master == null) HlsPlaylistParser() else HlsPlaylistParser(master, null)
        val parsed = text.byteInputStream().use { parser.parse(Uri.parse(upstream), it) }
        playlistIdentities[parsed.baseUri] = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return parsed
    }

    private suspend fun mediaPlaylist(playlist: HlsMediaPlaylist, name: String): String {
        resourceScope = playlistIdentities[playlist.baseUri].orEmpty()
        if (!playlist.hasEndTag || playlist.segments.isEmpty()) {
            throw IOException("This episode is not a complete downloadable stream")
        }
        if (playlist.protectionSchemes != null || playlist.tags.any { it.contains("METHOD=SAMPLE-AES") }) {
            throw IOException("This source does not support offline playback")
        }
        val lines = mutableListOf(
            "#EXTM3U",
            "#EXT-X-VERSION:7",
            "#EXT-X-TARGETDURATION:${(playlist.targetDurationUs + 999_999) / 1_000_000}",
            "#EXT-X-MEDIA-SEQUENCE:${playlist.mediaSequence}",
            "#EXT-X-PLAYLIST-TYPE:VOD"
        )
        var discontinuity = 0
        var previousMap: HlsMediaPlaylist.Segment? = null
        var previousKey: String? = null

        suspend fun appendKey(segment: HlsMediaPlaylist.Segment) {
            val keyUrl = segment.fullSegmentEncryptionKeyUri
            if (keyUrl == null) {
                if (previousKey != null) lines += "#EXT-X-KEY:METHOD=NONE"
                previousKey = null
                return
            }
            val key = resource(resolve(playlist.baseUri, keyUrl), "part-${fileNumber++}.key")
            val iv = segment.encryptionIV?.removePrefix("0x")
            if (iv != null && !iv.matches(Regex("[0-9a-fA-F]+"))) {
                throw IOException("Invalid encryption IV")
            }
            val tag = buildString {
                append("#EXT-X-KEY:METHOD=AES-128,URI=\"")
                append(key)
                append('"')
                if (iv != null) append(",IV=0x$iv")
            }
            if (previousKey != tag) lines += tag
            previousKey = tag
        }

        for (segment in playlist.segments) {
            currentCoroutineContext().ensureActive()
            if (segment.hasGapTag) throw IOException("This episode has a missing segment")
            while (discontinuity < segment.relativeDiscontinuitySequence) {
                lines += "#EXT-X-DISCONTINUITY"
                discontinuity++
            }
            val init = segment.initializationSegment
            if (init != null && init != previousMap) {
                appendKey(init)
                val uri = segmentFile(playlist.baseUri, init)
                lines += "#EXT-X-MAP:URI=\"$uri\""
                previousMap = init
            }
            appendKey(segment)
            val uri = segmentFile(playlist.baseUri, segment)
            lines += "#EXTINF:${segment.durationUs / 1_000_000.0},"
            lines += uri
            completed++
            onProgress(percent(), bytes)
        }
        lines += "#EXT-X-ENDLIST"
        return textFile(name, lines.joinToString("\n", postfix = "\n"))
    }

    private suspend fun segmentFile(base: String, segment: HlsMediaPlaylist.Segment): String {
        val range = segment.byteRangeLength.takeIf { it > 0 }?.let {
            DownloadRange(segment.byteRangeOffset, it)
        }
        return resource(resolve(base, segment.url), "part-${fileNumber++}.bin", range = range)
    }

    private suspend fun resource(
        url: String,
        name: String,
        mime: String = "application/octet-stream",
        range: DownloadRange? = null,
        reportPercent: Boolean = false
    ): String {
        currentCoroutineContext().ensureActive()
        val upstream = http.originalUrl(url)
        val key = "$resourceScope|$upstream|${range?.offset}|${range?.length}"
        resources[key]?.let { return it }
        val filename = if (resourceScope.isEmpty()) name else "part-" +
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }.take(24) +
            "." + name.substringAfterLast('.')
        val saved = checkpoint?.get(key)
        val target = saved?.uri?.let { downloadDirectory(context, it) }?.takeIf { it.exists() }
            ?: files[filename]
            ?: folder.createFile(mime, filename)?.also { files[filename] = it } ?: error("Could not create download file")
        if (saved?.complete == true && target.length() == saved.bytes && saved.bytes > 0 &&
            http.unchanged(upstream, referer, range, saved)) {
            bytes += saved.bytes
            resources[key] = target.uri.toString()
            onProgress(percent(), bytes)
            return target.uri.toString()
        }
        var metadata = saved?.copy(uri = target.uri.toString(), complete = false)
            ?: SavedResource(target.uri.toString())
        val count = try { http.copyResumable(
            upstream,
            referer,
            range,
            previous = metadata,
            actualSize = target.length(),
            output = { append -> context.contentResolver.openOutputStream(target.uri, if (append) "wa" else "wt")
                ?: error("Could not open download file") },
            onHeaders = { headers ->
                metadata = headers.copy(uri = target.uri.toString())
                checkpoint?.put(key, metadata, force = true)
            },
            onBytes = { copied, length ->
                metadata = metadata.copy(bytes = copied, total = length)
                checkpoint?.put(key, metadata)
                val progress = if (reportPercent && length > 0) {
                    (copied * 100 / length).toInt().coerceIn(0, 99)
                } else percent()
                onProgress(progress, bytes + copied)
            }
        ) } catch (changed: DownloadEntityChanged) {
            checkpoint?.put(key, SavedResource(target.uri.toString()), force = true)
            throw changed
        }
        checkpoint?.put(key, metadata.copy(bytes = count, total = count, complete = true), force = true)
        bytes += count
        resources[key] = target.uri.toString()
        return target.uri.toString()
    }

    private fun textFile(name: String, text: String, mime: String = "application/vnd.apple.mpegurl"): String {
        val target = files[name] ?: folder.createFile(mime, name)?.also { files[name] = it } ?: error("Could not save playlist or subtitles")
        val output = context.contentResolver.openOutputStream(target.uri, "wt") ?: error("Could not open download file")
        output.bufferedWriter().use { it.write(text) }
        return target.uri.toString()
    }

    private fun percent(): Int = if (total == 0) 0 else (completed * 100 / total).coerceIn(0, 99)

    private fun resolve(base: String, url: String): String = http.originalUrl(UriUtil.resolve(base, url))

    private fun quoted(value: String): String = value.replace("\"", "").replace("\n", "").replace("\r", "")
}
