/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.ColorRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.ui.charts.BarChartView
import fcitx5.slei.ui.charts.dp
import fcitx5.slei.voice.VoiceCall
import fcitx5.slei.voice.VoiceError
import fcitx5.slei.voice.VoiceProvider
import fcitx5.slei.voice.VoiceSettings
import fcitx5.slei.voice.VoiceTotals
import fcitx5.slei.voice.VoiceUsage
import fcitx5.slei.voice.VoiceUsageStore
import fcitx5.slei.voice.messageRes
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import java.io.IOException
import java.util.Locale

/** 「语音识别统计」：概览、每日趋势、各 API 对比和最近的调用。 */
class SleiVoiceUsageFragment : Fragment() {

    private enum class Range(@StringRes val label: Int, val days: Int?) {
        Today(R.string.voice_usage_today, 1),
        Week(R.string.voice_usage_7_days, 7),
        Month(R.string.voice_usage_30_days, 30),
        All(R.string.voice_usage_all, null),
    }

    private enum class Trend(@StringRes val label: Int, val unit: String) {
        Calls(R.string.voice_usage_metric_calls, "次"),
        Characters(R.string.voice_usage_metric_characters, "字"),
        Audio(R.string.voice_usage_metric_audio, "秒"),
    }

    /** [higherIsBetter] is null when more is neither good nor bad. */
    private enum class Metric(
        @StringRes val label: Int, @StringRes val hint: Int, val higherIsBetter: Boolean?
    ) {
        Latency(R.string.voice_usage_latency, R.string.voice_usage_hint_latency, false),
        Speed(R.string.voice_usage_speed, R.string.voice_usage_hint_speed, true),
        Success(R.string.voice_usage_success_rate, R.string.voice_usage_hint_success, true),
        Calls(R.string.voice_usage_metric_calls, R.string.voice_usage_hint_calls, null),
    }

    private class Api(val name: String, val model: String, val totals: VoiceTotals)

    private var usage: VoiceUsage? = null
    private var titles: Map<String, String> = emptyMap()

    private var range = Range.Week
    private var trend = Trend.Calls
    private var metric = Metric.Latency
    private var allRecent = false

    private lateinit var content: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val ctx = requireContext()
        content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(24))
        }
        return ScrollView(ctx).apply {
            setBackgroundColor(ctx.getColor(R.color.apple_grouped_bg))
            clipToPadding = false
            addView(content, ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                view.updatePadding(
                    bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
                )
                insets
            }
        }
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = context ?: return@launch
            usage = VoiceUsageStore.snapshot(ctx)
            titles = VoiceSettings.open(ctx)?.services.orEmpty()
                .associate { it.id to it.name.ifBlank { providerName(it.provider) } }
            render()
        }
    }

    // Everything is rebuilt on each change. The page has a few dozen views at most, and the scroll
    // position is kept because the ScrollView stays.
    private fun render() {
        val ctx = context ?: return
        val usage = usage ?: return
        content.removeAllViews()
        if (!InputStatsManager.isCollectionEnabled()) {
            content.addView(text(ctx, getString(R.string.voice_usage_off), 13f, R.color.apple_orange), below(ctx, 4))
        }
        if (usage.totals.calls == 0L) {
            content.addView(card(ctx).apply {
                addView(text(ctx, getString(R.string.voice_usage_empty), 16f, bold = true))
                addView(
                    text(ctx, getString(R.string.voice_usage_empty_hint), 14f, R.color.apple_secondary_label),
                    below(ctx, 6)
                )
            }, below(ctx, 8))
            return
        }
        content.addView(selector(ctx, Range.entries.map { getString(it.label) }, range.ordinal) {
            range = Range.entries[it]
        }, below(ctx, 8))
        val days = range.days?.let { VoiceUsage.lastDays(it) }
        val perService = usage.perService(days)
        addOverview(ctx, perService.values.fold(VoiceTotals()) { sum, it -> sum + it })
        addTrend(ctx, usage)
        val apis = perService.filterKeys { it != VoiceUsage.UNKNOWN_SERVICE }.map { (id, totals) ->
            Api(apiName(usage, id), usage.services[id]?.model.orEmpty(), totals)
        }.sortedByDescending { it.totals.calls }
        addComparison(ctx, apis)
        apis.forEach { addApi(ctx, it) }
        addRecent(ctx, usage)
        addNotes(ctx)
    }

    // region sections

    private fun addOverview(ctx: Context, totals: VoiceTotals) {
        val none = getString(R.string.voice_usage_no_value)
        val tiles = listOf(
            tile(
                ctx, R.string.voice_usage_characters, number(totals.characters),
                getString(R.string.voice_usage_calls_count, totals.calls)
            ),
            tile(
                ctx, R.string.voice_usage_audio, duration(totals.audioMs),
                getString(
                    R.string.voice_usage_average_each, totals.averageAudioMs?.let(::seconds) ?: none
                )
            ),
            tile(
                ctx, R.string.voice_usage_average_latency,
                totals.averageLatencyMs?.let(::seconds) ?: none,
                getString(
                    R.string.voice_usage_characters_per_second,
                    totals.charactersPerSecond?.let { decimal(it) } ?: none
                )
            ),
            tile(
                ctx, R.string.voice_usage_success_rate, totals.successRate?.let(::percent) ?: none,
                getString(R.string.voice_usage_failed_cancelled, totals.failed, totals.cancelled)
            ),
        )
        tiles.chunked(2).forEach { pair ->
            content.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                pair.forEachIndexed { index, tile ->
                    addView(tile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply {
                        if (index > 0) marginStart = ctx.dp(8)
                    })
                }
            }, below(ctx, 8))
        }
    }

    private fun addTrend(ctx: Context, usage: VoiceUsage) {
        val count = if (range == Range.Month || range == Range.All) 30 else 7
        val days = VoiceUsage.lastDays(count)
        val values = days.map { day ->
            val totals = usage.day(day)
            when (trend) {
                Trend.Calls -> totals.calls
                Trend.Characters -> totals.characters
                Trend.Audio -> totals.audioMs / 1000
            }
        }
        val short = days.map { "${it.substring(5, 7).toInt()}/${it.substring(8).toInt()}" }
        content.addView(card(ctx).apply {
            addView(text(ctx, getString(R.string.voice_usage_trend, count), 16f, bold = true))
            addView(selector(ctx, Trend.entries.map { getString(it.label) }, trend.ordinal, inCard = true) {
                trend = Trend.entries[it]
            }, below(ctx, 10))
            addView(BarChartView(ctx).apply {
                setData(
                    newValues = values,
                    newLabels = short.mapIndexed { i, day -> if (count == 7 || i % 5 == 4) day else "" },
                    tipTexts = values.mapIndexed { i, value -> "${short[i]} · $value ${trend.unit}" },
                    showValues = count == 7,
                    formatAverage = { getString(R.string.voice_usage_daily_average, it) },
                )
                contentDescription = short.zip(values).joinToString { (day, value) -> "$day $value ${trend.unit}" }
            }, LinearLayout.LayoutParams(MATCH_PARENT, ctx.dp(200)).apply { topMargin = ctx.dp(4) })
        }, below(ctx, 8))
    }

    private fun addComparison(ctx: Context, apis: List<Api>) {
        content.addView(card(ctx).apply {
            addView(text(ctx, getString(R.string.voice_usage_compare), 16f, bold = true))
            if (apis.isEmpty()) {
                addView(
                    text(ctx, getString(R.string.voice_usage_compare_empty), 14f, R.color.apple_secondary_label),
                    below(ctx, 6)
                )
                return@apply
            }
            addView(selector(ctx, Metric.entries.map { getString(it.label) }, metric.ordinal, inCard = true) {
                metric = Metric.entries[it]
            }, below(ctx, 10))
            addView(
                text(ctx, getString(metric.hint), 12f, R.color.apple_secondary_label), below(ctx, 8)
            )
            val values = apis.map { it to metricOf(it.totals) }
                .sortedWith(compareBy({ it.second == null }, { (_, value) ->
                    if (metric.higherIsBetter == false) value ?: 0.0 else -(value ?: 0.0)
                }))
            val maximum = values.maxOf { it.second ?: 0.0 }
            // One or two calls say little, so they are never called the best.
            val best = values.firstOrNull { (api, value) ->
                value != null && api.totals.succeeded >= MIN_CALLS_FOR_BEST
            }?.first.takeIf { metric.higherIsBetter != null && apis.size > 1 }
            values.forEach { (api, value) ->
                val highlighted = api === best
                val color = if (highlighted) R.color.apple_green else R.color.apple_blue
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(text(ctx, api.name, 14f).singleLine(), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    if (highlighted) {
                        addView(text(ctx, getString(R.string.voice_usage_best), 12f, color).apply {
                            setPadding(ctx.dp(8), 0, ctx.dp(8), 0)
                        })
                    }
                    addView(text(ctx, value?.let(::metricText) ?: getString(R.string.voice_usage_no_value), 14f, bold = true))
                }, below(ctx, 12))
                addView(
                    MeterView(
                        ctx, ctx.getColor(color),
                        if (value == null || maximum <= 0) 0f else (value / maximum).toFloat()
                    ),
                    LinearLayout.LayoutParams(MATCH_PARENT, ctx.dp(8)).apply { topMargin = ctx.dp(6) }
                )
            }
        }, below(ctx, 8))
    }

    private fun metricOf(totals: VoiceTotals): Double? = when (metric) {
        Metric.Latency -> totals.averageLatencyMs?.toDouble()
        Metric.Speed -> totals.realtimeFactor
        Metric.Success -> totals.successRate
        Metric.Calls -> totals.calls.toDouble()
    }

    private fun metricText(value: Double): String = when (metric) {
        Metric.Latency -> seconds(value.toLong())
        Metric.Speed -> "${decimal(value)}×"
        Metric.Success -> percent(value)
        Metric.Calls -> getString(R.string.voice_usage_calls_count, value.toLong())
    }

    private fun addApi(ctx: Context, api: Api) {
        val none = getString(R.string.voice_usage_no_value)
        val totals = api.totals
        content.addView(card(ctx).apply {
            addView(text(ctx, api.name, 16f, bold = true).singleLine())
            if (api.model.isNotEmpty()) {
                addView(text(ctx, api.model, 13f, R.color.apple_secondary_label).singleLine(), below(ctx, 2))
            }
            listOf(
                R.string.voice_usage_metric_calls to number(totals.calls),
                R.string.voice_usage_success_rate to (totals.successRate?.let(::percent) ?: none),
                R.string.voice_usage_average_latency to (totals.averageLatencyMs?.let(::seconds) ?: none),
                R.string.voice_usage_audio to duration(totals.audioMs),
                R.string.voice_usage_average_audio to (totals.averageAudioMs?.let(::seconds) ?: none),
                R.string.voice_usage_characters to number(totals.characters),
            ).chunked(3).forEach { cells ->
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    cells.forEach { (label, value) ->
                        addView(LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(text(ctx, value, 16f, bold = true).singleLine())
                            addView(text(ctx, getString(label), 12f, R.color.apple_secondary_label).singleLine())
                        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    }
                }, below(ctx, 12))
            }
        }, below(ctx, 8))
    }

    private fun addRecent(ctx: Context, usage: VoiceUsage) {
        content.addView(card(ctx).apply {
            addView(text(ctx, getString(R.string.voice_usage_recent), 16f, bold = true))
            val shown = if (allRecent) usage.recent else usage.recent.take(RECENT_SHOWN)
            shown.forEach { call -> addView(recentRow(ctx, usage, call), below(ctx, 14)) }
            if (usage.recent.size > RECENT_SHOWN) {
                val label = if (allRecent) {
                    getString(R.string.voice_usage_recent_less)
                } else {
                    getString(R.string.voice_usage_recent_all, usage.recent.size)
                }
                addView(action(ctx, label, R.color.apple_blue) {
                    allRecent = !allRecent
                    render()
                }, below(ctx, 6))
            }
        }, below(ctx, 8))
    }

    private fun recentRow(ctx: Context, usage: VoiceUsage, call: VoiceCall) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        val cancelled = call.outcome == VoiceCall.CANCELLED
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            val name = if (call.service == VoiceUsage.UNKNOWN_SERVICE) call.model else apiName(usage, call.service)
            addView(text(ctx, name, 14f).singleLine(), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(
                when {
                    call.succeeded -> text(ctx, seconds(call.latencyMs), 14f, bold = true)
                    cancelled -> text(ctx, getString(R.string.voice_bar_cancelled), 14f, R.color.apple_secondary_label)
                    else -> text(ctx, getString(R.string.voice_usage_failed), 14f, R.color.apple_red, bold = true)
                }.apply { setPadding(ctx.dp(12), 0, 0, 0) }
            )
        })
        val time = DateUtils.formatDateTime(
            ctx, call.time,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE
        )
        val factor = call.realtimeFactor
        val details = when {
            call.succeeded -> listOfNotNull(
                getString(R.string.voice_usage_recording, seconds(call.audioMs)),
                getString(R.string.voice_usage_characters_value, call.characters),
                factor?.let { "${decimal(it)}×" },
            )
            cancelled -> listOf(getString(R.string.voice_usage_recording, seconds(call.audioMs)))
            else -> listOf(
                VoiceError.entries.firstOrNull { it.name == call.outcome }
                    ?.let { getString(it.messageRes) } ?: call.outcome
            )
        }
        addView(
            text(ctx, (listOf(time) + details).joinToString(" · "), 12f, R.color.apple_secondary_label),
            below(ctx, 2)
        )
    }

    private fun addNotes(ctx: Context) {
        content.addView(card(ctx).apply {
            addView(text(ctx, getString(R.string.voice_usage_note_title), 14f, bold = true))
            addView(
                text(ctx, getString(R.string.voice_usage_note), 13f, R.color.apple_secondary_label),
                below(ctx, 4)
            )
            addView(
                action(ctx, getString(R.string.voice_usage_clear), R.color.apple_red) { confirmClear(ctx) },
                below(ctx, 6)
            )
        }, below(ctx, 8))
    }

    private fun confirmClear(ctx: Context) {
        AlertDialog.Builder(ctx)
            .setTitle(R.string.voice_usage_clear)
            .setMessage(R.string.voice_usage_clear_confirm)
            .setPositiveButton(R.string.voice_api_key_clear) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        VoiceUsageStore.clear(ctx)
                    } catch (e: IOException) {
                        Toast.makeText(ctx, R.string.voice_usage_clear_failed, Toast.LENGTH_SHORT).show()
                    }
                    load()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // endregion

    // region building blocks

    private fun card(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(ctx.getColor(R.color.apple_card), ctx.dp(20))
        setPadding(ctx.dp(16), ctx.dp(16), ctx.dp(16), ctx.dp(16))
    }

    private fun tile(ctx: Context, @StringRes label: Int, value: String, note: String) = card(ctx).apply {
        addView(text(ctx, getString(label), 13f, R.color.apple_secondary_label).singleLine())
        addView(text(ctx, value, 24f, bold = true).singleLine(), below(ctx, 4))
        addView(text(ctx, note, 12f, R.color.apple_secondary_label), below(ctx, 2))
    }

    /** A row of pills with one selected. [onSelected] changes the state, then the page is redrawn. */
    private fun selector(
        ctx: Context,
        labels: List<String>,
        selected: Int,
        inCard: Boolean = false,
        onSelected: (Int) -> Unit,
    ) = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        val background = if (inCard) R.color.apple_grouped_bg else R.color.apple_card
        this.background = rounded(ctx.getColor(background), ctx.dp(22))
        labels.forEachIndexed { index, label ->
            val active = index == selected
            addView(TextView(ctx).apply {
                text = label
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = ctx.dp(44)
                isSelected = active
                setTextColor(
                    ctx.getColor(if (active) R.color.settings_on_primary else R.color.apple_label)
                )
                if (active) {
                    typeface = Typeface.DEFAULT_BOLD
                    this.background = rounded(ctx.getColor(R.color.apple_blue), ctx.dp(22))
                }
                setOnClickListener {
                    if (!active) {
                        onSelected(index)
                        render()
                    }
                }
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
    }

    private fun action(ctx: Context, label: String, @ColorRes color: Int, onClick: () -> Unit) =
        text(ctx, label, 14f, color, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = ctx.dp(44)
            setOnClickListener { onClick() }
        }

    private fun text(
        ctx: Context,
        value: String,
        size: Float,
        @ColorRes color: Int = R.color.apple_label,
        bold: Boolean = false,
    ) = TextView(ctx).apply {
        text = value
        textSize = size
        setTextColor(ctx.getColor(color))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun TextView.singleLine() = apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun below(ctx: Context, top: Int) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = ctx.dp(top) }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius.toFloat()
    }

    /** A horizontal bar on a faint track. */
    private class MeterView(
        context: Context, private val color: Int, private val fraction: Float
    ) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            paint.color = Color.argb(40, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
            if (fraction <= 0f) return
            paint.color = color
            val end = (width * fraction).coerceIn(height.toFloat(), width.toFloat())
            canvas.drawRoundRect(0f, 0f, end, height.toFloat(), radius, radius, paint)
        }
    }

    // endregion

    // region text

    /** The current name of the API, or the one it had when it was called last. */
    private fun apiName(usage: VoiceUsage, id: String): String = titles[id]
        ?: usage.services[id]?.let { it.name.ifBlank { providerName(it.provider) } }
        ?: getString(R.string.voice_usage_unknown_api)

    private fun providerName(provider: String) = getString(
        when (VoiceProvider.fromId(provider)) {
            VoiceProvider.MiMo -> R.string.voice_provider_mimo
            VoiceProvider.OpenAiCompatible -> R.string.voice_provider_openai
            VoiceProvider.Custom -> R.string.voice_provider_custom
        }
    )

    private fun number(value: Long): String = String.format(Locale.ROOT, "%,d", value)

    private fun decimal(value: Double): String = String.format(Locale.ROOT, "%.1f", value)

    private fun percent(value: Double): String =
        // 99.6 % must not be shown as a perfect 100 %.
        if (value < 1.0) String.format(Locale.ROOT, "%.0f%%", (value * 100).coerceAtMost(99.0)) else "100%"

    private fun seconds(ms: Long): String =
        String.format(Locale.ROOT, if (ms < 10_000) "%.2f 秒" else "%.1f 秒", ms / 1000.0)

    private fun duration(ms: Long): String {
        val total = ms / 1000
        val minutes = total / 60
        return when {
            minutes >= 60 -> String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, total % 60)
            else -> String.format(Locale.ROOT, "%d:%02d", minutes, total % 60)
        }
    }

    // endregion

    private companion object {
        const val RECENT_SHOWN = 5
        const val MIN_CALLS_FOR_BEST = 3L
    }
}
