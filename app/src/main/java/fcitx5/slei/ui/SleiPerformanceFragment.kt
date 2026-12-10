/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import fcitx5.slei.performance.SleiPerformanceMetrics
import fcitx5.slei.performance.SleiPerformanceMetrics.BuildSnapshot
import fcitx5.slei.performance.SleiPerformanceMetrics.PopupSample
import fcitx5.slei.performance.SleiPerformanceMetrics.ReloadSample
import fcitx5.slei.ui.perf.BuildWaterfallView
import fcitx5.slei.ui.perf.PerfPalette
import fcitx5.slei.ui.perf.PopupLatencyChartView
import fcitx5.slei.ui.perf.ReloadStackedBarView
import fcitx5.slei.ui.perf.medianOf
import fcitx5.slei.ui.perf.percentileOf
import fcitx5.slei.ui.perf.themeColor
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Diagnostics page for the popup path: latency of the recent popups, the last InputView build as
 * a waterfall, reloadLayout segments per keyboard, and the copy / clear actions.
 *
 * Every number comes from one [SleiPerformanceMetrics.snapshot] taken in [onResume].
 */
class SleiPerformanceFragment : Fragment() {
    private lateinit var summaryText: TextView
    private lateinit var popupEmpty: TextView
    private lateinit var popupChart: PopupLatencyChartView
    private lateinit var popupLegend: View
    private lateinit var buildEmpty: TextView
    private lateinit var buildCaption: TextView
    private lateinit var buildExtras: TextView
    private lateinit var waterfall: BuildWaterfallView
    private lateinit var reloadEmpty: TextView
    private lateinit var reloadChart: ReloadStackedBarView

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(18), ctx.dp(16), ctx.dp(18), ctx.dp(28))
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.apple_grouped_bg))
        }
        content.addView(introText(ctx))

        // ---- popup latency ----
        content.addView(sectionTitle(ctx, R.string.slei_perf_popup_section), marginParams(top = ctx.dp(20)))
        val popupCard = card(ctx)
        summaryText = bodyText(ctx, 15f, R.color.apple_label)
        popupCard.addView(summaryText)
        popupChart = PopupLatencyChartView(ctx)
        popupCard.addView(popupChart, marginParams(height = ctx.dp(210), top = ctx.dp(10)))
        popupLegend = legend(
            ctx,
            listOf(
                R.color.apple_orange to R.string.slei_perf_legend_cold,
                R.color.apple_blue to R.string.slei_perf_legend_prewarm,
                R.color.apple_secondary_label to R.string.slei_perf_legend_reused
            ),
            perRow = 3
        )
        popupCard.addView(popupLegend, marginParams(top = ctx.dp(8)))
        popupEmpty = bodyText(ctx, 15f, R.color.apple_secondary_label)
        popupEmpty.setText(R.string.slei_perf_popup_empty)
        popupCard.addView(popupEmpty)
        popupCard.addView(captionText(ctx, R.string.slei_perf_popup_persist_hint), marginParams(top = ctx.dp(10)))
        content.addView(popupCard, marginParams(top = ctx.dp(8)))

        // ---- InputView build waterfall ----
        content.addView(sectionTitle(ctx, R.string.slei_perf_build_section), marginParams(top = ctx.dp(20)))
        val buildCard = card(ctx)
        buildCaption = captionText(ctx)
        buildCard.addView(buildCaption)
        waterfall = BuildWaterfallView(ctx)
        buildCard.addView(waterfall, marginParams(height = ViewGroup.LayoutParams.WRAP_CONTENT, top = ctx.dp(10)))
        buildEmpty = bodyText(ctx, 15f, R.color.apple_secondary_label)
        buildEmpty.setText(R.string.slei_perf_build_empty)
        buildCard.addView(buildEmpty)
        buildExtras = captionText(ctx)
        buildCard.addView(buildExtras, marginParams(top = ctx.dp(10)))
        content.addView(buildCard, marginParams(top = ctx.dp(8)))

        // ---- reloadLayout segments ----
        content.addView(sectionTitle(ctx, R.string.slei_perf_reload_section), marginParams(top = ctx.dp(20)))
        val reloadCard = card(ctx)
        reloadCard.addView(
            legend(
                ctx,
                PerfPalette.segmentColorRes.indices.map { index ->
                    PerfPalette.segmentColorRes[index] to RELOAD_SEGMENT_LABELS[index]
                },
                perRow = 4
            )
        )
        reloadChart = ReloadStackedBarView(ctx)
        reloadCard.addView(reloadChart, marginParams(height = ViewGroup.LayoutParams.WRAP_CONTENT, top = ctx.dp(10)))
        reloadEmpty = bodyText(ctx, 15f, R.color.apple_secondary_label)
        reloadEmpty.setText(R.string.slei_perf_reload_empty)
        reloadCard.addView(reloadEmpty)
        content.addView(reloadCard, marginParams(top = ctx.dp(8)))

        // ---- actions ----
        val actionCard = card(ctx)
        actionCard.addView(actionText(ctx, R.string.slei_perf_copy, R.color.apple_blue) { copyReport() })
        actionCard.addView(
            actionText(ctx, R.string.slei_perf_clear, R.color.apple_red) { confirmClear() },
            marginParams(top = ctx.dp(6))
        )
        content.addView(actionCard, marginParams(top = ctx.dp(20)))

        return ScrollView(ctx).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val snapshot = SleiPerformanceMetrics.snapshot()
        renderPopups(snapshot.popups)
        renderBuild(snapshot.build)
        renderReloads(snapshot.reloads)
    }

    private fun renderPopups(popups: List<PopupSample>) {
        val hasData = popups.isNotEmpty()
        summaryText.visibility = visibleIf(hasData)
        popupChart.visibility = visibleIf(hasData)
        popupLegend.visibility = visibleIf(hasData)
        popupEmpty.visibility = visibleIf(!hasData)
        if (!hasData) return
        val sorted = popups.map { it.durationMs }.sorted()
        val under = sorted.count { it < SleiPerformanceMetrics.TARGET_POPUP_MS } * 100 / sorted.size
        summaryText.text = getString(
            R.string.slei_perf_popup_summary,
            medianOf(sorted),
            percentileOf(sorted, 0.9),
            under,
            sorted.size
        )
        popupChart.setSamples(popups)
    }

    private fun renderBuild(build: BuildSnapshot?) {
        if (build == null || build.marks.isEmpty()) {
            buildEmpty.visibility = View.VISIBLE
            waterfall.visibility = View.GONE
            buildCaption.visibility = View.GONE
            buildExtras.visibility = View.GONE
            return
        }
        buildEmpty.visibility = View.GONE
        val marks = build.marks
        waterfall.visibility = View.VISIBLE
        waterfall.setStages(marks.map { mark ->
            BuildWaterfallView.Stage(stageLabel(mark.name), mark.offsetMs - mark.segmentMs, mark.offsetMs)
        })
        buildCaption.visibility = View.VISIBLE
        buildCaption.text = getString(R.string.slei_perf_build_caption, timeOf(build.wallClockMs), marks.last().offsetMs)
        buildExtras.visibility = visibleIf(build.extras.isNotEmpty())
        buildExtras.text = getString(R.string.slei_perf_build_extras, build.extras.joinToString("  "))
    }

    private fun renderReloads(reloads: List<ReloadSample>) {
        // Latest sample per keyboard, most recent first.
        val latest = LinkedHashMap<String, ReloadSample>()
        for (sample in reloads.asReversed()) {
            if (!latest.containsKey(sample.keyboard)) latest[sample.keyboard] = sample
        }
        if (latest.isEmpty()) {
            reloadEmpty.visibility = View.VISIBLE
            reloadChart.visibility = View.GONE
            return
        }
        reloadEmpty.visibility = View.GONE
        reloadChart.visibility = View.VISIBLE
        val rows = latest.values.take(MAX_RELOAD_ROWS).map { sample ->
            val segments = DoubleArray(PerfPalette.segmentColorRes.size)
            sample.segments.forEachIndexed { index, segment ->
                if (index < segments.size - 1) {
                    segments[index] = segment.ms
                }
            }
            segments[segments.size - 1] = sample.unattributedMs
            val mode = getString(if (sample.reused) R.string.slei_perf_reload_reused else R.string.slei_perf_reload_built)
            ReloadStackedBarView.Row(
                label = "${sample.keyboard} · $mode · ${timeOf(sample.wallClockMs)}",
                segmentsMs = segments,
                totalMs = sample.totalMs
            )
        }
        reloadChart.setRows(rows)
    }

    private fun stageLabel(name: String): String = when (name) {
        "kbPre" -> getString(R.string.slei_perf_stage_kb_prewarm)
        "base+props" -> getString(R.string.slei_perf_stage_base)
        "session+windows" -> getString(R.string.slei_perf_stage_session)
        "bg+blur" -> getString(R.string.slei_perf_stage_bg)
        "layout+rest" -> getString(R.string.slei_perf_stage_layout)
        else -> name
    }

    /** Same report as the data page copy action; the IME must not take it as a clipboard suggestion. */
    private fun copyReport() {
        val context = requireContext()
        val report = SleiPerformanceMetrics.report()
        AppPrefs.getInstance().internal.suppressNextClipboardSuggestion.setValue(true)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.slei_performance_diagnostics), report))
        Toast.makeText(context, R.string.slei_performance_copied, Toast.LENGTH_SHORT).show()
    }

    private fun confirmClear() {
        AlertDialog.Builder(requireContext())
            .setMessage(R.string.slei_perf_clear_confirm)
            .setPositiveButton(R.string.slei_perf_clear_action) { _, _ ->
                SleiPerformanceMetrics.clearDiagnostics()
                refresh()
                Toast.makeText(requireContext(), R.string.slei_perf_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun timeOf(wallClockMs: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(wallClockMs))

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private fun introText(ctx: Context) = TextView(ctx).apply {
        setText(R.string.slei_perf_intro)
        textSize = 14f
        setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
    }

    private fun sectionTitle(ctx: Context, textRes: Int) = TextView(ctx).apply {
        setText(textRes)
        textSize = 20f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(ctx, R.color.apple_label))
    }

    private fun bodyText(ctx: Context, size: Float, colorRes: Int) = TextView(ctx).apply {
        textSize = size
        setTextColor(ContextCompat.getColor(ctx, colorRes))
    }

    private fun captionText(ctx: Context, textRes: Int? = null) = TextView(ctx).apply {
        if (textRes != null) setText(textRes)
        textSize = 12f
        setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
    }

    private fun actionText(ctx: Context, textRes: Int, colorRes: Int, onClick: () -> Unit) = TextView(ctx).apply {
        setText(textRes)
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(ContextCompat.getColor(ctx, colorRes))
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = ctx.dp(44)
        isClickable = true
        isFocusable = true
        val ripple = TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
        setBackgroundResource(ripple.resourceId)
        setOnClickListener { onClick() }
    }

    private fun card(ctx: Context) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
        background = GradientDrawable().apply {
            cornerRadius = ctx.dp(12).toFloat()
            setColor(ctx.themeColor(android.R.attr.colorBackgroundFloating))
        }
    }

    /** Colour dots with labels, [perRow] items per line. */
    private fun legend(ctx: Context, items: List<Pair<Int, Int>>, perRow: Int) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        items.chunked(perRow).forEach { chunk ->
            addView(
                LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    chunk.forEach { (colorRes, labelRes) ->
                        addView(
                            View(ctx).apply {
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(ContextCompat.getColor(ctx, colorRes))
                                }
                            },
                            LinearLayout.LayoutParams(ctx.dp(10), ctx.dp(10)).apply { marginEnd = ctx.dp(5) }
                        )
                        addView(
                            TextView(ctx).apply {
                                text = ctx.getString(labelRes)
                                textSize = 12f
                                setTextColor(ContextCompat.getColor(ctx, R.color.apple_secondary_label))
                            },
                            LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = ctx.dp(14) }
                        )
                    }
                },
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = ctx.dp(4) }
            )
        }
    }

    private fun marginParams(
        width: Int = ViewGroup.LayoutParams.MATCH_PARENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        top: Int = 0
    ) = LinearLayout.LayoutParams(width, height).apply { topMargin = top }

    companion object {
        private const val MAX_RELOAD_ROWS = 8

        /** Labels for [PerfPalette.segmentColorRes]: seven segments, then the unattributed remainder. */
        private val RELOAD_SEGMENT_LABELS = intArrayOf(
            R.string.slei_perf_seg_prep,
            R.string.slei_perf_seg_sig,
            R.string.slei_perf_seg_layout,
            R.string.slei_perf_seg_build,
            R.string.slei_perf_seg_aux,
            R.string.slei_perf_seg_place,
            R.string.slei_perf_seg_rest,
            R.string.slei_perf_seg_other
        )
    }
}

private fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
