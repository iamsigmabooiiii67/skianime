package com.skianime.app.ui

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import com.google.common.collect.ImmutableList
import com.skianime.app.data.AudioPreference
import com.skianime.app.data.Subtitle
import com.skianime.app.data.SubtitleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackSubtitlesTest {
    @Test
    fun distinguishesHardSoftAndUnreportedSubtitles() {
        assertEquals(
            "Sub · Hardsub",
            playbackAudioLabel(AudioPreference.SUB, SubtitleType.HARD, false, false)
        )
        assertEquals(
            "Sub · Softsub",
            playbackAudioLabel(AudioPreference.SUB, SubtitleType.UNKNOWN, true, true)
        )
        assertEquals(
            "Sub · Softsub",
            playbackAudioLabel(AudioPreference.SUB, SubtitleType.SOFT, false, false)
        )
        assertEquals(
            "Sub · Subtitle type unreported",
            playbackAudioLabel(AudioPreference.SUB, SubtitleType.UNKNOWN, false, true)
        )
        assertEquals(
            "Sub · Subtitle type unreported",
            playbackAudioLabel(AudioPreference.SUB, SubtitleType.UNKNOWN, false, false)
        )
        assertEquals(
            "Dub",
            playbackAudioLabel(AudioPreference.DUB, SubtitleType.UNKNOWN, true, true)
        )
    }

    @Test
    fun discoversEmbeddedSoftSubtitlesWithoutExternalSubtitleUrls() {
        val tracks = textTracks("english", "spanish")

        val subtitles = playbackSubtitles(tracks, emptyList())

        assertEquals(listOf("en", "es"), subtitles.map { it.language })
        assertEquals(listOf("0:0", "0:1"), subtitles.map { it.embeddedTrack })
        assertTrue(subtitles.all { it.url.isEmpty() })
    }

    @Test
    fun doesNotListExternalTracksTwice() {
        val external = Subtitle("https://media.example/en.vtt", "English", "en", true)
        val subtitles = playbackSubtitles(textTracks("sub-0", "spanish"), listOf(external))

        assertEquals(2, subtitles.size)
        assertEquals(external, subtitles.first())
        assertEquals("es", subtitles.last().language)
    }

    @Test
    fun selectsTheRequestedEmbeddedTrackAndSupportsTurningItOff() {
        val tracks = textTracks("english", "spanish")
        val subtitles = playbackSubtitles(tracks, emptyList())
        val player = mock(Player::class.java)
        `when`(player.currentTracks).thenReturn(tracks)
        `when`(
            player.trackSelectionParameters
        ).thenReturn(TrackSelectionParameters.DEFAULT_WITHOUT_CONTEXT)

        applySubtitleSelection(player, emptyList(), subtitles[1])

        val captor = ArgumentCaptor.forClass(TrackSelectionParameters::class.java)
        verify(player).trackSelectionParameters = captor.capture()
        val selected = captor.value
        assertEquals(listOf(1), selected.overrides.values.single().trackIndices)
        assertFalse(selected.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))

        val offPlayer = mock(Player::class.java)
        `when`(offPlayer.trackSelectionParameters).thenReturn(selected)
        applySubtitleSelection(offPlayer, emptyList(), null)
        verify(offPlayer).trackSelectionParameters = captor.capture()
        assertTrue(captor.value.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
        assertTrue(captor.value.overrides.isEmpty())
    }

    private fun textTracks(firstId: String, secondId: String): Tracks {
        val formats = arrayOf(
            Format.Builder().setId(
                firstId
            ).setSampleMimeType("text/vtt").setLanguage("en").setLabel("English").build(),
            Format.Builder().setId(
                secondId
            ).setSampleMimeType("text/vtt").setLanguage("es").setLabel("Spanish").build()
        )
        val group = Tracks.Group(
            TrackGroup(*formats),
            false,
            intArrayOf(C.FORMAT_HANDLED, C.FORMAT_HANDLED),
            booleanArrayOf(false, false)
        )
        return Tracks(ImmutableList.of(group))
    }
}
