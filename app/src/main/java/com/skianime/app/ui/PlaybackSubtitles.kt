package com.skianime.app.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType

internal fun playbackAudioLabel(
    audio: AudioPreference,
    declared: SubtitleType,
    hasTextTracks: Boolean,
    tracksKnown: Boolean
): String {
    if (audio == AudioPreference.DUB) return "Dub"
    val type = when {
        hasTextTracks -> SubtitleType.SOFT
        declared != SubtitleType.UNKNOWN -> declared
        else -> SubtitleType.UNKNOWN
    }
    return "Sub · ${type.label}"
}

@OptIn(UnstableApi::class)
internal fun playbackSubtitles(
    tracks: Tracks,
    external: List<Subtitle>
): List<Subtitle> = external + tracks.groups.flatMapIndexed { groupIndex, group ->
    if (group.type != C.TRACK_TYPE_TEXT) return@flatMapIndexed emptyList()
    (0 until group.length).mapNotNull { index ->
        if (!group.isTrackSupported(index)) return@mapNotNull null
        val format = group.getTrackFormat(index)
        if (external.indices.any { format.id == "sub-$it" }) return@mapNotNull null
        Subtitle(
            url = "",
            label = format.label ?: format.language ?: "Subtitles ${index + 1}",
            language = format.language ?: "und",
            isDefault = format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
            embeddedTrack = "$groupIndex:$index"
        )
    }
}

@OptIn(UnstableApi::class)
internal fun applySubtitleSelection(
    player: Player,
    subtitles: List<Subtitle>,
    selected: Subtitle?
) {
    val builder = player.trackSelectionParameters.buildUpon()
        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, selected == null)
    if (selected == null) {
        player.trackSelectionParameters = builder.build()
        return
    }
    val embedded = selected.embeddedTrack?.split(':')?.mapNotNull { it.toIntOrNull() }
    if (embedded?.size == 2) {
        val group = player.currentTracks.groups.getOrNull(embedded[0])
        val index = embedded[1]
        if (group?.type == C.TRACK_TYPE_TEXT && index in 0 until group.length) {
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        }
    } else {
        val id = "sub-${subtitles.indexOf(selected)}"
        val override = player.currentTracks.groups.firstNotNullOfOrNull { group ->
            if (group.type != C.TRACK_TYPE_TEXT) return@firstNotNullOfOrNull null
            val index = (0 until group.length).firstOrNull { index ->
                val format = group.getTrackFormat(index)
                format.id == id || format.label == selected.label
            } ?: return@firstNotNullOfOrNull null
            TrackSelectionOverride(group.mediaTrackGroup, index)
        }
        if (override != null) builder.setOverrideForType(override)
    }
    builder.setPreferredTextLanguage(selected.language)
    player.trackSelectionParameters = builder.build()
}
