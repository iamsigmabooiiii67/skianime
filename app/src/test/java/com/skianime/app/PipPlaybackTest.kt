package com.skianime.app

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PipPlaybackTest {
    private val player = readyPlayer()
    private val pip = PipPlayback().also { it.attach(player) }

    @Test
    fun onlyReadyOrBufferingPlaybackCanAutoEnter() {
        assertTrue(pip.canAutoEnter())
        `when`(player.playbackState).thenReturn(Player.STATE_BUFFERING)
        assertTrue(pip.canAutoEnter())
        for (state in listOf(Player.STATE_IDLE, Player.STATE_ENDED)) {
            `when`(player.playbackState).thenReturn(state)
            assertFalse(pip.canAutoEnter())
        }
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.playerError).thenReturn(PlaybackException(
            "Decoder failed", null, PlaybackException.ERROR_CODE_DECODING_FAILED
        ))
        assertFalse(pip.canAutoEnter())
    }

    @Test
    fun startAndLatePipEntryShareOneResume() {
        stop()
        pip.resumeIfPending()
        pip.resumeIfPending()
        verify(player).play()
    }

    @Test
    fun pausedPlaybackStaysPausedAcrossStopAndReturn() {
        `when`(player.playWhenReady).thenReturn(false)
        assertFalse(pip.canAutoEnter())
        pip.pauseForStop()
        pip.resumeIfPending()
        verify(player, never()).play()
    }

    @Test
    fun transientFocusLossDoesNotTriggerAutomaticPlayback() {
        `when`(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        assertFalse(pip.canAutoEnter())
        stop()
        `when`(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        pip.resumeIfPending()
        verify(player, never()).play()
    }

    @Test
    fun replacementCannotInheritResumeEvenWithSameMediaId() {
        stop()
        val replacement = readyPlayer()
        `when`(replacement.playWhenReady).thenReturn(false)
        pip.attach(replacement)
        pip.resumeIfPending()
        verify(replacement, never()).play()
        verify(player, never()).play()
    }

    @Test
    fun changedEpisodeOnSamePlayerCannotInheritResume() {
        stop()
        val next = MediaItem.Builder().setMediaId("next").build()
        `when`(player.currentMediaItem).thenReturn(next)
        pip.resumeIfPending()
        verify(player, never()).play()
    }

    @Test
    fun expiryWhileStoppedConsumesPendingResume() {
        var expired = false
        pip.attach(player) { !expired }
        stop()
        expired = true
        pip.resumeIfPending()
        expired = false
        pip.resumeIfPending()
        verify(player, never()).play()
    }

    @Test
    fun pipPauseCancelsPendingResume() {
        stop()
        pip.cancelResume()
        pip.resumeIfPending()
        verify(player, never()).play()
    }

    private fun stop() {
        pip.pauseForStop()
        verify(player).pause()
        `when`(player.playWhenReady).thenReturn(false)
    }

    private fun readyPlayer(): Player {
        val player = mock(Player::class.java)
        val item = MediaItem.Builder().setMediaId("episode").build()
        `when`(player.currentMediaItem).thenReturn(item)
        `when`(player.playbackState).thenReturn(Player.STATE_READY)
        `when`(player.playWhenReady).thenReturn(true)
        return player
    }
}
