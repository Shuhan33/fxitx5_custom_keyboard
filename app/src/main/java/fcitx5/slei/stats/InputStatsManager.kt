/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

import android.content.Context
import android.os.Build
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.utils.userManager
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
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
data class InputStatsData(
    val formatVersion: Int = 4,
    val totalCharacters: Long = 0,
    val totalCommits: Long = 0,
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
    private var data = InputStatsData()
    private var flushJob: Job? = null

    fun init(context: Context) {
        if (::applicationContext.isInitialized) return
        // Before first unlock (Direct Boot) credential-encrypted storage is unavailable.
        // Stay inert: no preferences, no files. The process restarts on unlock.
        if (isUserLocked(context)) {
            collectionEnabled = false
            return
        }
        applicationContext = context.applicationContext
        collectionEnabled = PreferenceManager.getDefaultSharedPreferences(applicationContext)
            .getBoolean(PREF_COLLECTION_ENABLED, true)
        scope.launch { mutex.withLock { ensureLoadedLocked() } }
    }

    private fun isUserLocked(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !context.userManager.isUserUnlocked

    fun isCollectionEnabled(): Boolean = collectionEnabled

    fun setCollectionEnabled(enabled: Boolean) {
        collectionEnabled = enabled
        if (::applicationContext.isInitialized) {
            PreferenceManager.getDefaultSharedPreferences(applicationContext)
                .edit().putBoolean(PREF_COLLECTION_ENABLED, enabled).apply()
        }
    }

    fun recordCommit(text: String, sensitive: Boolean, pkg: String? = null) {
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

                val phrase = text.trim()
                    .replace(Regex("\\s+"), " ")
                    .takeIf { it.length in 2..40 && it.any(Char::isLetterOrDigit) }
                val phrases = data.phraseFrequency.toMutableMap()
                if (phrase != null && phrase !in data.hiddenPhrases) {
                    phrases[phrase] = (phrases[phrase] ?: 0L) + 1L
                }
                if (phrases.size > MAX_PHRASES) {
                    phrases.entries.sortedByDescending { it.value }
                        .drop(MAX_PHRASES_TO_KEEP)
                        .forEach { phrases.remove(it.key) }
                }
                val date = java.util.Calendar.getInstance()
                val today = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(date.time)
                val currentWeek = weekStartKey()
                val daily = data.dailyCharacters.toMutableMap()
                daily[today] = (daily[today] ?: 0L) + characterCount
                val hourly = data.hourlyByDay
                    .mapValuesTo(mutableMapOf()) { (_, hours) -> hours.toMutableMap() }
                val hourBuckets = hourly.getOrPut(today) { mutableMapOf() }
                hourBuckets[date.get(java.util.Calendar.HOUR_OF_DAY)] =
                    (hourBuckets[date.get(java.util.Calendar.HOUR_OF_DAY)] ?: 0L) + characterCount
                val appsByDay = data.charactersByAppByDay
                    .mapValuesTo(mutableMapOf()) { (_, apps) -> apps.toMutableMap() }
                if (pkg != null) {
                    val appBuckets = appsByDay.getOrPut(today) { mutableMapOf() }
                    appBuckets[pkg] = (appBuckets[pkg] ?: 0L) + characterCount
                }
                val charactersByApp = data.charactersByApp.toMutableMap()
                if (pkg != null) {
                    charactersByApp[pkg] = (charactersByApp[pkg] ?: 0L) + characterCount
                }
                val weekly = data.weeklyPhraseFrequency
                    .mapValuesTo(mutableMapOf()) { (_, values) -> values.toMutableMap() }
                if (phrase != null && phrase !in data.hiddenPhrases) {
                    val weekPhrases = weekly.getOrPut(currentWeek) { mutableMapOf() }
                    weekPhrases[phrase] = (weekPhrases[phrase] ?: 0L) + 1L
                }
                data = data.copy(
                    totalCharacters = data.totalCharacters + characterCount,
                    totalCommits = data.totalCommits + 1L,
                    phraseFrequency = phrases,
                    dailyCharacters = daily,
                    hourlyByDay = hourly,
                    charactersByApp = charactersByApp,
                    charactersByAppByDay = appsByDay,
                    weeklyPhraseFrequency = weekly,
                    updatedAt = System.currentTimeMillis()
                )
                pruneWeeklyDetailsLocked()
                scheduleFlushLocked()
            }
        }
    }

    suspend fun snapshot(): InputStatsData = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            data.copy(
                phraseFrequency = data.phraseFrequency.toMap(),
                dailyCharacters = data.dailyCharacters.toMap(),
                hourlyByDay = data.hourlyByDay.mapValues { (_, hours) -> hours.toMap() },
                charactersByApp = data.charactersByApp.toMap(),
                charactersByAppByDay = data.charactersByAppByDay.mapValues { (_, apps) -> apps.toMap() }
            )
        }
    }

    suspend fun exportTo(output: OutputStream) = withContext(Dispatchers.IO) {
        output.writer(Charsets.UTF_8).use { it.write(json.encodeToString(snapshot())) }
    }

    suspend fun importFrom(input: InputStream, merge: Boolean) = withContext(Dispatchers.IO) {
        val imported = input.reader(Charsets.UTF_8).use { json.decodeFromString<InputStatsData>(it.readText()) }
        mutex.withLock {
            ensureLoadedLocked()
            data = if (!merge) {
                imported.copy(updatedAt = System.currentTimeMillis())
            } else {
                val phrases = data.phraseFrequency.toMutableMap()
                imported.phraseFrequency.forEach { (key, value) -> phrases[key] = (phrases[key] ?: 0L) + value }
                val daily = data.dailyCharacters.toMutableMap()
                imported.dailyCharacters.forEach { (key, value) -> daily[key] = (daily[key] ?: 0L) + value }
                val hourly = data.hourlyByDay
                    .mapValuesTo(mutableMapOf()) { (_, hours) -> hours.toMutableMap() }
                imported.hourlyByDay.forEach { (day, hours) ->
                    val target = hourly.getOrPut(day) { mutableMapOf() }
                    hours.forEach { (hour, value) -> target[hour] = (target[hour] ?: 0L) + value }
                }
                val charactersByApp = data.charactersByApp.toMutableMap()
                imported.charactersByApp.forEach { (pkg, value) ->
                    charactersByApp[pkg] = (charactersByApp[pkg] ?: 0L) + value
                }
                val appsByDay = data.charactersByAppByDay
                    .mapValuesTo(mutableMapOf()) { (_, apps) -> apps.toMutableMap() }
                imported.charactersByAppByDay.forEach { (day, apps) ->
                    val target = appsByDay.getOrPut(day) { mutableMapOf() }
                    apps.forEach { (pkg, value) -> target[pkg] = (target[pkg] ?: 0L) + value }
                }
                val weekly = data.weeklyPhraseFrequency
                    .mapValuesTo(mutableMapOf()) { (_, values) -> values.toMutableMap() }
                imported.weeklyPhraseFrequency.forEach { (week, values) ->
                    val target = weekly.getOrPut(week) { mutableMapOf() }
                    values.forEach { (phrase, value) -> target[phrase] = (target[phrase] ?: 0L) + value }
                }
                val hidden = data.hiddenPhrases + imported.hiddenPhrases
                InputStatsData(
                    totalCharacters = data.totalCharacters + imported.totalCharacters,
                    totalCommits = data.totalCommits + imported.totalCommits,
                    phraseFrequency = phrases.filterKeys { it !in hidden }.entries
                        .sortedByDescending { it.value }.take(MAX_PHRASES_TO_KEEP)
                        .associate { it.key to it.value },
                    dailyCharacters = daily,
                    hourlyByDay = hourly,
                    charactersByApp = charactersByApp,
                    charactersByAppByDay = appsByDay,
                    weeklyPhraseFrequency = weekly.mapValues { (_, values) ->
                        values.filterKeys { it !in hidden }
                    },
                    hiddenPhrases = hidden
                )
            }
            pruneWeeklyDetailsLocked()
            writeLocked()
        }
    }

    suspend fun clear(mode: ClearMode) = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureLoadedLocked()
            data = when (mode) {
                ClearMode.Counters -> data.copy(
                    totalCharacters = 0,
                    totalCommits = 0,
                    dailyCharacters = emptyMap(),
                    hourlyByDay = emptyMap(),
                    charactersByApp = emptyMap(),
                    charactersByAppByDay = emptyMap()
                )
                ClearMode.Phrases -> data.copy(
                    phraseFrequency = emptyMap(),
                    weeklyPhraseFrequency = emptyMap(),
                    hiddenPhrases = emptySet()
                )
                ClearMode.All -> InputStatsData()
            }.copy(updatedAt = System.currentTimeMillis())
            writeLocked()
        }
    }

    /** Permanently omit a phrase from overall and weekly rankings. */
    suspend fun hidePhrase(phrase: String) = withContext(Dispatchers.IO) {
        val normalized = phrase.trim()
        if (normalized.isEmpty()) return@withContext
        mutex.withLock {
            ensureLoadedLocked()
            data = data.copy(
                phraseFrequency = data.phraseFrequency - normalized,
                weeklyPhraseFrequency = data.weeklyPhraseFrequency.mapValues { (_, phrases) ->
                    phrases - normalized
                },
                hiddenPhrases = data.hiddenPhrases + normalized,
                updatedAt = System.currentTimeMillis()
            )
            writeLocked()
        }
    }

    private fun statsFile() = applicationContext.filesDir.resolve("slei/input_stats.json")

    private fun ensureLoadedLocked() {
        // Not initialized (user still locked): nothing to load, and statsFile() would throw.
        if (loaded || !::applicationContext.isInitialized) return
        data = runCatching {
            val file = statsFile()
            if (file.exists()) json.decodeFromString<InputStatsData>(file.readText()) else InputStatsData()
        }.getOrDefault(InputStatsData())
        pruneWeeklyDetailsLocked()
        loaded = true
    }

    private fun pruneWeeklyDetailsLocked() {
        val retainedWeeks = (0 until RETAINED_WEEK_COUNT).map(::weekStartKey).toSet()
        // 日粒度数据（字数/小时/应用）保留最近 35 天，覆盖 30 天月视图
        val oldestDay = dateKey(RETAINED_DAY_COUNT - 1)
        val cappedApps = data.charactersByApp.entries
            .sortedByDescending { it.value }.take(MAX_APP_ENTRIES)
            .associate { it.key to it.value }
        data = data.copy(
            formatVersion = 4,
            phraseFrequency = data.phraseFrequency.filterKeys { it !in data.hiddenPhrases },
            dailyCharacters = data.dailyCharacters.filterKeys { it >= oldestDay },
            hourlyByDay = data.hourlyByDay.filterKeys { it >= oldestDay }
                .mapValues { (_, hours) -> hours.filterKeys { it in 0..23 } },
            charactersByApp = cappedApps,
            charactersByAppByDay = data.charactersByAppByDay.filterKeys { it >= oldestDay }
                .mapValues { (_, apps) -> apps.filterKeys { it in cappedApps } },
            weeklyPhraseFrequency = data.weeklyPhraseFrequency
                .filterKeys { it in retainedWeeks }
                .mapValues { (_, phrases) ->
                    phrases.filterKeys { it !in data.hiddenPhrases }.entries
                        .sortedByDescending { it.value }.take(MAX_WEEKLY_PHRASES)
                        .associate { it.key to it.value }
                }
        )
    }

    private fun dateKey(daysAgo: Int): String {
        val calendar = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            add(java.util.Calendar.DAY_OF_YEAR, -daysAgo)
        }
        return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(calendar.time)
    }

    fun weekStartKey(weeksAgo: Int = 0): String {
        val calendar = java.util.Calendar.getInstance().apply {
            firstDayOfWeek = java.util.Calendar.MONDAY
            minimalDaysInFirstWeek = 4
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            val daysSinceMonday = (get(java.util.Calendar.DAY_OF_WEEK) - java.util.Calendar.MONDAY + 7) % 7
            add(java.util.Calendar.DAY_OF_YEAR, -daysSinceMonday - weeksAgo * 7)
        }
        return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(calendar.time)
    }

    private fun scheduleFlushLocked() {
        flushJob?.cancel()
        flushJob = scope.launch {
            delay(FLUSH_DELAY_MS)
            mutex.withLock {
                writeLocked()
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
                if (loaded) writeLocked()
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
                if (loaded) writeLocked()
            }
        }
    }

    private fun writeLocked() {
        if (!::applicationContext.isInitialized) return
        val file = statsFile()
        file.parentFile?.mkdirs()
        val temp = file.resolveSibling("${file.name}.tmp")
        temp.writeText(json.encodeToString(data))
        if (!temp.renameTo(file)) {
            file.writeText(temp.readText())
            temp.delete()
        }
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
