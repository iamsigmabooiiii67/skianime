package com.skianime.app.ui

import android.app.Application
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import com.skianime.app.DeviceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PlaybackBufferTest {
    @Test
    fun tvRunningA32BitProcessStartsWithOneSecondAndLimitsTheAllocator() {
        val device = DeviceProfile(tv = true, process64Bit = false, lowRam = false)
        assertTrue(device.compact)
        assertEquals("720p", device.sourceQuality(null))
        assertEquals("480p", device.sourceQuality(480))
        val control = playbackLoadControl(device)
        control.onPrepared(PlayerId.UNSET)
        assertFalse(control.shouldStartPlayback(parameters(999)))
        assertTrue(control.shouldStartPlayback(parameters(1_000)))
        assertFalse(control.shouldStartPlayback(parameters(3_999, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(parameters(4_000, rebuffering = true)))
        assertTrue(control.shouldContinueLoading(parameters(6_000)))
        repeat(8 * 1024 * 1024 / control.allocator.individualAllocationLength) { control.allocator.allocate() }
        assertFalse(control.shouldContinueLoading(parameters(6_000)))
        control.onReleased(PlayerId.UNSET)
    }

    @Test
    fun lowRamAlsoUsesCompactModeAndLocalMediaHasAShorterStartThreshold() {
        val phone = DeviceProfile(tv = false, process64Bit = true, lowRam = true)
        assertTrue(phone.compact)
        assertFalse(phone.copy(lowRam = false).constrained)
        assertFalse(phone.copy(lowRam = false, process64Bit = false).compact)
        val offline = playbackLoadControl(phone, offline = true)
        offline.onPrepared(PlayerId.UNSET)
        assertFalse(offline.shouldStartPlayback(parameters(499)))
        assertTrue(offline.shouldStartPlayback(parameters(500)))
        assertFalse(offline.shouldContinueLoading(parameters(15_000)))
        offline.onReleased(PlayerId.UNSET)
    }

    @Test
    fun constrainedBufferStopsLoadingAtItsMemoryBudget() {
        val control = playbackLoadControl(DeviceProfile(tv = true, process64Bit = true, lowRam = false))
        control.onPrepared(PlayerId.UNSET)

        assertTrue(control.shouldContinueLoading(parameters(10_000)))
        repeat(12 * 1024 * 1024 / control.allocator.individualAllocationLength) { control.allocator.allocate() }
        assertFalse(control.shouldContinueLoading(parameters(10_000)))
        control.onReleased(PlayerId.UNSET)
    }

    @Test
    fun largerDevicesCanBufferFurtherAndWaitAfterARebuffer() {
        val control = playbackLoadControl(DeviceProfile(tv = false, process64Bit = true, lowRam = false))
        control.onPrepared(PlayerId.UNSET)

        assertTrue(control.shouldContinueLoading(parameters(10_000)))
        assertTrue(control.shouldContinueLoading(parameters(60_000)))
        assertFalse(control.shouldContinueLoading(parameters(90_000)))
        assertFalse(control.shouldStartPlayback(parameters(1_499)))
        assertTrue(control.shouldStartPlayback(parameters(1_500)))
        assertFalse(control.shouldStartPlayback(parameters(4_999, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(parameters(5_000, rebuffering = true)))
        control.onReleased(PlayerId.UNSET)
    }

    @Test
    fun allowsSlowStartupThenRecoversTheRelay() {
        val monitor = PlaybackStallMonitor()

        assertFalse(monitor.update(0, Player.STATE_BUFFERING, true, false, true))
        assertFalse(monitor.update(11_999, Player.STATE_BUFFERING, true, false, true))
        assertTrue(monitor.update(12_000, Player.STATE_BUFFERING, true, false, true))
    }

    @Test
    fun detectsStallsAfterTheFirstPicture() {
        val monitor = PlaybackStallMonitor()

        assertFalse(monitor.update(0, Player.STATE_READY, true, true, true))
        assertFalse(monitor.update(1_000, Player.STATE_BUFFERING, true, true, true))
        assertFalse(monitor.update(10_999, Player.STATE_BUFFERING, true, true, true))
        assertTrue(monitor.update(11_000, Player.STATE_BUFFERING, true, true, true))
    }

    @Test
    fun recoversRepeatedRelayBufferingWithinOneMinute() {
        val monitor = PlaybackStallMonitor()

        for (start in listOf(0L, 10_000L)) {
            assertFalse(monitor.update(start, Player.STATE_BUFFERING, true, true, true))
            assertFalse(monitor.update(start + 4_000, Player.STATE_READY, true, true, true))
        }
        assertFalse(monitor.update(20_000, Player.STATE_BUFFERING, true, true, true))
        assertTrue(monitor.update(24_000, Player.STATE_READY, true, true, true))
    }

    @Test
    fun shortBuffersAndOldBuffersDoNotTriggerRecovery() {
        val monitor = PlaybackStallMonitor()

        for (start in listOf(0L, 70_000L, 140_000L)) {
            assertFalse(monitor.update(start, Player.STATE_BUFFERING, true, true, true))
            assertFalse(monitor.update(start + 4_000, Player.STATE_READY, true, true, true))
        }
        for (start in listOf(150_000L, 155_000L, 160_000L)) {
            assertFalse(monitor.update(start, Player.STATE_BUFFERING, true, true, true))
            assertFalse(monitor.update(start + 2_000, Player.STATE_READY, true, true, true))
        }
    }

    @Test
    fun pauseAndEndResetTheStallTimer() {
        val monitor = PlaybackStallMonitor()

        assertFalse(monitor.update(0, Player.STATE_BUFFERING, true, true, false))
        assertFalse(monitor.update(34_000, Player.STATE_BUFFERING, false, true, false))
        assertFalse(monitor.update(80_000, Player.STATE_BUFFERING, true, true, false))
        assertFalse(monitor.update(99_999, Player.STATE_BUFFERING, true, true, false))
        assertTrue(monitor.update(100_000, Player.STATE_BUFFERING, true, true, false))
        assertFalse(monitor.update(116_000, Player.STATE_ENDED, true, true, false))
    }

    @Test
    fun readyWithoutAPictureStillTimesOut() {
        val monitor = PlaybackStallMonitor()

        assertFalse(monitor.update(0, Player.STATE_READY, true, false, false))
        assertTrue(monitor.update(20_000, Player.STATE_READY, true, false, false))
    }

    @Test
    fun repeatedRebufferingLowersAutomaticQualityOnlyOnce() {
        val monitor = PlaybackQualityMonitor()
        assertFalse(monitor.buffering(0))
        assertFalse(monitor.buffering(500))
        assertTrue(monitor.buffering(5_000))
        assertFalse(monitor.buffering(10_000))
    }

    private fun parameters(bufferMs: Long, rebuffering: Boolean = false) = LoadControl.Parameters(
        PlayerId.UNSET, Timeline.EMPTY, MediaPeriodId("test"), 0, bufferMs * 1_000,
        1f, true, rebuffering, C.TIME_UNSET
    )
}
