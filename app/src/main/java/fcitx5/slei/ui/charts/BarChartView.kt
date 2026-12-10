/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.charts

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * 通用柱状图：7 天 / 30 天共用，可选每根柱顶的数值，并绘制近期日均虚线。
 *
 * 交互：点按一根柱子显示提示框（日期 + 字数）；按住后横向拖动可连续切换；再次点按同一柱子取消选中。
 * 整列高度都是点击区域，因此每根柱子的有效宽度为一个槽位（30 天视图中约 10dp）。
 *
 * 几何、文字与颜色在 [setData] / 尺寸变化时预先计算，[onDraw] 中不创建对象。
 * 视图不持有 Fragment 或 Context 之外的引用，无需在销毁时取消任务。
 */
internal class BarChartView(context: Context) : View(context) {
    private var values = LongArray(0)
    private var labels: List<String> = emptyList()
    private var valueTexts: List<String> = emptyList()
    private var tipTexts: List<String> = emptyList()
    private var showValues = true
    private var maximum = 1L
    private var average = 0L
    private var hasAverage = false
    private var averageText = ""

    // 布局缓存：每根柱子 4 个浮点数（left, top, right, bottom）。
    private var barRects = FloatArray(0)
    private var centers = FloatArray(0)
    private var valueYs = FloatArray(0)
    private var plotLeft = 0f
    private var plotRight = 0f
    private var baseline = 0f
    private var slot = 1f
    private var labelY = 0f
    private var averageY = 0f
    private var averageLabelY = 0f

    // 选中与提示框
    private var selectedIndex = -1
    private val calloutRect = RectF()
    private var calloutTextX = 0f
    private var calloutTextY = 0f
    private var calloutText = ""

    private val barRoundRect = RectF()
    private val barRadius = context.dp(4f)
    private val calloutRadius = context.dp(8f)
    private val calloutPadX = context.dp(10f)
    private val calloutPadY = context.dp(6f)
    private val calloutGap = context.dp(6f)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragging = false
    private var downX = 0f
    private var downY = 0f

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_blue)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_label)
        textAlign = Paint.Align.CENTER
        textSize = context.sp(12f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_label)
        textAlign = Paint.Align.CENTER
        textSize = context.sp(10f)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_separator)
        strokeWidth = context.dp(1f)
    }
    private val averagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_secondary_label)
        style = Paint.Style.STROKE
        strokeWidth = context.dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(context.dp(4f), context.dp(4f)), 0f)
    }
    private val averageLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.apple_secondary_label)
        textAlign = Paint.Align.RIGHT
        textSize = context.sp(11f)
    }
    // 提示框反色：背景用主文字色，文字用浮层背景色，明暗模式下都有足够对比。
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
        setPadding(context.dp(8), context.dp(14), context.dp(8), context.dp(12))
    }

    /**
     * @param newLabels 柱下方标签，空串表示不显示
     * @param tipTexts 点按提示框文字（例如 “5月12日 周二 · 1,234 字”）
     * @param formatAverage 日均文字，例如 “日均 1,234”
     */
    fun setData(
        newValues: List<Long>,
        newLabels: List<String>,
        tipTexts: List<String>,
        showValues: Boolean,
        formatAverage: (Long) -> String
    ) {
        val n = newValues.size
        values = LongArray(n) { newValues[it] }
        labels = List(n) { newLabels.getOrElse(it) { "" } }
        this.tipTexts = List(n) { tipTexts.getOrElse(it) { "" } }
        valueTexts = values.map { it.toString() }
        this.showValues = showValues
        maximum = values.maxOrNull()?.coerceAtLeast(1L) ?: 1L
        val sum = values.sum()
        hasAverage = n > 0 && sum > 0L
        average = if (n > 0) (sum.toDouble() / n).roundToLong() else 0L
        averageText = if (hasAverage) formatAverage(average) else ""
        selectedIndex = -1
        calloutRect.setEmpty()
        layoutBars()
        invalidate()
    }

    private fun layoutBars() {
        val n = values.size
        if (n == 0 || width == 0) return
        plotLeft = paddingLeft.toFloat()
        plotRight = (width - paddingRight).toFloat()
        val plotTop = paddingTop + context.dp(16f)
        baseline = height - paddingBottom - context.dp(24f)
        val chartHeight = max(1f, baseline - plotTop)
        slot = (plotRight - plotLeft) / n
        val barWidth = min(slot * 0.6f, context.dp(22f))
        if (barRects.size != n * 4) barRects = FloatArray(n * 4)
        if (centers.size != n) centers = FloatArray(n)
        if (valueYs.size != n) valueYs = FloatArray(n)
        for (i in 0 until n) {
            val center = plotLeft + slot * (i + 0.5f)
            val barTop = baseline - chartHeight * (values[i].toFloat() / maximum.toFloat())
            val r = i * 4
            barRects[r] = center - barWidth / 2f
            barRects[r + 1] = barTop
            barRects[r + 2] = center + barWidth / 2f
            barRects[r + 3] = baseline
            centers[i] = center
            valueYs[i] = max(plotTop - context.dp(3f), barTop - context.dp(5f))
        }
        averageY = baseline - chartHeight * (average.toFloat() / maximum.toFloat())
        averageLabelY = averageY - context.dp(4f)
        labelY = baseline + context.dp(16f)
        if (selectedIndex >= 0) updateCallout()
    }

    private fun updateCallout() {
        val index = selectedIndex
        if (index < 0 || index >= values.size) {
            calloutRect.setEmpty()
            return
        }
        calloutText = tipTexts[index]
        val fm = calloutTextPaint.fontMetrics
        val textHeight = fm.descent - fm.ascent
        val boxWidth = calloutTextPaint.measureText(calloutText) + calloutPadX * 2
        val boxHeight = textHeight + calloutPadY * 2
        val left = (centers[index] - boxWidth / 2f).coerceIn(0f, max(0f, width - boxWidth))
        val boxTop = max(0f, barRects[index * 4 + 1] - calloutGap - boxHeight)
        calloutRect.set(left, boxTop, left + boxWidth, boxTop + boxHeight)
        calloutTextX = left + calloutPadX
        calloutTextY = boxTop + calloutPadY - fm.ascent
    }

    private fun indexAt(x: Float): Int {
        if (values.isEmpty() || slot <= 0f) return -1
        return floor((x - plotLeft) / slot).toInt().coerceIn(0, values.size - 1)
    }

    private fun selectIndex(index: Int) {
        if (index == selectedIndex) return
        selectedIndex = index
        updateCallout()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (values.isEmpty()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 暂不占用手势：纵向滑动仍交给外层 ScrollView。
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
                if (dragging) selectIndex(indexAt(event.x))
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) {
                    // 拖动结束时保留最后选中的柱子
                    dragging = false
                } else {
                    val index = indexAt(event.x)
                    selectIndex(if (index == selectedIndex) -1 else index)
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
        layoutBars()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val n = values.size
        if (n == 0) return
        canvas.drawLine(plotLeft, baseline, plotRight, baseline, axisPaint)
        val dimmed = selectedIndex >= 0
        for (i in 0 until n) {
            if (values[i] <= 0L) continue
            barPaint.alpha = if (dimmed && i != selectedIndex) DIMMED_ALPHA else FULL_ALPHA
            val r = i * 4
            barRoundRect.set(barRects[r], barRects[r + 1], barRects[r + 2], barRects[r + 3])
            canvas.drawRoundRect(barRoundRect, barRadius, barRadius, barPaint)
        }
        if (hasAverage) {
            canvas.drawLine(plotLeft, averageY, plotRight, averageY, averagePaint)
            canvas.drawText(averageText, plotRight, averageLabelY, averageLabelPaint)
        }
        if (showValues) {
            for (i in 0 until n) {
                // 选中柱子的数值由提示框显示，避免重叠
                if (i == selectedIndex) continue
                canvas.drawText(valueTexts[i], centers[i], valueYs[i], valuePaint)
            }
        }
        for (i in 0 until n) {
            val label = labels[i]
            if (label.isNotEmpty()) canvas.drawText(label, centers[i], labelY, labelPaint)
        }
        if (selectedIndex >= 0 && !calloutRect.isEmpty) {
            canvas.drawRoundRect(calloutRect, calloutRadius, calloutRadius, calloutBgPaint)
            canvas.drawText(calloutText, calloutTextX, calloutTextY, calloutTextPaint)
        }
    }

    private companion object {
        const val FULL_ALPHA = 255
        const val DIMMED_ALPHA = 90
    }
}
