package com.skianime.app.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererConfiguration
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.metadata.MetadataOutput
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(UnstableApi::class)
internal class SubtitleRenderers(
    context: Context,
    private val offsetUs: AtomicLong,
    private val audioOffsetMs: AtomicInteger
) : DefaultRenderersFactory(context) {
    override fun createRenderers(
        eventHandler: Handler,
        videoRendererEventListener: VideoRendererEventListener,
        audioRendererEventListener: AudioRendererEventListener,
        textRendererOutput: TextOutput,
        metadataRendererOutput: MetadataOutput
    ): Array<Renderer> {
        val renderers = super.createRenderers(
            eventHandler,
            videoRendererEventListener,
            audioRendererEventListener,
            textRendererOutput,
            metadataRendererOutput
        )
        for ((index, renderer) in renderers.withIndex()) {
            if (renderer.trackType == C.TRACK_TYPE_VIDEO) {
                renderers[index] = AudioOffsetRenderer(renderer, audioOffsetMs)
            }
        }
        return renderers
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        val text = TextRenderer(output, outputLooper)
        text.experimentalSetLegacyDecodingEnabled(true)
        out.add(OffsetTextRenderer(text, offsetUs, audioOffsetMs))
    }
}

// Audio drives Media3's clock, including passthrough. A positive audio delay advances the picture
// and captions relative to that clock without changing audio timestamps or playback speed.
@OptIn(UnstableApi::class)
internal class AudioOffsetRenderer(renderer: Renderer, private val offsetMs: AtomicInteger) :
    ForwardingRenderer(renderer) {
    private var lastPositionUs = C.TIME_UNSET

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaPeriodId
    ) {
        lastPositionUs = shiftedPositionUs(positionUs)
        super.enable(
            configuration,
            formats,
            stream,
            positionUs,
            joining,
            mayRenderStartOfStream,
            startPositionUs,
            offsetUs,
            mediaPeriodId
        )
    }

    override fun resetPosition(positionUs: Long) {
        lastPositionUs = shiftedPositionUs(positionUs)
        super.resetPosition(positionUs)
    }

    private fun shiftedPositionUs(positionUs: Long): Long {
        if (positionUs == C.TIME_UNSET || positionUs == C.TIME_END_OF_SOURCE) return positionUs
        // Media3 compares frame time with positionUs. Increasing positionUs makes a frame render
        // sooner, which is equivalent to making audio later relative to the picture.
        val audioDelayUs = offsetMs.get().coerceIn(-5_000, 5_000) * 1_000L
        return when {
            audioDelayUs > 0 && positionUs > Long.MAX_VALUE - audioDelayUs -> Long.MAX_VALUE
            audioDelayUs < 0 && positionUs < Long.MIN_VALUE - audioDelayUs -> Long.MIN_VALUE
            else -> positionUs + audioDelayUs
        }
    }

    // Runtime offset changes cannot replay frames or cues already consumed by a renderer.
    private fun visualPositionUs(positionUs: Long): Long {
        val shiftedPositionUs = shiftedPositionUs(positionUs)
        if (shiftedPositionUs == C.TIME_UNSET || shiftedPositionUs == C.TIME_END_OF_SOURCE) {
            return shiftedPositionUs
        }
        if (lastPositionUs == C.TIME_UNSET || lastPositionUs == C.TIME_END_OF_SOURCE) {
            return shiftedPositionUs
        }
        return maxOf(lastPositionUs, shiftedPositionUs)
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        lastPositionUs = visualPositionUs(positionUs)
        super.render(lastPositionUs, elapsedRealtimeUs)
    }

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        super.getDurationToProgressUs(visualPositionUs(positionUs), elapsedRealtimeUs)
}

@OptIn(UnstableApi::class)
internal class OffsetTextRenderer(
    text: Renderer,
    private val offsetUs: AtomicLong,
    private val audioOffsetMs: AtomicInteger? = null
) : ForwardingRenderer(text) {
    private var lastPositionUs = C.TIME_UNSET

    override fun enable(
        configuration: RendererConfiguration,
        formats: Array<Format>,
        stream: SampleStream,
        positionUs: Long,
        joining: Boolean,
        mayRenderStartOfStream: Boolean,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaPeriodId
    ) {
        lastPositionUs = shiftedPositionUs(positionUs)
        super.enable(
            configuration,
            formats,
            stream,
            positionUs,
            joining,
            mayRenderStartOfStream,
            startPositionUs,
            offsetUs + this.offsetUs.get(),
            mediaPeriodId
        )
    }

    override fun resetPosition(positionUs: Long) {
        lastPositionUs = shiftedPositionUs(positionUs)
        super.resetPosition(positionUs)
    }

    override fun replaceStream(
        formats: Array<Format>,
        stream: SampleStream,
        startPositionUs: Long,
        offsetUs: Long,
        mediaPeriodId: MediaPeriodId
    ) {
        super.replaceStream(
            formats,
            stream,
            startPositionUs,
            offsetUs + this.offsetUs.get(),
            mediaPeriodId
        )
    }

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        lastPositionUs = visualPositionUs(positionUs)
        super.render(lastPositionUs, elapsedRealtimeUs)
    }

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long): Long =
        super.getDurationToProgressUs(visualPositionUs(positionUs), elapsedRealtimeUs)

    private fun shiftedPositionUs(positionUs: Long): Long {
        if (positionUs == C.TIME_UNSET || positionUs == C.TIME_END_OF_SOURCE) return positionUs
        val audioOffsetUs =
            (audioOffsetMs?.get()?.coerceIn(-5_000, 5_000)?.toLong() ?: 0L) * 1_000L
        return when {
            audioOffsetUs > 0 && positionUs > Long.MAX_VALUE - audioOffsetUs -> Long.MAX_VALUE
            audioOffsetUs < 0 && positionUs < Long.MIN_VALUE - audioOffsetUs -> Long.MIN_VALUE
            else -> positionUs + audioOffsetUs
        }
    }

    private fun visualPositionUs(positionUs: Long): Long {
        val shiftedPositionUs = shiftedPositionUs(positionUs)
        if (shiftedPositionUs == C.TIME_UNSET || shiftedPositionUs == C.TIME_END_OF_SOURCE) {
            return shiftedPositionUs
        }
        if (lastPositionUs == C.TIME_UNSET || lastPositionUs == C.TIME_END_OF_SOURCE) {
            return shiftedPositionUs
        }
        return maxOf(lastPositionUs, shiftedPositionUs)
    }
}
