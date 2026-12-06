package com.skianime.app.ui

import android.content.Context
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
internal class SubtitleRenderers(context: Context, private val offsetUs: AtomicLong) : DefaultRenderersFactory(context) {
    override fun buildTextRenderers(context: Context, output: TextOutput, outputLooper: Looper,
        extensionRendererMode: Int, out: ArrayList<Renderer>) {
        val text = TextRenderer(output, outputLooper)
        text.experimentalSetLegacyDecodingEnabled(true)
        out.add(OffsetTextRenderer(text, offsetUs))
    }
}

@OptIn(UnstableApi::class)
internal class OffsetTextRenderer(private val text: Renderer, private val offsetUs: AtomicLong) : Renderer by text {
    override fun enable(configuration: RendererConfiguration, formats: Array<Format>, stream: SampleStream,
        positionUs: Long, joining: Boolean, mayRenderStartOfStream: Boolean, startPositionUs: Long,
        offsetUs: Long, mediaPeriodId: MediaPeriodId) {
        text.enable(configuration, formats, stream, positionUs, joining, mayRenderStartOfStream,
            startPositionUs, offsetUs + this.offsetUs.get(), mediaPeriodId)
    }

    override fun replaceStream(formats: Array<Format>, stream: SampleStream, startPositionUs: Long,
        offsetUs: Long, mediaPeriodId: MediaPeriodId) {
        text.replaceStream(formats, stream, startPositionUs, offsetUs + this.offsetUs.get(), mediaPeriodId)
    }
}
