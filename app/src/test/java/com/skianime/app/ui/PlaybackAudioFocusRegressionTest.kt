package com.skianime.app.ui

import android.app.Application
import android.media.AudioManager
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackAudioFocusRegressionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val audio = shadowOf(context.getSystemService(AudioManager::class.java))
    private val owners = mutableListOf<PlaybackResourceOwner>()
    private var releasedLeases = 0

    @After
    fun tearDown() {
        owners.asReversed().forEach { it.release() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun playerRequestsMediaFocusAndHandlesTransientAndPermanentLoss() {
        val owner = owner(10)
        val player = owner.player as ExoPlayer
        startSyntheticSource(player)
        val request = requireNotNull(audio.lastAudioFocusRequest)

        assertEquals(C.USAGE_MEDIA, player.audioAttributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, player.audioAttributes.contentType)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, request.durationHint)
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(player.playWhenReady)
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS, player.playbackSuppressionReason)

        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Player.PLAYBACK_SUPPRESSION_REASON_NONE, player.playbackSuppressionReason)

        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.playWhenReady)
    }

    @Test
    fun replacingAPlayerStopsOutgoingAudioAndAbandonsItsFocusBeforeDisposal() {
        val first = owner(10)
        val outgoing = first.player as ExoPlayer
        startSyntheticSource(outgoing)
        val oldFocus = requireNotNull(audio.lastAudioFocusRequest)
        val second = owner(15)

        assertFalse(first.isActive)
        assertFalse(outgoing.playWhenReady)
        assertEquals(Player.STATE_IDLE, outgoing.playbackState)
        assertSame(oldFocus.listener, audio.lastAbandonedAudioFocusListener)
        assertEquals(0, releasedLeases)
        assertNotNull(second.session)

        first.release()
        first.release()
        assertEquals(1, releasedLeases)
        assertTrue(second.isActive)
        val incoming = second.player as ExoPlayer
        assertEquals(15_000L, incoming.seekBackIncrement)
        assertEquals(15_000L, incoming.seekForwardIncrement)
        startSyntheticSource(incoming)
        assertTrue(incoming.playWhenReady)
        assertTrue(audio.lastAudioFocusRequest.listener !== oldFocus.listener)
    }

    @Test
    fun finalDisposalAbandonsFocusAndReturnsItsCacheLeaseOnce() {
        val owner = owner(10)
        startSyntheticSource(owner.player as ExoPlayer)
        val request = requireNotNull(audio.lastAudioFocusRequest)

        owner.release()
        owner.release()

        assertFalse(owner.isActive)
        assertEquals(1, releasedLeases)
        assertSame(request.listener, audio.lastAbandonedAudioFocusListener)
    }

    @Test
    fun focusDenialKeepsPlaybackPausedUntilAnExplicitSuccessfulRetry() {
        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        val owner = owner(10)
        val player = owner.player as ExoPlayer
        startSyntheticSource(player)
        assertFalse(player.playWhenReady)

        audio.setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        player.play()
        assertTrue(player.playWhenReady)
    }

    private fun owner(seekSeconds: Int): PlaybackResourceOwner {
        val player = createPlaybackPlayer(context, DefaultRenderersFactory(context), seekSeconds,
            com.skianime.app.DeviceProfile(tv = false, process64Bit = true, lowRam = false))
        return PlaybackResourceOwner(context, player) { releasedLeases++ }.also {
            owners += it
            it.activate {}
        }
    }

    private fun startSyntheticSource(player: ExoPlayer) {
        // An unprepared local stub keeps decoding and networking out of focus lifecycle tests.
        val source = mock(MediaSource::class.java)
        `when`(source.mediaItem).thenReturn(MediaItem.fromUri("asset:///focus-fixture.mp4"))
        player.setMediaSource(source)
        player.prepare()
        player.play()
        assertNotNull(audio.lastAudioFocusRequest)
    }
}
