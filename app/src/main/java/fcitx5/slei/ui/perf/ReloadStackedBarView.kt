/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.perf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import java.util.Locale
import kotlin.math.max

/**
 * One stacked bar per keyboard: the top-level reloadLayout segments in [PerfPalette] order, with
 * the unattributed remainder last. All bars share one scale, the largest total.
 */
class ReloadStackedBarView(context: Context) : View(context) {

    /** [segmentsMs] has one entry per [PerfPalette.segmentColorRes] colour, unattributed last. */
    class Row(val label: String, val segmentsMs: DoubleArray, val totalMs: Double)

    private val density = context.resources.displayMetrics.density
    private val segmentColors = IntArray(PerfPalette.segmentColorRes.size) { index ->
        ContextCompat.getColor(context, PerfPalette.segmentColorRes[index])
    }
    private val colorLabel = ContextCompat.getColor(context, R.color.apple_label)
    private val colorSecondary = ContextCompat.getColor(context, R.color.apple_secondary_label)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorLabel
        textSize = context.perfSp(13f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = colorSecondary
        textSize = context.perfSp(12f)
        textAlign = Paint.Align.RIGHT
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rowHeight = px(48f)
    private val barHeight = px(14f)

    private var rows: List<Row> = emptyList()
    private var totalLabels: Array<String> = emptyArray()
    private var maxTotal = 1.0

    /** Replaces the rows (one per keyboard). Main thread only. */
    fun setRows(list: List<Row>) {
        rows = list
        maxTotal = max(1.0, list.maxOfOrNull { it.totalMs } ?: 1.0)
        totalLabels = Array(list.size) { index -> String.format(Locale.ROOT, "%.1f ms", list[index].totalMs) }
        requestLayout()
        invalidate()
    }

    private fun px(dp: Float): Float = dp * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val wanted = (rows.size * rowHeight).toInt()
        setMeasuredDimension(
            MeasureSpec.getSize(widthMeasureSpec),
            resolveSize(wanted, heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val right = width.toFloat()
        for (i in rows.indices) {
            val row = rows[i]
            val top = i * rowHeight
            canvas.drawText(row.label, 0f, top + px(14f), labelPaint)
            canvas.drawText(totalLabels[i], right, top + px(14f), valuePaint)
            val barTop = top + px(24f)
            val barBottom = barTop + barHeight
            var x = 0f
            val segments = row.segmentsMs
            for (s in segments.indices) {
                val ms = segments[s]
                if (ms <= 0.0) continue
                val w = (ms / maxTotal * right).toFloat()
                barPaint.color = segmentColors[s]
                canvas.drawRect(x, barTop, x + w, barBottom, barPaint)
                x += w
            }
        }
    }
}
