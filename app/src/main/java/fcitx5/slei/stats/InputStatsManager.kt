/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

import android.content.Context
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.utils.isUserLocked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

private const val STATS_FORMAT_VERSION = 4

@Serializable
data class InputStatsData(
    val formatVersion: Int = 4,
    val totalCharacters: Long = 0,
    val totalCommits: Long = 0,
    // 语音输入的累计字数，已包含在 totalCharacters 中
    val voiceCharacters: Long = 0,
    val phraseFrequency: Map<String, Long> = emptyMap(),
    val dailyCharacters: Map<String, Long> = emptyMap(),
    val weeklyPhraseFrequency: Map<String, Map<String, Long>> = emptyMap(),
    val hiddenPhrases: Set<String> = emptySet(),
    // 日期 → 小时 → 字数，保留最近 35 天，用于小时热力图
    val hourlyByDay: Map<String, Map<Int, Long>> = emptyMap(),
    // 包名 → 累计字数（全量，封顶 500 个包）
    val charactersByApp: Map<String, Long> = emptyMap(),
    // 日期 → 包名 → 字数，保留最近 35 天，用于近 30 天应用排行
    val charactersByAppByDay: Map<String, Map<String, Long>> = emptyMap(),
    val updatedAt: Long = System.currentTimeMillis()
)

/**
 * Mutable working state owned by [InputStatsManager] and guarded by its mutex. Per-commit updates
 * touch only the affected entries. [toData] copies out in the serialized shape.
 */
private class WorkingStats {
    var totalCharacters = 0L
    var totalCommits = 0L
    var voiceCharacters = 0L
    val phraseFrequency = HashMap<String, Long>()
    val dailyCharacters = HashMap<String, Long>()
    val weeklyPhraseFrequency = HashMap<String, HashMap<String, Long>>()
    val hiddenPhrases = HashSet<String>()
    val hourlyByDay = HashMap<String, HashMap<Int, Long>>()
    val charactersByApp = HashMap<String, Long>()
    val charactersByAppByDay = HashMap<String, HashMap<String, Long>>()
    var updatedAt = System.currentTimeMillis()

    fun toData(): InputStatsData = InputStatsData(
        formatVersion = STATS_FORMAT_VERSION,
        totalCharacters = totalCharacters,
        totalCommits = totalCommits,
        voiceCharacters = voiceCharacters,
        phraseFrequency = phraseFrequency.toMap(),
        dailyCharacters = dailyCharacters.toMap(),
        weeklyPhraseFrequency = weeklyPhraseFrequency.mapValues { (_, phrases) -> phrases.toMap() },
        hiddenPhrases = hiddenPhrases.toSet(),
        hourlyByDay = hourlyByDay.mapValues { (_, hours) -> hours.toMap() },
        charactersByApp = charactersByApp.toMap(),
        charactersByAppByDay = charactersByAppByDay.mapValues { (_, apps) -> apps.toMap() },
        updatedAt = updatedAt
    )

    companion object {
        fun from(data: InputStatsData): WorkingStats = WorkingStats().apply {
            totalCharacters = data.totalCharacters
            totalCommits = data.totalCommits
            voiceCharacters = data.voiceCharacters
            phraseFrequency.putAll(data.phraseFrequency)
            dailyCharacters.putAll(data.dailyCharacters)
            data.weeklyPhraseFrequency.forEach { (week, phrases) ->
                weeklyPhraseFrequency[week] = HashMap(phrases)
            }
            hiddenPhrases.addAll(data.hiddenPhrases)
            data.hourlyByDay.forEach { (day, hours) -> hourlyByDay[day] = HashMap(hours) }
            charactersByApp.putAll(data.charactersByApp)
            data.charactersByAppByDay.forEach { (day, apps) -> charactersByAppByDay[day] = HashMap(apps) }
            updatedAt = data.updatedAt
        }
    }
}

object InputStatsManager {
    enum class ClearMode { Counters, Phrases, All }

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private lateinit var applicationContext: Context
    private var loaded = false
    @Volatile
    private var collectionEnabled = true
    // Guarded by [mutex].
    private var working = WorkingStats()
    // Day key of the last prune. Pruning runs on load, on a day change, and before each write.
    private var lastPrunedDay: String? = null
    private var flushJob: Job? = null

    fun init(context: Context) {
        if (::applicationContext.isInitialized) return
        // Before first unlock (Direct Boot) credential-encrypted storage is unavailable.
        // Stay inert: no preferences, no files. The process restarts on unlock.
        if (context.isUserLocked) {
            collectionEnabled = false
            return
        }
        applicationContext = context.applicationContext
        collectionEnabled = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            .getBoolean(PREF_COLLECTION_ENABLED, true)
        scope.launch { mutex.withLock { ensureLoadedLocked() } }
    }

    fun isCollectionEnabled(): Boolean = collectionEnabled

    fun setCollectionEnabled(enabled: Boolean) {
        collectionEnabled = enabled
        if (::applicationContext.isInitialized) {
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .edit().putBoolean(PREF_COLLECTION_ENABLED, enabled).apply()
        }
    }

    /**
     * Count one commit. With [countOnly] (number, phone, email, URL, date or time field) the
     * characters, hour and app counters are still updated, but no phrase is stored.
     */
    fun recordCommit(
        text: String,
        sensitive: Boolean,
        pkg: String? = null,
        countOnly: Boolean = false,
        voice: Boolean = false,
    ) {
        if (
            !collectionEnabled || sensitive || text.isBlank() ||
            !::applicationContext.isInitialized
        ) return
        scope.launch {
            mutex.withLock {
                ensureLoadedLocked()
                val characterCount = text.codePoints()
                    .filter { Character.isLetterOrDigit(it) }
                    .count()
                if (characterCount == 0L) return@withLock

                val now = Calendar.getInstance()
                val today = dayKey(now)
                if (today != lastPrunedDay) pruneLocked(today)
                val hour = now.get(Calendar.HOUR_OF_DAY)
                val currentWeek = weekStartKey()
                val phrase = if (countOnly) null else StatsPhrasePolicy.phraseFor(text)

                val w = working
                w.totalCharacters += characterCount
                w.totalCommits += 1L
                if (voice) w.voiceCharacters += characterCount
                w.updatedAt = System.currentTimeMillis()
                addCount(w.dailyCharacters, today, characterCount)
                addCount(w.hourlyByDay.getOrPut(today) { HashMap() }, hour, characterCount)
                if (pkg != null) {
                    addCount(w.charactersByAppByDay.getOrPut(today) { HashMap() }, pkg, characterCount)
                    addCount(w.charactersByApp, pkg, characterCount)
                }
                if (phrase != null && phrase !in w.hiddenPhrases) {
                    addCount(w.phraseFrequency, phrase, 1L)
                    if (w.phraseFrequency.size > MAX_PHRASES) keepTop(w.phraseFrequency, MAX_PHRASES_TO_KEEP)
                    addCount(w.weeklyPhraseFrequency.getOrPut(currentWeek) { HashMap() }, phrase, 1L)
                }
                scheduleFlushLocked()
            }
        }
    }

    suspend fun snapshot(): InputStatsData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            working.toData()
        }
    }

    /** Bytes used by the persisted stats file. 0 when absent or before storage is available. Blocking I/O: call off the main thread. */
    fun storedFileBytes(): Long {
        if (!::applicationContext.isInitialized) return 0L
        return store.totalBytes()
    }

    suspend fun exportTo(output: OutputStream) = withContext(Dispatchers.IO) {
        output.writer(Charsets.UTF_8).use { it.write(json.encodeToString(snapshot())) }
    }

    suspend fun importFrom(input: InputStream, merge: Boolean) = withContext(Dispatchers.IO) {
        val imported = input.reader(Charsets.UTF_8).use { json.decodeFromString<InputStatsData>(it.readText()) }
        mutex.withLock {
            ensureLoadedLocked()
            if (merge) {
                mergeLocked(imported)
            } else {
                working = WorkingStats.from(imported)
            }
            working.updatedAt = System.currentTimeMillis()
            pruneLocked()
            writeLocked()
        }
    }

    private fun mergeLocked(imported: InputStatsData) {
        val w = working
        w.hiddenPhrases.addAll(imported.hiddenPhrases)
        w.totalCharacters += imported.totalCharacters
        w.totalCommits += imported.totalCommits
        w.voiceCharacters += imported.voiceCharacters
        addCounts(w.phraseFrequency, imported.phraseFrequency)
        w.phraseFrequency.keys.removeAll { it in w.hiddenPhrases }
        keepTop(w.phraseFrequency, MAX_PHRASES_TO_KEEP)
        addCounts(w.dailyCharacters, imported.dailyCharacters)
        imported.hourlyByDay.forEach { (day, hours) ->
            addCounts(w.hourlyByDay.getOrPut(day) { HashMap() }, hours)
        }
        addCounts(w.charactersByApp, imported.charactersByApp)
        imported.charactersByAppByDay.forEach { (day, apps) ->
            addCounts(w.charactersByAppByDay.getOrPut(day) { HashMap() }, apps)
        }
        imported.weeklyPhraseFrequency.forEach { (week, values) ->
            addCounts(w.weeklyPhraseFrequency.getOrPut(week) { HashMap() }, values)
        }
    }

    suspend fun clear(mode: ClearMode) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            val w = working
            when (mode) {
                ClearMode.Counters -> {
                    w.totalCharacters = 0
                    w.totalCommits = 0
                    w.voiceCharacters = 0
                    w.dailyCharacters.clear()
                    w.hourlyByDay.clear()
                    w.charactersByApp.clear()
                    w.charactersByAppByDay.clear()
                }
                ClearMode.Phrases -> {
                    w.phraseFrequency.clear()
                    w.weeklyPhraseFrequency.clear()
                    w.hiddenPhrases.clear()
                }
                ClearMode.All -> {
                    working = WorkingStats()
                }
            }
            working.updatedAt = System.currentTimeMillis()
            writeLocked()
            store.deleteOldCopies()
        }
    }

    /** Permanently omit a phrase from overall and weekly rankings. */
    suspend fun hidePhrase(phrase: String) = withContext(Dispatchers.IO) {
        val normalized = phrase.trim()
        if (normalized.isEmpty()) return@withContext
        mutex.withLock {
            ensureLoadedLocked()
            val w = working
            w.phraseFrequency.remove(normalized)
            w.weeklyPhraseFrequency.values.forEach { it.remove(normalized) }
            w.hiddenPhrases.add(normalized)
            w.updatedAt = System.currentTimeMillis()
            writeLocked()
            store.deleteOldCopies()
        }
    }

    private val store by lazy {
        StatsFileStore(applicationContext.filesDir.resolve("slei/input_stats.json"))
    }

    private fun ensureLoadedLocked() {
        // Not initialized (user still locked): nothing to load, and [store] would throw.
        if (loaded || !::applicationContext.isInitialized) return
        val decoded = store.load { json.decodeFromString<InputStatsData>(it) } ?: InputStatsData()
        working = WorkingStats.from(decoded)
        pruneLocked()
        loaded = true
    }

    /**
     * Drop entries outside the retention windows and cap the rankings. Runs on load, on the first
     * commit of a new day, and before each write. Never runs per commit.
     */
    private fun pruneLocked(today: String = dateKey(0)) {
        val w = working
        val oldestDay = dateKey(RETAINED_DAY_COUNT - 1)
        val retainedWeeks = (0 until RETAINED_WEEK_COUNT).map(::weekStartKey).toSet()
        // 日粒度数据（字数/小时/应用）保留最近 35 天，覆盖 30 天月视图
        w.phraseFrequency.keys.removeAll { it in w.hiddenPhrases }
        w.dailyCharacters.keys.removeAll { it < oldestDay }
        w.hourlyByDay.keys.removeAll { it < oldestDay }
        w.hourlyByDay.values.forEach { hours -> hours.keys.removeAll { it !in 0..23 } }
        w.charactersByAppByDay.keys.removeAll { it < oldestDay }
        keepTop(w.charactersByApp, MAX_APP_ENTRIES)
        w.charactersByAppByDay.values.forEach { apps -> apps.keys.removeAll { it !in w.charactersByApp } }
        w.weeklyPhraseFrequency.keys.removeAll { it !in retainedWeeks }
        w.weeklyPhraseFrequency.values.forEach { phrases ->
            phrases.keys.removeAll { it in w.hiddenPhrases }
            keepTop(phrases, MAX_WEEKLY_PHRASES)
        }
        lastPrunedDay = today
    }

    private fun dateKey(daysAgo: Int): String {
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, -daysAgo)
        }
        return dayKey(calendar)
    }

    private fun dayKey(calendar: Calendar): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(calendar.time)

    fun weekStartKey(weeksAgo: Int = 0): String {
        val calendar = Calendar.getInstance().apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            val daysSinceMonday = (get(Calendar.DAY_OF_WEEK) - Calendar.MONDAY + 7) % 7
            add(Calendar.DAY_OF_YEAR, -daysSinceMonday - weeksAgo * 7)
        }
        return dayKey(calendar)
    }

    private fun <K> addCount(target: MutableMap<K, Long>, key: K, delta: Long) {
        target[key] = (target[key] ?: 0L) + delta
    }

    private fun <K> addCounts(target: MutableMap<K, Long>, source: Map<K, Long>) {
        source.forEach { (key, value) -> addCount(target, key, value) }
    }

    /** Keep only the [limit] highest-count entries. No-op while the map is within the limit. */
    private fun keepTop(map: MutableMap<String, Long>, limit: Int) {
        if (map.size <= limit) return
        val keep = map.entries.sortedByDescending { it.value }.take(limit).mapTo(HashSet<String>()) { it.key }
        map.keys.removeAll { it !in keep }
    }

    private fun scheduleFlushLocked() {
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(FLUSH_DELAY_MS)
            mutex.withLock {
                flushLocked()
                flushJob = null
            }
        }
    }

    /** Persist pending counters when an editor session finishes. */
    fun flush() {
        if (!::applicationContext.isInitialized) return
        scope.launch {
            mutex.withLock {
                flushJob?.cancel()
                flushJob = null
                if (loaded) flushLocked()
            }
        }
    }

    /** Final synchronous flush for service teardown, where an async job may be cancelled by process death. */
    fun flushBlocking() {
        if (!::applicationContext.isInitialized) return
        runBlocking(Dispatchers.IO) {
            mutex.withLock {
                flushJob?.cancel()
                flushJob = null
                if (loaded) flushLocked()
            }
        }
    }

    private fun writeLocked() {
        if (!::applicationContext.isInitialized) return
        pruneLocked()
        store.write(json.encodeToString(working.toData()))
    }

    /** Background save. On failure (e.g. storage full) counters stay in memory and the next flush retries. */
    private fun flushLocked() {
        runCatching { writeLocked() }.onFailure { Timber.w(it, "Could not save input stats") }
    }

    private const val FLUSH_DELAY_MS = 2_000L
    private const val MAX_PHRASES = 3_500
    private const val MAX_PHRASES_TO_KEEP = 3_000
    private const val MAX_WEEKLY_PHRASES = 300
    private const val MAX_APP_ENTRIES = 500
    private const val RETAINED_DAY_COUNT = 35
    private const val PREF_COLLECTION_ENABLED = "slei_stats_collection_enabled"
    const val RETAINED_WEEK_COUNT = 3
}
