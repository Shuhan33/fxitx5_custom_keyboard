/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import fcitx5.slei.stats.InputStatsData
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.ui.charts.BarChartView
import fcitx5.slei.ui.charts.HourHeatView
import fcitx5.slei.ui.charts.dp
import fcitx5.slei.ui.charts.heatAlpha
import fcitx5.slei.ui.charts.resolveColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

/**
 * 输入数据报表：概览 / 本周 / 近 30 天趋势 / 近 7 天小时热力 / 近 30 天应用排行。
 * 只读取 [InputStatsManager.snapshot]，不修改统计数据。
 */
class SleiWeeklyReportFragment : Fragment() {
    private enum class Tab(val labelRes: Int) {
        Week(R.string.slei_this_week),
        Days30(R.string.slei_stats_tab_30d),
        Hours(R.string.slei_stats_tab_hours),
        Apps(R.string.slei_stats_tab_apps)
    }

    private class AppInfo(val label: String, val icon: Drawable?)

    private lateinit var overviewCard: LinearLayout
    private lateinit var todayValue: TextView
    private lateinit var weekValue: TextView
    private lateinit var weekChange: TextView
    private lateinit var streakValue: TextView
    private lateinit var avgValue: TextView
    private lateinit var emptyCard: LinearLayout
    private lateinit var collectionOffNote: TextView
    private lateinit var tabsRow: LinearLayout
    private lateinit var tabButtons: List<TextView>
    private lateinit var weekSubSelector: LinearLayout
    private lateinit var weekSubButtons: List<TextView>
    private lateinit var rangeText: TextView
    private lateinit var chart: BarChartView
    private lateinit var heat: HourHeatView
    private lateinit var heatLegend: LinearLayout
    private lateinit var totalText: TextView
    private lateinit var topWordsTitle: TextView
    private lateinit var topWordsText: TextView
    private lateinit var appsContainer: LinearLayout

    private var snapshot = InputStatsData()
    private var snapshotLoaded = false
    private var selectedTab = Tab.Week
    private var selectedWeeksAgo = 0
    // 应用页异步加载的代次号：切换标签或重绘后，旧任务的结果被丢弃。
    private var appsRenderToken = 0
    // 应用图标与名称缓存，仅在主线程读写。
    private val appCache = HashMap<String, AppInfo>()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val ctx = requireContext()
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(16), ctx.dp(18), ctx.dp(28))
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.apple_grouped_bg))
        }

        content.addView(TextView(ctx).apply {
            text = getString(R.string.slei_weekly_report_title)
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
        })

        overviewCard = buildOverviewCard(ctx)
        content.addView(overviewCard, marginParams(top = ctx.dp(16)))

        emptyCard = buildEmptyCard(ctx)
        emptyCard.visibility = View.GONE
        content.addView(emptyCard, marginParams(top = ctx.dp(16)))

        collectionOffNote = TextView(ctx).apply {
            text = getString(R.string.slei_report_collection_off)
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
            visibility = View.GONE
        }
        content.addView(collectionOffNote, marginParams(top = ctx.dp(12)))

        tabsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(10).toFloat())
        }
        tabButtons = Tab.entries.map { tab ->
            TextView(ctx).apply {
                text = getString(tab.labelRes)
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = ctx.dp(44)
                setPadding(ctx.dp(8), ctx.dp(9), ctx.dp(8), ctx.dp(9))
                setOnClickListener {
                    selectedTab = tab
                    render()
                }
            }.also { tabsRow.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        }
        content.addView(tabsRow, marginParams(top = ctx.dp(16)))

        weekSubSelector = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(10).toFloat())
        }
        val weekLabels = listOf(R.string.slei_this_week, R.string.slei_last_week, R.string.slei_two_weeks_ago)
        weekSubButtons = weekLabels.mapIndexed { index, label ->
            TextView(ctx).apply {
                text = getString(label)
                textSize = 13f
                gravity = Gravity.CENTER
                minHeight = ctx.dp(44)
                setPadding(ctx.dp(6), ctx.dp(8), ctx.dp(6), ctx.dp(8))
                setOnClickListener {
                    selectedWeeksAgo = index
                    render()
                }
            }.also {
                weekSubSelector.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        content.addView(weekSubSelector, marginParams(top = ctx.dp(10)))

        rangeText = TextView(ctx).apply {
            textSize = 14f
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
        }
        content.addView(rangeText, marginParams(top = ctx.dp(16)))

        chart = BarChartView(ctx)
        content.addView(
            chart,
            marginParams(height = ctx.dp(250), top = ctx.dp(8)).apply {
                leftMargin = 0; rightMargin = 0
            }
        )

        heat = HourHeatView(ctx)
        content.addView(
            heat,
            marginParams(height = ctx.dp(210), top = ctx.dp(8)).apply {
                leftMargin = 0; rightMargin = 0
            }
        )

        heatLegend = buildHeatLegend(ctx)
        content.addView(heatLegend, marginParams(top = ctx.dp(8)))

        totalText = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
            setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(12).toFloat())
        }
        content.addView(totalText, marginParams(top = ctx.dp(12)))

        topWordsTitle = TextView(ctx).apply {
            text = getString(R.string.slei_weekly_top_words)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
        }
        content.addView(topWordsTitle, marginParams(top = ctx.dp(22)))

        topWordsText = TextView(ctx).apply {
            textSize = 16f
            setLineSpacing(0f, 1.25f)
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
            setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(12).toFloat())
        }
        content.addView(topWordsText, marginParams(top = ctx.dp(8)))

        appsContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(12).toFloat())
        }
        content.addView(appsContainer, marginParams(top = ctx.dp(8)))

        // 快照加载前保持隐藏，避免先闪出空白内容
        listOf(overviewCard, tabsRow, rangeText, totalText).forEach { it.visibility = View.GONE }
        showSections(chartShown = false, heatShown = false, appsShown = false, weekShown = false)

        return ScrollView(ctx).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            snapshot = InputStatsManager.snapshot()
            snapshotLoaded = true
            render()
        }
    }

    private fun render() {
        // 快照未加载前不显示任何占位数字，避免闪烁成 0。
        if (!snapshotLoaded) return
        collectionOffNote.visibility = vis(!InputStatsManager.isCollectionEnabled())
        if (!hasAnyData()) {
            emptyCard.visibility = View.VISIBLE
            overviewCard.visibility = View.GONE
            tabsRow.visibility = View.GONE
            showSections(chartShown = false, heatShown = false, appsShown = false, weekShown = false)
            rangeText.visibility = View.GONE
            totalText.visibility = View.GONE
            return
        }
        emptyCard.visibility = View.GONE
        overviewCard.visibility = View.VISIBLE
        tabsRow.visibility = View.VISIBLE
        rangeText.visibility = View.VISIBLE
        totalText.visibility = View.VISIBLE
        styleTabs()
        renderOverview()
        when (selectedTab) {
            Tab.Week -> renderWeek()
            Tab.Days30 -> renderDays30()
            Tab.Hours -> renderHours()
            Tab.Apps -> renderApps()
        }
    }

    private fun hasAnyData(): Boolean =
        snapshot.totalCharacters > 0L || snapshot.dailyCharacters.values.any { it > 0L }

    private fun vis(shown: Boolean): Int = if (shown) View.VISIBLE else View.GONE

    private fun showSections(chartShown: Boolean, heatShown: Boolean, appsShown: Boolean, weekShown: Boolean) {
        chart.visibility = vis(chartShown)
        heat.visibility = vis(heatShown)
        heatLegend.visibility = vis(heatShown)
        appsContainer.visibility = vis(appsShown)
        weekSubSelector.visibility = vis(weekShown)
        topWordsTitle.visibility = vis(weekShown)
        topWordsText.visibility = vis(weekShown)
    }

    private fun styleTabs() {
        val ctx = requireContext()
        val labelColor = ContextCompat.getColor(ctx, R.color.apple_label)
        val blue = ContextCompat.getColor(ctx, R.color.apple_blue)
        Tab.entries.forEachIndexed { index, tab ->
            val button = tabButtons[index]
            val selected = tab == selectedTab
            button.setTextColor(if (selected) ctx.getColor(R.color.settings_on_primary) else labelColor)
            button.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            button.background = if (selected) rounded(blue, ctx.dp(9).toFloat()) else null
            button.isSelected = selected
        }
    }

    private fun styleWeekButtons() {
        val ctx = requireContext()
        val labelColor = ContextCompat.getColor(ctx, R.color.apple_label)
        val blue = ContextCompat.getColor(ctx, R.color.apple_blue)
        weekSubButtons.forEachIndexed { index, button ->
            val selected = index == selectedWeeksAgo
            button.setTextColor(if (selected) ctx.getColor(R.color.settings_on_primary) else labelColor)
            button.background = if (selected) rounded(blue, ctx.dp(9).toFloat()) else null
            button.isSelected = selected
        }
    }

    private fun renderOverview() {
        val daily = snapshot.dailyCharacters
        val today = lastDays(1).first()
        todayValue.text = numberOf(daily[today] ?: 0L)

        val thisWeekDays = weekDays(0)
        val lastWeekDays = weekDays(1)
        val thisWeekSum = thisWeekDays.sumOf { daily[it] ?: 0L }
        // 与上周同期比较：本周只到今天为止，避免周初与整周对比造成误导。
        val elapsed = (thisWeekDays.indexOf(today) + 1).takeIf { it > 0 } ?: 7
        val lastWeekSameSpan = lastWeekDays.take(elapsed).sumOf { daily[it] ?: 0L }
        weekValue.text = numberOf(thisWeekSum)
        weekChange.text = when {
            lastWeekSameSpan <= 0L -> getString(R.string.slei_overview_week_none)
            thisWeekSum == lastWeekSameSpan -> getString(R.string.slei_overview_week_flat)
            thisWeekSum > lastWeekSameSpan -> {
                weekChange.setTextColor(ContextCompat.getColor(requireContext(), R.color.apple_blue))
                getString(R.string.slei_overview_week_up, percentChange(thisWeekSum, lastWeekSameSpan))
            }
            else -> {
                weekChange.setTextColor(ContextCompat.getColor(requireContext(), R.color.apple_secondary_label))
                getString(R.string.slei_overview_week_down, percentChange(thisWeekSum, lastWeekSameSpan))
            }
        }

        val streak = consecutiveDays(daily, today)
        streakValue.text = if (streak >= RETAINED_DAYS) {
            getString(R.string.slei_overview_days_capped, RETAINED_DAYS)
        } else {
            getString(R.string.slei_overview_days, streak)
        }

        val last30 = lastDays(30).sumOf { daily[it] ?: 0L }
        avgValue.text = numberOf(last30 / 30L)
    }

    /** 从今天（若今天无数据则从昨天）起向前连续有字数的天数，最多统计保留的天数。 */
    private fun consecutiveDays(daily: Map<String, Long>, today: String): Int {
        var cursor = if ((daily[today] ?: 0L) > 0L) today else shiftDay(today, -1)
        var count = 0
        while (count < RETAINED_DAYS && (daily[cursor] ?: 0L) > 0L) {
            count++
            cursor = shiftDay(cursor, -1)
        }
        return count
    }

    private fun percentChange(current: Long, base: Long): Long = abs((current - base) * 100L / base)

    private fun renderWeek() {
        showSections(chartShown = true, heatShown = false, appsShown = false, weekShown = true)
        styleWeekButtons()
        val days = weekDays(selectedWeeksAgo)
        val values = days.map { snapshot.dailyCharacters[it] ?: 0L }
        val weekKey = days.first()
        val top = snapshot.weeklyPhraseFrequency[weekKey].orEmpty().entries
            .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
            .take(10)

        rangeText.text = getString(R.string.slei_week_range, displayDate(days.first()), displayDate(days.last()))
        val total = values.sum()
        val average = averageOf(values)
        chart.setData(values, WEEKDAY_LABELS, tipTexts(days, values), showValues = true) { averageLabel(it) }
        chart.contentDescription = getString(
            R.string.slei_chart_desc,
            displayDate(days.first()),
            displayDate(days.last()),
            total,
            average
        )
        totalText.text = getString(R.string.slei_week_total, total)
        topWordsText.text = if (top.isEmpty()) {
            getString(R.string.slei_weekly_no_words)
        } else {
            top.mapIndexed { index, entry -> "${index + 1}. ${entry.key}    ${entry.value} 次" }.joinToString("\n")
        }
    }

    private fun renderDays30() {
        showSections(chartShown = true, heatShown = false, appsShown = false, weekShown = false)
        val days = lastDays(30)
        val values = days.map { snapshot.dailyCharacters[it] ?: 0L }
        val labels = days.mapIndexed { index, day ->
            if (index % 5 == 0) shortDate(day) else ""
        }
        rangeText.text = getString(R.string.slei_week_range, displayDate(days.first()), displayDate(days.last()))
        chart.setData(values, labels, tipTexts(days, values), showValues = false) { averageLabel(it) }
        chart.contentDescription = getString(
            R.string.slei_chart_desc,
            displayDate(days.first()),
            displayDate(days.last()),
            values.sum(),
            averageOf(values)
        )
        totalText.text = getString(R.string.slei_stats_days30_total, values.sum())
    }

    private fun renderHours() {
        showSections(chartShown = false, heatShown = true, appsShown = false, weekShown = false)
        val days = lastDays(7)
        val rows = days.asReversed().map { day ->
            // 逆序后首项是今天
            val label = if (day == days.last()) "今天" else day.substring(8)
            val hours = snapshot.hourlyByDay[day].orEmpty()
            val values = LongArray(24) { hours[it] ?: 0L }
            val weekday = weekdayName(day)
            val tips = List(24) { hour ->
                getString(R.string.slei_heat_tip, weekday, hour, values[hour])
            }
            HourHeatView.Row(label, values, tips)
        }
        rangeText.text = getString(
            R.string.slei_week_range,
            displayDate(days.first()),
            displayDate(days.last())
        ) + "（每列 1 小时，最深色为该时段峰值）"
        heat.setRows(rows)
        val total = snapshot.hourlyByDay.filterKeys { it in days.toSet() }
            .values.sumOf { it.values.sum() }
        heat.contentDescription = getString(R.string.slei_heat_desc, total)
        totalText.text = getString(R.string.slei_stats_hours_total, total)
    }

    private fun renderApps() {
        showSections(chartShown = false, heatShown = false, appsShown = true, weekShown = false)
        val window = lastDays(30).toSet()
        val perApp = HashMap<String, Long>()
        snapshot.charactersByAppByDay.forEach { (day, apps) ->
            if (day in window) apps.forEach { (pkg, value) ->
                perApp[pkg] = (perApp[pkg] ?: 0L) + value
            }
        }
        val total = perApp.values.sum()
        rangeText.text = getString(R.string.slei_stats_apps_range)
        totalText.text = if (total > 0L) {
            getString(R.string.slei_stats_days30_total, total)
        } else {
            getString(R.string.slei_stats_apps_none)
        }

        val ctx = requireContext()
        appsContainer.removeAllViews()
        if (total <= 0L) {
            appsContainer.addView(TextView(ctx).apply {
                text = getString(R.string.slei_stats_apps_none)
                textSize = 16f
                setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
                setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
            })
            return
        }

        val ranked = perApp.entries.sortedWith(
            compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key }
        )
        val top = ranked.take(APP_ROW_LIMIT)
        val others = ranked.drop(APP_ROW_LIMIT).sumOf { it.value }
        val token = ++appsRenderToken
        viewLifecycleOwner.lifecycleScope.launch {
            val infos = loadAppInfos(top.map { it.key })
            if (token != appsRenderToken || selectedTab != Tab.Apps) return@launch
            buildAppRows(top, others, total, infos)
        }
    }

    /** 在后台线程读取应用名称与图标，结果写入缓存；返回值仅在主线程使用。 */
    private suspend fun loadAppInfos(packages: List<String>): Map<String, AppInfo> {
        val missing = packages.filterNot { appCache.containsKey(it) }
        if (missing.isEmpty()) return appCache
        val pm = requireContext().packageManager
        val loaded = withContext(Dispatchers.IO) {
            missing.associateWith { pkg ->
                val label = runCatching { pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString() }
                    .getOrDefault(pkg)
                val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                AppInfo(label, icon)
            }
        }
        appCache.putAll(loaded)
        return appCache
    }

    private fun buildAppRows(
        top: List<Map.Entry<String, Long>>,
        others: Long,
        total: Long,
        infos: Map<String, AppInfo>
    ) {
        val ctx = context ?: return
        appsContainer.removeAllViews()
        val maxValue = top.firstOrNull()?.value ?: 0L
        top.forEachIndexed { index, entry ->
            val info = infos[entry.key]
            val label = info?.label ?: entry.key
            val icon = info?.icon ?: fallbackIcon(ctx)
            if (index > 0) appsContainer.addView(divider(ctx))
            appsContainer.addView(appRow(ctx, label, icon, entry.value, maxValue, total))
        }
        if (others > 0L) {
            if (top.isNotEmpty()) appsContainer.addView(divider(ctx))
            val placeholder = rounded(ContextCompat.getColor(ctx, R.color.apple_separator), ctx.dp(6).toFloat())
            appsContainer.addView(
                appRow(ctx, getString(R.string.slei_apps_other), placeholder, others, maxValue, total)
            )
        }
    }

    private fun appRow(ctx: Context, label: String, icon: Drawable, value: Long, maxValue: Long, total: Long): LinearLayout {
        val percent = if (total > 0L) value * 100L / total else 0L
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.dp(16), ctx.dp(10), ctx.dp(16), ctx.dp(10))
            contentDescription = getString(R.string.slei_app_row_desc, label, value, percent)
            addView(
                ImageView(ctx).apply {
                    setImageDrawable(icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                },
                LinearLayout.LayoutParams(ctx.dp(28), ctx.dp(28))
            )
            val column = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(
                    TextView(ctx).apply {
                        text = label
                        textSize = 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
                addView(
                    barTrack(ctx, value, maxValue),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(8)).apply {
                        topMargin = ctx.dp(6)
                    }
                )
            }
            addView(
                column,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = ctx.dp(12)
                    marginEnd = ctx.dp(12)
                }
            )
            addView(
                TextView(ctx).apply {
                    text = getString(R.string.slei_app_value, value, percent)
                    textSize = 13f
                    gravity = Gravity.END
                    setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    /** 比例条：左侧为本行字数，右侧为与最大值的差；两段按权重分配，宽度与字数成正比（相对榜首）。 */
    private fun barTrack(ctx: Context, value: Long, maxValue: Long): LinearLayout {
        val track = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(ContextCompat.getColor(ctx, R.color.apple_separator), ctx.dp(4).toFloat())
        }
        track.addView(
            View(ctx).apply {
                background = rounded(ContextCompat.getColor(ctx, R.color.apple_blue), ctx.dp(4).toFloat())
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, value.coerceAtLeast(0L).toFloat())
        )
        track.addView(
            View(ctx),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (maxValue - value).coerceAtLeast(0L).toFloat())
        )
        return track
    }

    private fun divider(ctx: Context): View = View(ctx).apply {
        setBackgroundColor(ContextCompat.getColor(ctx, R.color.apple_separator))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(1)).apply {
            marginStart = ctx.dp(56)
        }
    }

    private fun fallbackIcon(ctx: Context): Drawable =
        ContextCompat.getDrawable(ctx, android.R.drawable.sym_def_app_icon)
            ?: rounded(ContextCompat.getColor(ctx, R.color.apple_separator), ctx.dp(6).toFloat())

    private fun buildOverviewCard(ctx: Context): LinearLayout {
        todayValue = metricValue(ctx)
        weekValue = metricValue(ctx)
        weekChange = TextView(ctx).apply {
            textSize = 13f
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
        }
        streakValue = metricValue(ctx)
        avgValue = metricValue(ctx)
        val firstRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(metricCell(ctx, R.string.slei_overview_today, todayValue, null), cellParams(ctx))
            addView(metricCell(ctx, R.string.slei_overview_week, weekValue, weekChange), cellParams(ctx))
        }
        val secondRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(metricCell(ctx, R.string.slei_overview_streak, streakValue, null), cellParams(ctx))
            addView(metricCell(ctx, R.string.slei_overview_avg30, avgValue, null), cellParams(ctx))
        }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
            background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(12).toFloat())
            addView(firstRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(
                secondRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(14)
                }
            )
        }
    }

    private fun metricValue(ctx: Context): TextView = TextView(ctx).apply {
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
    }

    private fun metricCell(ctx: Context, labelRes: Int, value: TextView, extra: TextView?): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = getString(labelRes)
                textSize = 13f
                setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
            })
            addView(value, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ctx.dp(2)
            })
            if (extra != null) {
                addView(extra, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = ctx.dp(2)
                })
            }
        }

    private fun cellParams(ctx: Context) =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = ctx.dp(8)
        }

    private fun buildEmptyCard(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(ctx.dp(24), ctx.dp(28), ctx.dp(24), ctx.dp(28))
        background = rounded(ctx.resolveColor(android.R.attr.colorBackgroundFloating), ctx.dp(12).toFloat())
        addView(TextView(ctx).apply {
            text = getString(R.string.slei_report_empty_title)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER_HORIZONTAL
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
        })
        addView(TextView(ctx).apply {
            text = getString(R.string.slei_report_empty_hint)
            textSize = 15f
            gravity = Gravity.CENTER_HORIZONTAL
            setLineSpacing(0f, 1.3f)
            setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = ctx.dp(8)
        })
    }

    private fun buildHeatLegend(ctx: Context): LinearLayout {
        val base = ContextCompat.getColor(ctx, R.color.apple_blue)
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(legendText(ctx, R.string.slei_heat_legend_less), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            listOf(0.1f, 0.3f, 0.5f, 0.75f, 1f).forEach { ratio ->
                addView(
                    View(ctx).apply {
                        background = rounded(
                            ColorUtils.setAlphaComponent(base, heatAlpha(ratio)),
                            ctx.dp(3).toFloat()
                        )
                    },
                    LinearLayout.LayoutParams(ctx.dp(14), ctx.dp(14)).apply { marginStart = ctx.dp(4) }
                )
            }
            addView(legendText(ctx, R.string.slei_heat_legend_more), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = ctx.dp(4)
            })
        }
    }

    private fun legendText(ctx: Context, labelRes: Int): TextView = TextView(ctx).apply {
        text = getString(labelRes)
        textSize = 11f
        setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
    }

    private fun tipTexts(days: List<String>, values: List<Long>): List<String> =
        days.mapIndexed { index, day ->
            getString(R.string.slei_chart_tip, displayDate(day), weekdayName(day), values[index])
        }

    private fun averageOf(values: List<Long>): Long = if (values.isEmpty()) 0L else values.sum() / values.size

    private fun averageLabel(value: Long): String = getString(R.string.slei_chart_average, value)

    private fun numberOf(value: Long): String = String.format(Locale.getDefault(), "%,d", value)

    private fun lastDays(count: Int): List<String> {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -(count - 1))
        }
        return (0 until count).map {
            parser.format(calendar.time).also { _ -> calendar.add(Calendar.DAY_OF_YEAR, 1) }
        }
    }

    private fun weekDays(weeksAgo: Int): List<String> {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val start = parser.parse(InputStatsManager.weekStartKey(weeksAgo)) ?: return emptyList()
        val calendar = Calendar.getInstance().apply { time = start }
        return List(7) {
            parser.format(calendar.time).also { calendar.add(Calendar.DAY_OF_YEAR, 1) }
        }
    }

    private fun shiftDay(key: String, delta: Int): String {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val date = runCatching { parser.parse(key) }.getOrNull() ?: return key
        val calendar = Calendar.getInstance().apply {
            time = date
            add(Calendar.DAY_OF_YEAR, delta)
        }
        return parser.format(calendar.time)
    }

    private fun displayDate(value: String): String = runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        SimpleDateFormat("MM月dd日", Locale.SIMPLIFIED_CHINESE).format(parser.parse(value)!!)
    }.getOrDefault(value)

    private fun shortDate(value: String): String = runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        SimpleDateFormat("M/d", Locale.SIMPLIFIED_CHINESE).format(parser.parse(value)!!)
    }.getOrDefault(value)

    private fun weekdayName(value: String): String = runCatching {
        val parser = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        SimpleDateFormat("EEE", Locale.SIMPLIFIED_CHINESE).format(parser.parse(value)!!)
    }.getOrDefault("")

    private fun marginParams(
        width: Int = ViewGroup.LayoutParams.MATCH_PARENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        top: Int = 0
    ) = LinearLayout.LayoutParams(width, height).apply { topMargin = top }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply {
        cornerRadius = radius
        setColor(color)
    }

    private companion object {
        val WEEKDAY_LABELS = listOf("一", "二", "三", "四", "五", "六", "日")
        // 与 InputStatsManager 保留的日粒度天数一致（35 天）；达到上限时显示保留天数加号。
        const val RETAINED_DAYS = 35
        const val APP_ROW_LIMIT = 8
    }
}
