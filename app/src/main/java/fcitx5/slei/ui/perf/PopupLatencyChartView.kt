/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.perf

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import fcitx5.slei.performance.SleiPerformanceMetrics
import fcitx5.slei.performance.SleiPerformanceMetrics.PopupSample
import fcitx5.slei.performance.SleiPerformanceMetrics.PopupViewSource
import org.fcitx.fcitx5.android.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Latency of the recent popups: one dot per popup, oldest on the left, coloured by view source.
 * Dashed reference lines mark the target and the upper bound. The y-axis fits the data but is
 * never lower than the bound; popups above the axis sit on the top edge behind a marker.
 * Tapping a column shows a callout with the time, latency, source and service instance.
 *
 * Strings, positions of fixed labels and the callout text are prepared outside [onDraw].
 */
class PopupLatencyChartView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val colorCold = ContextCompat.getColor(context, R.color.apple_orange)
    private val colorPrewarm = ContextCompat.getColor(context, R.color.apple_blue)
    private val colorReused = ContextCompat.getColor(context, R.color.apple_secondary_label)
    private val colorTarget = ContextCompat.getColor(context, R.color.apple_green)
    private val colorLimit = ContextCompat.getColor(context, R.color.apple_red)
    private val colorGrid = ContextCompat.getColor(context, R.color.apple_separator)
    private val colorSecondary = ContextCompat.getColor(context, R.color.apple_secondary_label)
    private val colorLabel = ContextCompat.getColor(context, R.color.apple_label)
    private val colorCallout = context.themeColor(android.R.attr.colorBackgroundFloating)

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = px(1.5f)
        color = colorLabel
    }
    private val refPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = px(1f)
        pathEffect = DashPathEffect(floatArrayOf(px(5f), px(4f)), 0f)
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = px(0.5f)
        color = colorGrid
    }
    private val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = colorLimit
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorSecondary
        textSize = context.perfSp(11f)
    }
    private val tickRightPaint = Paint(tickPaint).apply { textAlign = Paint.Align.RIGHT }
    private val refLabelPaint = Paint(tickPaint).apply { textAlign = Paint.Align.RIGHT }
    private val notePaint = Paint(tickPaint).apply {
        color = colorLimit
        textAlign = Paint.Align.RIGHT
    }
    private val calloutBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = colorCallout
        setShadowLayer(px(6f), 0f, px(2f), 0x33000000)
    }
    private val calloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorLabel
        textSize = context.perfSp(12f)
    }

    private val clipPath = Path()
    private val boxRect = RectF()
    private val dotRadius = px(4f)
    private val ringRadius = px(8f)
    private val padLeft = px(36f)
    private val padRight = px(12f)
    private val padTop = px(34f)
    private val padBottom = px(22f)
    private val targetLabel = context.getString(R.string.slei_perf_target)
    private val limitLabel = context.getString(R.string.slei_perf_limit)
    private val legendCold = context.getString(R.string.slei_perf_legend_cold)
    private val legendPrewarm = context.getString(R.string.slei_perf_legend_prewarm)
    private val legendReused = context.getString(R.string.slei_perf_legend_reused)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.ROOT)

    private var samples: List<PopupSample> = emptyList()
    private var yMaxMs = SleiPerformanceMetrics.LIMIT_POPUP_MS.toDouble()
    private var yMaxLabel = ""
    private var clipNote = ""
    private var firstLabel = ""
    private var lastLabel = ""
    private var selected = -1
    private var calloutLines: Array<String> = emptyArray()
    private var calloutWidth = 0f

    /** Replaces the plotted popups (oldest first). Main thread only. */
    fun setSamples(list: List<PopupSample>) {
        samples = list
        selected = -1
        calloutLines = emptyArray()
        val sorted = list.map { it.durationMs }.sorted()
        val p90 = percentileOf(sorted, 0.9)
        val wanted = max(SleiPerformanceMetrics.LIMIT_POPUP_MS * 1.2, p90 * 1.2)
        yMaxMs = niceCeil(wanted)
        yMaxLabel = yMaxMs.toLong().toString()
        val slowest = sorted.lastOrNull() ?: 0L
        clipNote = if (slowest > yMaxMs) context.getString(R.string.slei_perf_popup_clipped, slowest) else ""
        firstLabel = list.firstOrNull()?.let { timeText(it.wallClockMs) }.orEmpty()
        lastLabel = list.lastOrNull()?.let { timeText(it.wallClockMs) }.orEmpty()
        invalidate()
    }

    private fun px(dp: Float): Float = dp * density

    private fun timeText(wallClockMs: Long): String = timeFormat.format(Date(wallClockMs))

    private fun colorOf(source: PopupViewSource): Int = when (source) {
        PopupViewSource.COLD -> colorCold
        PopupViewSource.PREWARM -> colorPrewarm
        PopupViewSource.REUSED -> colorReused
    }

    private fun legendOf(source: PopupViewSource): String = when (source) {
        PopupViewSource.COLD -> legendCold
        PopupViewSource.PREWARM -> legendPrewarm
        PopupViewSource.REUSED -> legendReused
    }

    private fun xAt(index: Int, count: Int, left: Float, right: Float): Float =
        if (count <= 1) (left + right) / 2f else left + (right - left) * index / (count - 1)

    private fun yAt(ms: Double, top: Float, bottom: Float): Float =
        bottom - (bottom - top) * (min(ms, yMaxMs) / yMaxMs).toFloat()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = samples.size
        if (count == 0) return
        val left = padLeft
        val right = width - padRight
        val top = padTop
        val bottom = height - padBottom

        canvas.drawLine(left, top, right, top, gridPaint)
        canvas.drawLine(left, bottom, right, bottom, gridPaint)
        canvas.drawText("0", left - px(6f), bottom + tickPaint.textSize / 3f, tickRightPaint)
        canvas.drawText(yMaxLabel, left - px(6f), top + tickPaint.textSize / 3f, tickRightPaint)
        drawReference(canvas, SleiPerformanceMetrics.TARGET_POPUP_MS, colorTarget, targetLabel, left, right, top, bottom)
        drawReference(canvas, SleiPerformanceMetrics.LIMIT_POPUP_MS, colorLimit, limitLabel, left, right, top, bottom)

        for (i in 0 until count) {
            val sample = samples[i]
            val x = xAt(i, count, left, right)
            val y = yAt(sample.durationMs.toDouble(), top, bottom)
            dotPaint.color = colorOf(sample.viewSource)
            canvas.drawCircle(x, y, dotRadius, dotPaint)
            if (sample.durationMs > yMaxMs) {
                clipPath.reset()
                clipPath.moveTo(x, top - px(3f))
                clipPath.lineTo(x - px(4f), top - px(9f))
                clipPath.lineTo(x + px(4f), top - px(9f))
                clipPath.close()
                canvas.drawPath(clipPath, clipPaint)
            }
        }
        if (clipNote.isNotEmpty()) canvas.drawText(clipNote, right, top - px(16f), notePaint)
        canvas.drawText(firstLabel, left, bottom + px(16f), tickPaint)
        canvas.drawText(lastLabel, right, bottom + px(16f), tickRightPaint)

        if (selected >= 0 && selected < count) {
            val sample = samples[selected]
            val x = xAt(selected, count, left, right)
            val y = yAt(sample.durationMs.toDouble(), top, bottom)
            ringPaint.color = colorOf(sample.viewSource)
            canvas.drawCircle(x, y, ringRadius, ringPaint)
            drawCallout(canvas, x, y)
        }
    }

    private fun drawReference(
        canvas: Canvas,
        ms: Long,
        color: Int,
        label: String,
        left: Float,
        right: Float,
        top: Float,
        bottom: Float
    ) {
        val y = yAt(ms.toDouble(), top, bottom)
        refPaint.color = color
        canvas.drawLine(left, y, right, y, refPaint)
        refLabelPaint.color = color
        canvas.drawText(label, right, y - px(4f), refLabelPaint)
    }

    private fun drawCallout(canvas: Canvas, x: Float, y: Float) {
        val lineHeight = calloutTextPaint.textSize * 1.35f
        val boxHeight = calloutLines.size * lineHeight + px(12f)
        val minX = px(4f)
        val maxX = width - px(4f) - calloutWidth
        val boxLeft = (x - calloutWidth / 2f).coerceIn(minX, max(minX, maxX))
        val above = y - px(12f) - boxHeight
        val boxTop = if (above >= 0f) above else y + px(12f)
        boxRect.set(boxLeft, boxTop, boxLeft + calloutWidth, boxTop + boxHeight)
        canvas.drawRoundRect(boxRect, px(8f), px(8f), calloutBoxPaint)
        var baseline = boxTop + px(6f) + calloutTextPaint.textSize
        for (line in calloutLines) {
            canvas.drawText(line, boxLeft + px(8f), baseline, calloutTextPaint)
            baseline += lineHeight
        }
    }

    private fun nearestIndex(touchX: Float): Int {
        val count = samples.size
        if (count == 0) return -1
        val left = padLeft
        val right = width - padRight
        var best = -1
        var bestDistance = Float.MAX_VALUE
        for (i in 0 until count) {
            val distance = abs(xAt(i, count, left, right) - touchX)
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return if (bestDistance <= px(14f)) best else -1
    }

    private fun select(index: Int) {
        if (index < 0 || index == selected) {
            selected = -1
            calloutLines = emptyArray()
            invalidate()
            return
        }
        selected = index
        val sample = samples[index]
        val lines = arrayOf(
            timeText(sample.wallClockMs),
            "${sample.durationMs} ms · ${legendOf(sample.viewSource)}",
            context.getString(R.string.slei_perf_callout_service, sample.serviceOrdinal)
        )
        calloutWidth = lines.maxOf { calloutTextPaint.measureText(it) } + px(16f)
        calloutLines = lines
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                select(nearestIndex(event.x))
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }
}
