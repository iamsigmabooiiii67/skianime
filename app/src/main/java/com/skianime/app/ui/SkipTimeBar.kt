package com.skianime.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import com.skianime.app.data.SkipInterval

@OptIn(UnstableApi::class)
internal class SkipTimeBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : DefaultTimeBar(context, attrs) {
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var durationMs = 0L
    private var intervals = emptyList<SkipInterval>()

    fun setSkipIntervals(value: List<SkipInterval>) {
        if (intervals == value) return
        intervals = value.filter {
            it.type in setOf("op", "ed") && it.startSeconds.isFinite() &&
                it.endSeconds.isFinite() && it.endSeconds > it.startSeconds
        }
        invalidate()
    }

    override fun setDuration(duration: Long) {
        if (duration == durationMs) return
        durationMs = duration
        super.setDuration(duration)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (isFocused) {
            markerPaint.color = 0x33FF91B5
            val middle = height / 2f
            canvas.drawRoundRect(0f, middle - 12 * density, width.toFloat(), middle + 12 * density,
                12 * density, 12 * density, markerPaint)
        }
        super.onDraw(canvas)
        if (durationMs <= 0) return
        val inset = DEFAULT_SCRUBBER_DRAGGED_SIZE_DP * density / 2
        val start = paddingLeft + inset
        val end = width - paddingRight - inset
        if (end <= start) return
        val top = height / 2f - 6 * density
        intervals.forEach { interval ->
            val left = (interval.startSeconds * 1000 / durationMs).coerceIn(0.0, 1.0).toFloat()
            val right = (interval.endSeconds * 1000 / durationMs).coerceIn(0.0, 1.0).toFloat()
            if (right <= left) return@forEach
            markerPaint.color = if (interval.type == "op") INTRO_COLOR else OUTRO_COLOR
            canvas.drawRect(
                start + (end - start) * left,
                top,
                start + (end - start) * right,
                top + 4 * density,
                markerPaint
            )
        }
    }

    companion object {
        const val INTRO_COLOR = 0xFF4DD0E1.toInt()
        const val OUTRO_COLOR = 0xFFCE93D8.toInt()
    }
}
