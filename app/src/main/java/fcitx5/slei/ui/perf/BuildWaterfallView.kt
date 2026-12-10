/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.perf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.View.MeasureSpec
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import kotlin.math.max

/**
 * Waterfall of one InputView build: one row per stage, each bar spanning the stage's start and
 * end offset from the build start. The slowest stage is highlighted. Labels are set by [setStages].
 */
class BuildWaterfallView(context: Context) : View(context) {

    /** One stage: [startMs] and [endMs] are offsets from the start of the build. */
    class Stage(val label: String, val startMs: Long, val endMs: Long)

    private val density = context.resources.displayMetrics.density
    private val colorBar = ContextCompat.getColor(context, R.color.apple_blue)
    private val colorHot = ContextCompat.getColor(context, R.color.apple_orange)
    private val colorLabel = ContextCompat.getColor(context, R.color.apple_label)
    private val colorSecondary = ContextCompat.getColor(context, R.color.apple_secondary_label)

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorLabel
        textSize = context.perfSp(13f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorSecondary
        textSize = context.perfSp(12f)
    }
    private val boxRect = RectF()
    private val rowHeight = px(30f)
    private val barHeight = px(12f)
    private val labelColumnFraction = 0.36f
    private val valueColumnWidth = px(64f)

    private var stages: List<Stage> = emptyList()
    private var valueLabels: Array<String> = emptyArray()
    private var totalMs = 1L
    private var hottest = -1

    /** Replaces the stages (in build order). Main thread only. */
    fun setStages(list: List<Stage>) {
        stages = list
        totalMs = max(1L, list.maxOfOrNull { it.endMs } ?: 1L)
        valueLabels = Array(list.size) { index ->
            "${list[index].endMs - list[index].startMs} ms"
        }
        hottest = list.indices.maxByOrNull { list[it].endMs - list[it].startMs } ?: -1
        requestLayout()
        invalidate()
    }

    private fun px(dp: Float): Float = dp * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wanted = (max(1, stages.size) * rowHeight).toInt()
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(wanted, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = stages.size
        if (count == 0) return
        val labelColumn = width * labelColumnFraction
        val barLeft = labelColumn + px(8f)
        val barRight = width - valueColumnWidth
        val barSpan = max(1f, barRight - barLeft)
        for (i in 0 until count) {
            val stage = stages[i]
            val centerY = i * rowHeight + rowHeight / 2f
            canvas.drawText(stage.label, 0f, centerY + labelPaint.textSize / 3f, labelPaint)
            val startX = barLeft + barSpan * stage.startMs / totalMs
            val endX = barLeft + barSpan * stage.endMs / totalMs
            boxRect.set(startX, centerY - barHeight / 2f, max(endX, startX + px(2f)), centerY + barHeight / 2f)
            barPaint.color = if (i == hottest) colorHot else colorBar
            canvas.drawRoundRect(boxRect, px(3f), px(3f), barPaint)
            canvas.drawText(valueLabels[i], boxRect.right + px(6f), centerY + valuePaint.textSize / 3f, valuePaint)
        }
    }
}
