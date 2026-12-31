/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import android.content.Context
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.stats.StatsFileStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.utils.isUserLocked
import timber.log.Timber
import java.io.File
import java.io.IOException

/** Keeps [VoiceUsage] on this device. Nothing is read until the first call or visit to the page. */
object VoiceUsageStore {
    private const val FILE_PATH = "slei/voice_usage.json"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    // Both guarded by [mutex].
    private var store: StatsFileStore? = null
    private var usage = VoiceUsage()

    /** Follows the same switch as the typing statistics. */
    fun record(context: Context, call: VoiceCall) {
        if (!InputStatsManager.isCollectionEnabled() || context.isUserLocked) return
        val appContext = context.applicationContext
        scope.launch {
            mutex.withLock {
                val store = openLocked(appContext)
                usage += call
                try {
                    store.write(json.encodeToString(VoiceUsage.serializer(), usage))
                } catch (e: IOException) {
                    Timber.w(e, "Cannot save voice usage")
                }
            }
        }
    }

    suspend fun snapshot(context: Context): VoiceUsage = withContext(Dispatchers.IO) {
        if (context.isUserLocked) return@withContext VoiceUsage()
        mutex.withLock {
            openLocked(context.applicationContext)
            usage
        }
    }

    /** Throws [IOException] when the empty state cannot be saved. */
    suspend fun clear(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val store = openLocked(context.applicationContext)
            store.write(json.encodeToString(VoiceUsage.serializer(), VoiceUsage()))
            store.deleteOldCopies()
            usage = VoiceUsage()
        }
    }

    private fun openLocked(context: Context): StatsFileStore = store
        ?: StatsFileStore(File(context.filesDir, FILE_PATH)).also { opened ->
            usage = opened.load { json.decodeFromString(VoiceUsage.serializer(), it).upgraded() }
                ?: VoiceUsage()
            store = opened
        }
}
