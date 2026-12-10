/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.charts

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 单元格透明度，ratio 取 0..1（相对峰值）。图例与网格共用同一刻度。 */
internal fun heatAlpha(ratio: Float): Int = (18 + 237 * ratio).toInt().coerceIn(24, 255)

/**
 * 近 N 天 × 24 小时的输入热力网格。点按单元格显示提示框（星期 + 小时 + 字数）。
 *
 * [Row.tips] 由调用方预先格式化（长度 24），视图不保存任何 Fragment / Lambda 引用。
 * 网格的行序与旧版一致：最后一行（底部）为列表首项（今天）。
 */
internal class HourHeatView(context: Context) : View(context) {

    class Row(val label: String, val values: LongArray, val tips: List<String>)

    private var rows: List<Row> = emptyList()
    private var cells = LongArray(0) // 行 × 24 小时，平铺存储，onDraw 只读
    private var maximum = 1L

    // 布局缓存（setRows / onSizeChanged 中计算）
    private var gridLeft = 0f
    private var gridBottom = 0f
    private var cellWidth = 1f
    private var rowHeight = 1f
    private var gutterCenterX = 0f
    private var hourLabelY = 0f

    // 选中与提示框
    private var selectedRow = -1
    private var selectedHour = -1
    private val calloutRect = RectF()
    private var calloutText = ""
    private var calloutTextX = 0f
    private var calloutTextY = 0f
    private var dragging = false
    private var downX = 0f
    private var downY = 0f
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val gutterWidth = context.dp(22f)
    private val cellInset = context.dp(1f)
    private val cellRadius = context.dp(2.5f)
    private val calloutRadius = context.dp(8f)
    private val calloutPadX = context.dp(10f)
    private val calloutPadY = context.dp(6f)
    private val calloutGap = context.dp(6f)
    private val cellRect = RectF()
    private val selectionRect = RectF()
    private val hourMarks = intArrayOf(0, 6, 12, 18)
    private val hourMarkTexts = listOf("0", "6", "12", "18")

    private val baseColor = ContextCompat.getColor(context, R.color.apple_blue)
    private val emptyColor = ContextCompat.getColor(context, R.color.apple_separator)
    private val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gutterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_secondary_label)
        textAlign = Paint.Align.CENTER
        textSize = context.sp(10f)
    }
    private val hourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_secondary_label)
        textAlign = Paint.Align.CENTER
        textSize = context.sp(10f)
    }
    private val selectionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_label)
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1.5f)
    }
    private val calloutBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_label)
    }
    private val calloutTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.resolveColor(android.R.attr.colorBackgroundFloating)
        textSize = context.sp(13f)
        typeface = Typeface.DEFAULT_BOLD
    }

    init {
        background = GradientDrawable().apply {
            cornerRadius = context.dp(12f)
            setColor(context.resolveColor(android.R.attr.colorBackgroundFloating))
        }
        setPadding(context.dp(10), context.dp(14), context.dp(10), context.dp(12))
    }

    fun setRows(newRows: List<Row>) {
        rows = newRows
        cells = LongArray(newRows.size * 24)
        var peak = 0L
        newRows.forEachIndexed { rowIndex, row ->
            for (hour in 0 until 24) {
                val value = row.values.getOrElse(hour) { 0L }
                cells[rowIndex * 24 + hour] = value
                if (value > peak) peak = value
            }
        }
        maximum = peak.coerceAtLeast(1L)
        selectedRow = -1
        selectedHour = -1
        calloutRect.setEmpty()
        layoutGrid()
        invalidate()
    }

    private fun layoutGrid() {
        if (rows.isEmpty() || width == 0) return
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        val topEdge = paddingTop.toFloat()
        val bottom = height - paddingBottom - context.dp(14f)
        gridLeft = left + gutterWidth
        cellWidth = (right - gridLeft) / 24f
        rowHeight = min(cellWidth, (bottom - topEdge) / rows.size)
        gridBottom = bottom
        gutterCenterX = left + gutterWidth / 2f
        hourLabelY = bottom + context.dp(11f)
        if (selectedRow >= 0) updateCallout()
    }

    private fun rowAt(y: Float): Int {
        if (rows.isEmpty() || rowHeight <= 0f) return -1
        return floor((gridBottom - y) / rowHeight).toInt().coerceIn(0, rows.size - 1)
    }

    private fun hourAt(x: Float): Int {
        if (cellWidth <= 0f || x < gridLeft) return -1
        return floor((x - gridLeft) / cellWidth).toInt().coerceIn(0, 23)
    }

    private fun selectCell(x: Float, y: Float) {
        val row = rowAt(y)
        val hour = hourAt(x)
        if (row < 0 || hour < 0) {
            clearSelection()
            return
        }
        if (row == selectedRow && hour == selectedHour) return
        selectedRow = row
        selectedHour = hour
        updateCallout()
        invalidate()
    }

    private fun clearSelection() {
        if (selectedRow < 0 && selectedHour < 0) return
        selectedRow = -1
        selectedHour = -1
        calloutRect.setEmpty()
        invalidate()
    }

    private fun updateCallout() {
        val row = selectedRow
        val hour = selectedHour
        if (row < 0 || hour < 0 || row >= rows.size) {
            calloutRect.setEmpty()
            return
        }
        calloutText = rows[row].tips.getOrElse(hour) { "" }
        val fm = calloutTextPaint.fontMetrics
        val boxWidth = calloutTextPaint.measureText(calloutText) + calloutPadX * 2
        val boxHeight = (fm.descent - fm.ascent) + calloutPadY * 2
        val cellCenterX = gridLeft + cellWidth * (hour + 0.5f)
        val rowTop = gridBottom - rowHeight * (row + 1)
        val left = (cellCenterX - boxWidth / 2f).coerceIn(0f, max(0f, width - boxWidth))
        val above = rowTop - calloutGap - boxHeight
        val boxTop = if (above >= 0f) above else (rowTop + rowHeight + calloutGap).coerceIn(0f, max(0f, height - boxHeight))
        calloutRect.set(left, boxTop, left + boxWidth, boxTop + boxHeight)
        calloutTextX = left + calloutPadX
        calloutTextY = boxTop + calloutPadY - fm.ascent
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (rows.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                dragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(event.x - downX)
                val dy = abs(event.y - downY)
                if (!dragging && dx > touchSlop && dx > dy) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) selectCell(event.x, event.y)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    dragging = false
                } else {
                    val sameCell = rowAt(event.y) == selectedRow && hourAt(event.x) == selectedHour
                    if (sameCell) clearSelection() else selectCell(event.x, event.y)
                    performClick()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutGrid()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = rows.size
        if (n == 0) return
        val labelOffset = (gutterPaint.ascent() + gutterPaint.descent()) / 2f
        for (rowIndex in 0 until n) {
            val rowTop = gridBottom - rowHeight * (rowIndex + 1)
            canvas.drawText(
                rows[rowIndex].label,
                gutterCenterX,
                rowTop + rowHeight / 2f - labelOffset,
                gutterPaint
            )
            for (hour in 0 until 24) {
                val value = cells[rowIndex * 24 + hour]
                if (value <= 0L) {
                    cellPaint.color = emptyColor
                    cellPaint.alpha = EMPTY_ALPHA // 空格子不喧宾夺主
                } else {
                    cellPaint.color = baseColor
                    cellPaint.alpha = heatAlpha(value.toFloat() / maximum)
                }
                val cellLeft = gridLeft + cellWidth * hour
                cellRect.set(
                    cellLeft + cellInset,
                    rowTop + cellInset * 2,
                    cellLeft + cellWidth - cellInset,
                    rowTop + rowHeight - cellInset * 2
                )
                canvas.drawRoundRect(cellRect, cellRadius, cellRadius, cellPaint)
            }
        }
        if (selectedRow >= 0 && selectedRow < n && selectedHour >= 0) {
            val rowTop = gridBottom - rowHeight * (selectedRow + 1)
            val cellLeft = gridLeft + cellWidth * selectedHour
            selectionRect.set(
                cellLeft + cellInset,
                rowTop + cellInset * 2,
                cellLeft + cellWidth - cellInset,
                rowTop + rowHeight - cellInset * 2
            )
            canvas.drawRoundRect(selectionRect, cellRadius, cellRadius, selectionPaint)
        }
        for (i in hourMarks.indices) {
            canvas.drawText(
                hourMarkTexts[i],
                gridLeft + cellWidth * hourMarks[i] + cellWidth / 2f,
                hourLabelY,
                hourPaint
            )
        }
        if (selectedRow >= 0 && !calloutRect.isEmpty) {
            canvas.drawRoundRect(calloutRect, calloutRadius, calloutRadius, calloutBgPaint)
            canvas.drawText(calloutText, calloutTextX, calloutTextY, calloutTextPaint)
        }
    }

    private companion object {
        const val EMPTY_ALPHA = 60
    }
}
