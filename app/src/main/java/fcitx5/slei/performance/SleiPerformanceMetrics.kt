/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.performance

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Popup / InputView / reloadLayout diagnostics.
 *
 * Threading: popup samples and reload history are guarded by their own locks. Build marks,
 * reload probes and the scalar fields are written and read on the main thread only, so
 * [snapshot] and [report] must be called on the main thread (the settings pages do).
 * Recording methods keep their previous cost: no string building, no prefs access.
 */
object SleiPerformanceMetrics {
    private const val PERSIST_DELAY_MS = 2_000L

    /** Popup latency goal and hard upper bound (ms), shown as reference lines on the diagnostics page. */
    const val TARGET_POPUP_MS = 500L
    const val LIMIT_POPUP_MS = 1_000L

    /** Where the InputView shown for a popup came from. [code] is the persisted letter. */
    enum class PopupViewSource(val label: String, val shortLabel: String, val code: Char) {
        COLD("现场构建", "现场", 'C'),
        PREWARM("预热视图", "预热", 'P'),
        REUSED("复用已有视图", "复用", 'R');

        companion object {
            fun fromCode(code: Char): PopupViewSource? = values().firstOrNull { it.code == code }
        }
    }

    /** One keyboard popup (input request to window shown). Immutable after creation. */
    class PopupSample(
        val wallClockMs: Long,
        val durationMs: Long,
        val serviceOrdinal: Int,
        val viewSource: PopupViewSource
    )

    /** One timeline mark of the last InputView build: [offsetMs] is cumulative from build start. */
    class BuildMark(val name: String, val offsetMs: Long, val segmentMs: Long)

    /** Last InputView build: ordered marks plus independent timed steps (`name=ms`). */
    class BuildSnapshot(val wallClockMs: Long, val marks: List<BuildMark>, val extras: List<String>)

    /** One top-level reloadLayout segment; [name] has no "r:" prefix (prep, sig, layout, ...). */
    class ReloadSegment(val name: String, val ms: Double)

    /** One reloadLayout() call of one keyboard. [unattributedMs] is the part no segment covers. */
    class ReloadSample(
        val keyboard: String,
        val wallClockMs: Long,
        val reused: Boolean,
        val totalMs: Double,
        val unattributedMs: Double,
        val segments: List<ReloadSegment>
    )

    /** Scalar diagnostics; a value of -1 means "not measured yet". */
    class Scalars(
        val lastPopupMs: Long,
        val inputViewConstructMs: Long,
        val constructUsedPrepared: Boolean,
        val inputViewAttachMs: Long,
        val inputViewCreateMs: Long,
        val replaceInputViewMs: Long,
        val viewPrewarmMs: Long,
        val serviceCreateMs: Long,
        val serviceCreateCount: Int,
        val lastServiceDestroyWallClockMs: Long,
        val themeRebuildCount: Int,
        val startInputPrepMs: Long,
        val deferredStartupMs: Long,
        val windowShownOverheadMs: Long
    )

    /** Structured copy of everything the diagnostics page shows. */
    class Snapshot(
        /** Oldest first, at most [MAX_POPUP_HISTORY] entries (includes samples restored from prefs). */
        val popups: List<PopupSample>,
        /** Popups counted in this process since the last clear. */
        val popupTotal: Long,
        val build: BuildSnapshot?,
        /** Oldest first, at most [MAX_RELOAD_HISTORY] entries. */
        val reloads: List<ReloadSample>,
        val scalars: Scalars
    )

    private const val MAX_POPUP_HISTORY = 60
    private val popups = ArrayDeque<PopupSample>(MAX_POPUP_HISTORY)
    private val popupTotal = AtomicLong(0)
    // Bumped by every InputView attach (see recordInputViewConstruct). A popup whose window
    // shows with no attach since the previous popup reused the view attached before it.
    // Accessed on the main thread only.
    private var viewBuildSeq = 0
    private var popupSeenBuildSeq = 0
    // Set once the stored history has been merged into [popups] (or was deliberately dropped by
    // [clearDiagnostics]). Until then no write may replace the stored history.
    private val popupsRestored = AtomicBoolean(false)
    private const val POPUP_STORE_VERSION = "v1"

    private val serviceCreateMs = AtomicLong(-1)
    // Service instance lifecycle breadcrumbs: system can destroy and recreate the
    // InputMethodService instance (process surviving) while the keyboard is hidden;
    // every such recreation loses the prepared views and forces a full cold rebuild.
    // serviceCreateCount doubles as the live instance ordinal, so it is never reset.
    private val serviceCreateCount = AtomicInteger(0)
    private val lastServiceDestroyWallClock = AtomicLong(-1)
    private val themeRebuildCount = AtomicInteger(0)
    private val lastThemeRebuildWallClock = AtomicLong(-1)
    private val inputViewCreateMs = AtomicLong(-1)
    private val inputViewConstructMs = AtomicLong(-1)
    private val inputViewAttachMs = AtomicLong(-1)
    private val replaceInputViewMs = AtomicLong(-1)
    private val viewPrewarmMs = AtomicLong(-1)
    @Volatile
    private var lastConstructUsedPrepared = false
    private val inputRequestedAt = AtomicLong(-1)
    private val inputRequestToWindowMs = AtomicLong(-1)
    private val startInputPrepMs = AtomicLong(-1)
    private val deferredStartupMs = AtomicLong(-1)
    private val windowShownOverheadMs = AtomicLong(-1)

    // ---- InputView construction segments (diagnostics for the cold build cost) ----
    // buildMarks hold cumulative elapsed-since-start values; per-segment durations are
    // the deltas between consecutive marks, rendered lazily in report().
    private var buildStartAt = -1L
    private var buildWallClock = 0L
    private val buildMarks = mutableListOf<Pair<String, Long>>()
    private val buildExtras = mutableListOf<String>()

    /** Snapshot the start of an InputView construction; resets prior segments. */
    fun beginBuild() {
        buildStartAt = SystemClock.elapsedRealtime()
        buildWallClock = System.currentTimeMillis()
        buildMarks.clear()
        buildExtras.clear()
    }

    /** Record a timeline mark inside the construction flow (cumulative position). */
    fun markBuild(name: String) {
        if (buildStartAt < 0) return
        buildMarks.add(name to (SystemClock.elapsedRealtime() - buildStartAt))
    }

    /** Measure a self-contained construction step; emits an independent entry. */
    fun <T> timeBuild(name: String, block: () -> T): T {
        val startedAt = SystemClock.elapsedRealtime()
        val result = block()
        val duration = SystemClock.elapsedRealtime() - startedAt
        if (buildStartAt >= 0) buildExtras.add("$name=${duration}ms")
        return result
    }

    fun addBuildExtra(name: String, durationMs: Long) {
        if (buildStartAt >= 0) buildExtras.add("$name=${durationMs}ms")
    }

    private fun buildSegmentsString(): String {
        if (buildMarks.isEmpty()) return ""
        val out = StringBuilder()
        var previous = 0L
        buildMarks.forEachIndexed { index, (name, cumulative) ->
            if (index > 0) out.append(" / ")
            out.append(name).append('=').append(cumulative - previous).append("ms")
            previous = cumulative
        }
        return out.toString()
    }

    private fun buildSnapshotOrNull(): BuildSnapshot? {
        if (buildMarks.isEmpty() && buildExtras.isEmpty()) return null
        val marks = ArrayList<BuildMark>(buildMarks.size)
        var previous = 0L
        buildMarks.forEach { (name, cumulative) ->
            marks.add(BuildMark(name, cumulative, cumulative - previous))
            previous = cumulative
        }
        return BuildSnapshot(buildWallClock, marks, buildExtras.toList())
    }

    // ---- BaseKeyboard.reloadLayout() segment probe ----
    // A probe is open only between beginReloadLayout() and endReloadLayout(). Every hook reads
    // the nullable field first, so outside a reload a hook costs one null check; KeyView
    // internals are timed only while a reload is in progress. Keyboards are created and
    // reloaded on the main thread, so the probe itself is not synchronized.
    private class ReloadLayoutProbe(
        val keyboard: String,
        val wallClockMs: Long,
        val startNs: Long
    ) {
        var reused = false
        var keyPhase = false
        var totalNs = 0L
        // Durations summed by segment name ("r:*" top level, "r:keys"/"r:rows" inside the
        // build, "k:*" per createKeyView step, "kv:*" inside KeyView construction).
        val segmentsNs = LinkedHashMap<String, Long>()
        val segmentCounts = HashMap<String, Int>()
        // Total createKeyView duration per key of the row build, in call order.
        val keyNs = ArrayList<Long>(64)
    }

    private const val MAX_RELOAD_HISTORY = 12
    private val RELOAD_TOP_LEVEL = listOf("r:prep", "r:sig", "r:layout", "r:build", "r:aux", "r:place", "r:rest")
    private var reloadProbe: ReloadLayoutProbe? = null
    private val reloadHistory = ArrayDeque<ReloadLayoutProbe>(MAX_RELOAD_HISTORY)

    /** Opens the probe for one reloadLayout() call of [keyboard]. */
    fun beginReloadLayout(keyboard: String) {
        reloadProbe = ReloadLayoutProbe(
            keyboard, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos()
        )
    }

    /** Start instant (ns) of a timed reload segment; 0 when no probe is open. */
    fun reloadStart(): Long = if (reloadProbe != null) SystemClock.elapsedRealtimeNanos() else 0L

    /** Start instant (ns) of a createKeyView step; 0 unless inside the row build phase. */
    fun reloadKeyStart(): Long {
        val probe = reloadProbe ?: return 0L
        return if (probe.keyPhase) SystemClock.elapsedRealtimeNanos() else 0L
    }

    /** Adds the time since [startNs] to the named segment (no-op when [startNs] is 0). */
    fun reloadEnd(name: String, startNs: Long) {
        if (startNs == 0L) return
        val probe = reloadProbe ?: return
        val duration = SystemClock.elapsedRealtimeNanos() - startNs
        probe.segmentsNs[name] = (probe.segmentsNs[name] ?: 0L) + duration
        probe.segmentCounts[name] = (probe.segmentCounts[name] ?: 0) + 1
    }

    /** Records one createKeyView total of the row build phase (no-op when [startNs] is 0). */
    fun reloadKeyEnd(startNs: Long) {
        if (startNs == 0L) return
        val probe = reloadProbe ?: return
        probe.keyNs.add(SystemClock.elapsedRealtimeNanos() - startNs)
    }

    fun setReloadKeyPhase(active: Boolean) {
        reloadProbe?.keyPhase = active
    }

    fun markReloadRows(reused: Boolean) {
        reloadProbe?.reused = reused
    }

    /** Times an expression-valued KeyView part (e.g. a property initializer) into the open probe. */
    inline fun <T> timeReload(name: String, block: () -> T): T {
        val startNs = reloadStart()
        val result = block()
        reloadEnd(name, startNs)
        return result
    }

    /** Closes the probe and keeps it in the bounded history used by the report. */
    fun endReloadLayout() {
        val probe = reloadProbe ?: return
        reloadProbe = null
        probe.totalNs = SystemClock.elapsedRealtimeNanos() - probe.startNs
        synchronized(reloadHistory) {
            reloadHistory.addLast(probe)
            while (reloadHistory.size > MAX_RELOAD_HISTORY) reloadHistory.removeFirst()
        }
    }

    private fun reloadLayoutReport(): String {
        val samples = synchronized(reloadHistory) { reloadHistory.toList() }
        if (samples.isEmpty()) return ""
        return buildString {
            append("键盘重排分段（BaseKeyboard.reloadLayout，最近 ${samples.size} 次，单位 ms）：\n")
            samples.forEach { appendReloadSample(it) }
        }
    }

    private fun StringBuilder.appendReloadSample(probe: ReloadLayoutProbe) {
        val segments = probe.segmentsNs
        fun ns(name: String): Long = segments[name] ?: 0L
        val attributed = RELOAD_TOP_LEVEL.sumOf { ns(it) }
        append(probe.keyboard).append(if (probe.reused) " 复用缓存" else " 现场构建")
            .append("（").append(timestamp(probe.wallClockMs)).append("）")
            .append(" 总计 ").append(msText(probe.totalNs))
            .append("，未归类 ").append(msText(probe.totalNs - attributed)).append('\n')
        append("  分段：")
        RELOAD_TOP_LEVEL.forEach { append(it.removePrefix("r:")).append(' ').append(msText(ns(it))).append("  ") }
        append('\n')
        if (probe.reused) return
        val keys = probe.keyNs
        val restKeys = keys.drop(1).sorted()
        val median = when {
            restKeys.isEmpty() -> 0L
            restKeys.size % 2 == 1 -> restKeys[restKeys.size / 2]
            else -> (restKeys[restKeys.size / 2 - 1] + restKeys[restKeys.size / 2]) / 2
        }
        append("  按键 ").append(keys.size).append(" 个：首键 ").append(msText(keys.firstOrNull() ?: 0L))
            .append("，其余中位数 ").append(msText(median))
            .append("，最大 ").append(msText(keys.maxOrNull() ?: 0L)).append('\n')
        append("  build 内：keys ").append(msText(ns("r:keys")))
            .append("（resolve ").append(msText(ns("k:resolve")))
            .append(" / ctor ").append(msText(ns("k:ctor")))
            .append(" / apply ").append(msText(ns("k:apply")))
            .append(" / fonts ").append(msText(ns("k:fonts")))
            .append("），rows ").append(msText(ns("r:rows")))
            .append("，其它 ").append(msText(ns("r:build") - ns("r:keys") - ns("r:rows"))).append('\n')
        val viewParts = segments.filterKeys { it.startsWith("kv:") }
        if (viewParts.isNotEmpty()) {
            append("  KeyView 内（嵌套计入，可与上面重叠）：")
            viewParts.forEach { (name, value) ->
                append(name.removePrefix("kv:")).append(' ').append(msText(value))
                    .append('(').append(probe.segmentCounts[name] ?: 0).append("次)  ")
            }
            append('\n')
        }
    }

    private fun msText(ns: Long): String = String.format(Locale.ROOT, "%.1f", ns / 1_000_000.0)

    private fun nsToMs(ns: Long): Double = ns / 1_000_000.0

    private fun toReloadSample(probe: ReloadLayoutProbe): ReloadSample {
        val segments = RELOAD_TOP_LEVEL.map { key ->
            ReloadSegment(key.removePrefix("r:"), nsToMs(probe.segmentsNs[key] ?: 0L))
        }
        val attributedNs = RELOAD_TOP_LEVEL.sumOf { probe.segmentsNs[it] ?: 0L }
        return ReloadSample(
            keyboard = probe.keyboard,
            wallClockMs = probe.wallClockMs,
            reused = probe.reused,
            totalMs = nsToMs(probe.totalNs),
            unattributedMs = nsToMs(probe.totalNs - attributedNs).coerceAtLeast(0.0),
            segments = segments
        )
    }

    fun recordServiceCreate(durationMs: Long) {
        serviceCreateMs.set(durationMs)
        persistSummary()
    }

    fun recordInputViewCreate(durationMs: Long) {
        inputViewCreateMs.set(durationMs)
    }

    fun recordInputViewConstruct(durationMs: Long, usedPrepared: Boolean) {
        inputViewConstructMs.set(durationMs)
        lastConstructUsedPrepared = usedPrepared
        viewBuildSeq++
    }

    fun recordInputViewAttach(durationMs: Long) {
        inputViewAttachMs.set(durationMs)
        persistSummary()
    }

    fun recordReplaceInputView(durationMs: Long) {
        replaceInputViewMs.set(durationMs)
    }

    fun recordViewPrewarm(durationMs: Long) {
        viewPrewarmMs.set(durationMs)
        persistSummary()
    }

    fun markInputRequested() {
        inputRequestedAt.set(SystemClock.elapsedRealtime())
    }

    /** onStartInputView synchronous preparation (caps reset, jobs, view sync). */
    fun recordStartInputPrep(durationMs: Long) {
        startInputPrepMs.set(durationMs)
        persistSummary()
    }

    /** Work running right after the first popup frame (deferred startup). */
    fun recordDeferredStartup(durationMs: Long) {
        deferredStartupMs.set(durationMs)
    }

    /** Work measured within [onWindowShown] (theme attr + aprefs sync). */
    fun recordWindowShownOverhead(durationMs: Long) {
        windowShownOverheadMs.set(durationMs)
    }

    /** A deferred pending-theme rebuild actually replaced the InputView(s). */
    fun markThemeRebuild() {
        themeRebuildCount.incrementAndGet()
        lastThemeRebuildWallClock.set(System.currentTimeMillis())
    }

    /**
     * Service instance created (onCreate). Returns this instance's 1-based ordinal within the
     * process, so breadcrumbs and popup samples can tell the instances apart.
     */
    fun markServiceCreate(): Int = serviceCreateCount.incrementAndGet()

    /** Service instance destroyed by the system (onDestroy); process may survive. */
    fun markServiceDestroy() {
        lastServiceDestroyWallClock.set(System.currentTimeMillis())
    }

    /** Window shown for a popup, served by the service instance with [serviceOrdinal]. */
    fun markWindowShown(serviceOrdinal: Int) {
        // Origin of this popup's view: an attach since the last popup means the view was built
        // then (prewarmed or cold); otherwise the view attached earlier is reused as is.
        val source = when {
            viewBuildSeq == popupSeenBuildSeq -> PopupViewSource.REUSED
            lastConstructUsedPrepared -> PopupViewSource.PREWARM
            else -> PopupViewSource.COLD
        }
        popupSeenBuildSeq = viewBuildSeq
        val start = inputRequestedAt.getAndSet(-1)
        if (start < 0) return
        val duration = (SystemClock.elapsedRealtime() - start).coerceAtLeast(0)
        inputRequestToWindowMs.set(duration)
        synchronized(popups) {
            popups.addLast(PopupSample(System.currentTimeMillis(), duration, serviceOrdinal, source))
            while (popups.size > MAX_POPUP_HISTORY) popups.removeFirst()
        }
        popupTotal.incrementAndGet()
        persistSummary()
    }

    /** Structured, immutable copy of the current diagnostics. Main thread only (see class doc). */
    fun snapshot(): Snapshot {
        restorePersistedPopupsOnce()
        val popupCopy = synchronized(popups) { popups.toList() }
        val reloadCopy = synchronized(reloadHistory) { reloadHistory.map { toReloadSample(it) } }
        return Snapshot(
            popups = popupCopy,
            popupTotal = popupTotal.get(),
            build = buildSnapshotOrNull(),
            reloads = reloadCopy,
            scalars = Scalars(
                lastPopupMs = inputRequestToWindowMs.get(),
                inputViewConstructMs = inputViewConstructMs.get(),
                constructUsedPrepared = lastConstructUsedPrepared,
                inputViewAttachMs = inputViewAttachMs.get(),
                inputViewCreateMs = inputViewCreateMs.get(),
                replaceInputViewMs = replaceInputViewMs.get(),
                viewPrewarmMs = viewPrewarmMs.get(),
                serviceCreateMs = serviceCreateMs.get(),
                serviceCreateCount = serviceCreateCount.get(),
                lastServiceDestroyWallClockMs = lastServiceDestroyWallClock.get(),
                themeRebuildCount = themeRebuildCount.get(),
                startInputPrepMs = startInputPrepMs.get(),
                deferredStartupMs = deferredStartupMs.get(),
                windowShownOverheadMs = windowShownOverheadMs.get()
            )
        )
    }

    /**
     * Drops the diagnostics shown on the page: popup history, last build, reload history and
     * scalar timings, including their stored copies. The lifecycle breadcrumbs stay (crash reports
     * use them), and so does the service instance counter (live ordinals depend on it).
     */
    fun clearDiagnostics() {
        // Must come first: otherwise a later restore would bring the dropped history back.
        popupsRestored.set(true)
        synchronized(popups) { popups.clear() }
        synchronized(reloadHistory) { reloadHistory.clear() }
        buildStartAt = -1L
        buildWallClock = 0L
        buildMarks.clear()
        buildExtras.clear()
        popupTotal.set(0)
        popupSeenBuildSeq = viewBuildSeq
        lastConstructUsedPrepared = false
        for (value in listOf(
            inputRequestToWindowMs, inputViewConstructMs, inputViewAttachMs, inputViewCreateMs,
            replaceInputViewMs, viewPrewarmMs, serviceCreateMs, lastThemeRebuildWallClock,
            startInputPrepMs, deferredStartupMs, windowShownOverheadMs
        )) {
            value.set(-1)
        }
        themeRebuildCount.set(0)
        runCatching {
            val prefs = AppPrefs.getInstance().internal
            prefs.lastPerformanceSummary.setValue("")
            prefs.performancePopupSamples.setValue("")
        }
    }

    fun summary(): String {
        restorePersistedPopupsOnce()
        if (hasData()) return liveSummary()
        // Fresh process without measurements yet: show the persisted values from the
        // previous session so the first-popup cold numbers are not silently lost.
        val persisted = runCatching {
            AppPrefs.getInstance().internal.lastPerformanceSummary.getValue()
        }.getOrDefault("")
        return persisted.ifEmpty { liveSummary() }
    }

    /**
     * Full multi-line diagnostic report with app/device context, intended for
     * copy-to-clipboard export from the data settings page.
     */
    fun report(): String {
        restorePersistedPopupsOnce()
        return buildString {
            append("== slei 键盘性能诊断 ==\n")
            append("版本：").append(BuildConfig.VERSION_NAME)
                .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
            append("设备：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("，Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
            append("时间：").append(now()).append('\n')
            val count = popupTotal.get()
            append("累计弹出次数：").append(count).append('\n')
            if (count > 0) {
                append("最近一次弹出：").append(inputRequestToWindowMs.get()).append(" ms\n")
            }
            append("输入视图构建：").append(inputViewConstructMs.get()).append(" ms")
            if (lastConstructUsedPrepared) append("（复用预热视图）")
            append('\n')
            val segments = buildSegmentsString()
            if (segments.isNotEmpty()) {
                append("最近一次视图构建（").append(timestamp(buildWallClock)).append("）分段：")
                    .append(segments).append('\n')
            }
            if (buildExtras.isNotEmpty()) {
                append("构建明细（同一次构建）：").append(buildExtras.take(12).joinToString(" ")).append('\n')
            }
            append(reloadLayoutReport())
            append("输入视图挂载：").append(inputViewAttachMs.get()).append(" ms\n")
            append("onCreateInputView 总耗时：").append(inputViewCreateMs.get()).append(" ms\n")
            append("空闲预热：").append(viewPrewarmMs.get()).append(" ms\n")
            append("输入法服务启动：").append(serviceCreateMs.get()).append(" ms\n")
            append("输入法服务实例：").append(serviceCreateCount.get()).append(" 次")
            val destroyedAt = lastServiceDestroyWallClock.get()
            if (destroyedAt > 0) {
                append("（上次实例销毁：").append(timestamp(destroyedAt)).append("）")
            }
            append('\n')
            if (themeRebuildCount.get() > 0) {
                append("主题切换重建：").append(themeRebuildCount.get()).append(" 次")
                    .append("（最近：").append(timestamp(lastThemeRebuildWallClock.get())).append("）\n")
            }
            append("会话准备（startInput）：").append(startInputPrepMs.get()).append(" ms\n")
            append("首帧后工作（sync/voice）：").append(deferredStartupMs.get()).append(" ms\n")
            append("窗口显示开销：").append(windowShownOverheadMs.get()).append(" ms\n")
            synchronized(popups) {
                if (popups.isNotEmpty()) {
                    append("-- 最近弹出样本 --\n")
                    var index = popups.size
                    popups.reversed().forEach { sample ->
                        append("${index--}) ").append(timestamp(sample.wallClockMs)).append("  ")
                            .append(sample.durationMs).append(" ms  ")
                            .append("实例#").append(sample.serviceOrdinal).append("  ")
                            .append(sample.viewSource.label)
                            .append('\n')
                    }
                }
            }
            // Event trail (service/app/window/theme transitions) to attribute slow popups to a cause.
            append("-- 生命周期记录（HH:mm:ss.SSS，老→新）--\n")
            append(SleiLifecycleBreadcrumbs.snapshot()).append('\n')
        }
    }

    private fun liveSummary(): String = buildString {
        val count = popupTotal.get()
        if (count > 0) {
            append("最近弹出：${inputRequestToWindowMs.get()} ms")
            append("（第 $count 次 · ${describePrepared()}")
            val attach = inputViewAttachMs.get()
            if (attach >= 0) append(" · 挂载 $attach ms")
            append("）\n")
        } else {
            append("最近弹出：暂无\n")
        }
        append("输入视图构建：${format(inputViewConstructMs.get())}${describePreparedSuffix()}")
        append('\n')
        append("输入视图挂载：${format(inputViewAttachMs.get())}\n")
        append("视图替换（onCreateInputView）：${format(inputViewCreateMs.get())}\n")
        append("空闲预热：${format(viewPrewarmMs.get())}\n")
        append("输入法服务启动：${format(serviceCreateMs.get())}\n")
        append("服务实例：${serviceCreateCount.get()} 次（主题切换重建 ${themeRebuildCount.get()} 次）\n")
        append("会话准备（startInput）：${format(startInputPrepMs.get())}\n")
        append("首帧后工作（sync/voice）：${format(deferredStartupMs.get())}\n")
        append("窗口显示开销：${format(windowShownOverheadMs.get())}\n")
        synchronized(popups) {
            if (popups.isNotEmpty()) {
                append("最近弹出样本：").append(
                    popups.reversed().take(5)
                        .joinToString(", ") { "${it.durationMs}ms(#${it.serviceOrdinal}·${it.viewSource.shortLabel})" }
                ).append('\n')
            }
        }
    }

    private fun describePrepared() =
        if (lastConstructUsedPrepared) "复用预热" else "现场构建"

    private fun describePreparedSuffix() =
        if (inputViewConstructMs.get() >= 0) if (lastConstructUsedPrepared) "（复用预热）" else "（现场构建）" else ""

    private fun hasData(): Boolean =
        popupTotal.get() > 0 || inputViewConstructMs.get() >= 0 || viewPrewarmMs.get() >= 0

    // ---- popup history persistence ----
    // Stored as "v1|wall,durMs,serviceOrdinal,code;..." (code: C cold, P prewarm, R reused).
    // About 30 bytes per sample, so the 60-sample cap keeps the value under 2 KB.

    /**
     * Merges the stored history into [popups] once per process. Samples stored by an earlier
     * process precede every live sample, so only those older than the first live one are kept.
     * Runs before any write, which keeps a write from replacing history that was not loaded yet.
     */
    private fun restorePersistedPopupsOnce() {
        if (popupsRestored.get()) return
        val raw = runCatching { AppPrefs.getInstance().internal.performancePopupSamples.getValue() }
            .getOrNull() ?: return
        popupsRestored.set(true)
        val stored = decodePopups(raw)
        if (stored.isEmpty()) return
        synchronized(popups) {
            val firstLive = if (popups.isEmpty()) Long.MAX_VALUE else popups.first().wallClockMs
            val merged = stored.filter { it.wallClockMs < firstLive } + popups
            popups.clear()
            merged.takeLast(MAX_POPUP_HISTORY).forEach { popups.addLast(it) }
        }
    }

    private fun encodePopups(): String {
        val list = synchronized(popups) { popups.toList() }
        val out = StringBuilder(POPUP_STORE_VERSION).append('|')
        list.forEachIndexed { index, sample ->
            if (index > 0) out.append(';')
            out.append(sample.wallClockMs).append(',')
                .append(sample.durationMs).append(',')
                .append(sample.serviceOrdinal).append(',')
                .append(sample.viewSource.code)
        }
        return out.toString()
    }

    /** Tolerant decoder: an unknown version or a malformed entry is dropped, never thrown. */
    private fun decodePopups(raw: String): List<PopupSample> {
        val bar = raw.indexOf('|')
        if (bar < 0 || raw.substring(0, bar) != POPUP_STORE_VERSION) return emptyList()
        val body = raw.substring(bar + 1)
        if (body.isEmpty()) return emptyList()
        val result = ArrayList<PopupSample>()
        for (entry in body.split(';')) {
            val fields = entry.split(',')
            if (fields.size != 4) continue
            val wall = fields[0].toLongOrNull() ?: continue
            val duration = fields[1].toLongOrNull() ?: continue
            val ordinal = fields[2].toIntOrNull() ?: continue
            val source = PopupViewSource.fromCode(fields[3].firstOrNull() ?: continue) ?: continue
            result.add(PopupSample(wall, duration, ordinal, source))
        }
        return result
    }

    /**
     * Writes the summary and popup history to prefs after [PERSIST_DELAY_MS]. Callers run on the
     * popup path (window shown, view attach), so the write is never inline: calls made while one
     * is pending are absorbed by it, so at most one write is queued.
     */
    private fun persistSummary() {
        if (!persistPending.compareAndSet(false, true)) return
        persistHandler.postDelayed(persistRunnable, PERSIST_DELAY_MS)
    }

    private val persistPending = AtomicBoolean(false)
    private val persistHandler by lazy { Handler(Looper.getMainLooper()) }
    private val persistRunnable = Runnable {
        persistPending.set(false)
        runCatching {
            restorePersistedPopupsOnce()
            val prefs = AppPrefs.getInstance().internal
            prefs.lastPerformanceSummary.setValue(liveSummary())
            prefs.performancePopupSamples.setValue(encodePopups())
        }
    }

    private fun format(value: Long) = if (value < 0) "暂无" else if (value > 2000) "${value / 1000.0} s" else "$value ms"

    private fun now() = timestamp(System.currentTimeMillis())

    private fun timestamp(wallClockMs: Long): String =
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(wallClockMs))
}
