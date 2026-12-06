package com.skianime.app.ui

import androidx.media3.common.Format
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SampleStream
import java.util.concurrent.atomic.AtomicLong
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify

class SubtitleRenderersTest {
    @Test fun shiftsTextOnEnableAndReplacementWithoutChangingSeekPosition() {
        val text = mock(Renderer::class.java)
        val stream = mock(SampleStream::class.java)
        val period = MediaPeriodId("episode")
        val formats = arrayOf(Format.Builder().setSampleMimeType("text/vtt").build())
        val offset = AtomicLong(250_000)
        val renderer = OffsetTextRenderer(text, offset)
        renderer.enable(RendererConfiguration.DEFAULT, formats, stream, 8_000_000, false, false, 0, 1_000_000, period)
        verify(text).enable(RendererConfiguration.DEFAULT, formats, stream, 8_000_000, false, false, 0, 1_250_000, period)
        renderer.resetPosition(15_000_000)
        verify(text).resetPosition(15_000_000)
        offset.set(-500_000)
        renderer.replaceStream(formats, stream, 20_000_000, 21_000_000, period)
        verify(text).replaceStream(formats, stream, 20_000_000, 20_500_000, period)
    }
}
