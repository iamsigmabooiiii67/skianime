package com.skianime.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import com.skianime.app.R
import com.skianime.app.data.SkipInterval
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
internal class SkipTimeBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : DefaultTimeBar(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val inset = ((DEFAULT_SCRUBBER_DRAGGED_SIZE_DP * density).roundToInt() + 1) / 2
    private var gradient: LinearGradient? = null
    private var durationMs = 0L
    private var positionMs = 0L
    private var bufferedMs = 0L
    private var scrubMs = -1L
    private var scrubChapter: String? = null
    private var intervals = emptyList<SkipInterval>()
    var onPreview: (String?) -> Unit = {}

    init {
        // Media3 still owns fine scrubbing, accessible seek actions and committing the seek.
        addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) = preview(position)
            override fun onScrubMove(timeBar: TimeBar, position: Long) = preview(position)
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubMs = -1
                onPreview(null)
            }
        })
    }

    private fun preview(position: Long) {
        val chapter = intervals.firstOrNull { position >= it.startSeconds * 1000 && position < it.endSeconds * 1000 }?.type
        // The adjacent Media3 timestamp rounds to the nearest second.
        val changed = scrubMs < 0 || (position + 500) / 1000 != (scrubMs + 500) / 1000 || chapter != scrubChapter
        scrubMs = position
        if (!changed) return
        scrubChapter = chapter
        val prefix = when (chapter) {
            "op" -> "Opening  ·  "
            "ed" -> "Ending  ·  "
            else -> ""
        }
        onPreview(prefix + seekPositionLabel(position))
    }

    fun setSkipIntervals(value: List<SkipInterval>) {
        if (intervals == value) return
        intervals = value.filter {
            (it.type == "op" || it.type == "ed") && it.startSeconds.isFinite() &&
                it.endSeconds.isFinite() && it.endSeconds > it.startSeconds
        }.sortedBy { it.startSeconds }
        invalidate()
    }

    override fun setPosition(position: Long) {
        positionMs = position
        super.setPosition(position)
    }

    override fun setBufferedPosition(bufferedPosition: Long) {
        bufferedMs = bufferedPosition
        super.setBufferedPosition(bufferedPosition)
    }

    override fun setDuration(duration: Long) {
        if (duration == durationMs) return
        durationMs = duration
        super.setDuration(duration)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        gradient = LinearGradient(0f, 0f, w.coerceAtLeast(1).toFloat(), 0f,
            context.getColor(R.color.player_accent), 0xFFFFB995.toInt(), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val start = (paddingLeft + inset).toFloat()
        val end = (width - paddingRight - inset).toFloat()
        val length = end - start
        if (length <= 0f) return
        val middle = height / 2f
        val active = isFocused || scrubMs >= 0
        val radius = (if (active) 4f else 2.5f) * density
        if (isFocused) {
            paint.color = 0x40FF8BAC
            canvas.drawRoundRect(0f, middle - 14 * density, width.toFloat(), middle + 14 * density,
                14 * density, 14 * density, paint)
        }
        if (durationMs <= 0) {
            paint.color = TRACK_COLOR
            canvas.drawRoundRect(start, middle - radius, end, middle + radius, radius, radius, paint)
            return
        }
        val position = if (scrubMs >= 0) scrubMs else positionMs
        val thumb = start + length * (position.toFloat() / durationMs).coerceIn(0f, 1f)
        val buffered = start + length * (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f)
        val gap = 3 * density
        var cursor = start
        for (interval in intervals) {
            val left = start + length * (interval.startSeconds * 1000 / durationMs).coerceIn(0.0, 1.0).toFloat()
            val right = start + length * (interval.endSeconds * 1000 / durationMs).coerceIn(0.0, 1.0).toFloat()
            if (right <= cursor || left >= end) continue
            segment(canvas, cursor, left - gap, radius, TRACK_COLOR, buffered, thumb)
            val color = if (interval.type == "op") INTRO_COLOR else OUTRO_COLOR
            segment(canvas, maxOf(cursor, left), right, 4 * density, color, buffered, thumb)
            cursor = right + gap
        }
        segment(canvas, cursor, end, radius, TRACK_COLOR, buffered, thumb)
        if (!isEnabled) return
        paint.color = 0x60FF6095
        canvas.drawCircle(thumb, middle, (if (active) 13 else 9) * density, paint)
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(thumb, middle, (if (active) 8f else 5.5f) * density, paint)
    }

    private fun segment(canvas: Canvas, left: Float, right: Float, radius: Float, color: Int, buffered: Float, thumb: Float) {
        if (left >= right) return
        val top = height / 2f - radius
        val bottom = height / 2f + radius
        paint.color = color
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        if (buffered > left && color == TRACK_COLOR) {
            paint.color = 0x67FFFFFF
            canvas.drawRoundRect(left, top, minOf(right, buffered), bottom, radius, radius, paint)
        }
        if (thumb <= left) return
        paint.color = 0xFFFFFFFF.toInt()
        paint.shader = gradient
        canvas.drawRoundRect(left, top, minOf(right, thumb), bottom, radius, radius, paint)
        paint.shader = null
    }

    companion object {
        private const val TRACK_COLOR = 0x45FFFFFF
        const val INTRO_COLOR = 0xFFFFB897.toInt()
        const val OUTRO_COLOR = 0xFFB8ABFF.toInt()
    }
}
