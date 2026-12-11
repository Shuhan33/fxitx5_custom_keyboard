/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import android.os.Process
import fcitx5.slei.performance.SleiLifecycleBreadcrumbs
import fcitx5.slei.stats.InputStatsManager
import androidx.annotation.Keep
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import androidx.preference.PreferenceManager
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.CacheManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.data.prefs.SmartDefaultInitializer
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.input.clipboard.ClipboardAdapter
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.utils.AppUtil
import org.fcitx.fcitx5.android.utils.Locales
import org.fcitx.fcitx5.android.utils.setupForest
import org.fcitx.fcitx5.android.utils.startActivity
import org.fcitx.fcitx5.android.utils.isUserLocked
import timber.log.Timber
import kotlin.system.exitProcess

class FcitxApplication : Application() {

    val coroutineScope = MainScope() + CoroutineName("FcitxApplication")
    @Volatile
    private var pluginRefreshPending = false

    @Keep
    private val historyWeightListener = ManagedPreference.OnChangeListener<Int> { _, value ->
        UserConfigFiles.syncHistoryWeightPercent(value)
        FcitxDaemon.getFirstConnectionOrNull()?.runIfReady { reloadConfig() }
    }

    @Keep
    private val englishSpellListener = ManagedPreference.OnChangeListener<Boolean> { _, value ->
        org.fcitx.fcitx5.android.data.pinyin.EnglishSpellSettings.persist(value)
    }

    private val shutdownReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_SHUTDOWN) return
            Timber.d("Device shutting down, trying to save fcitx state...")
            val fcitx = FcitxDaemon.getFirstConnectionOrNull()
                ?: return Timber.d("No active fcitx connection, skipping")
            fcitx.runImmediately { save() }
        }
    }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_USER_UNLOCKED) return
            if (!isDirectBootMode) return
            Timber.d("Device unlocked, app will exit now and restart to normal mode")
            FcitxDaemon.getFirstConnectionOrNull()?.also {
                // try to shutdown fcitx gracefully
                FcitxDaemon.stopFcitx()
            }
            AppUtil.exit()
        }
    }

    private val restartFcitxInstanceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_RESTART_FCITX_INSTANCE) return
            if (FcitxDaemon.getFirstConnectionOrNull() != null) {
                Timber.i("Received broadcast '${intent.action}', try to restart fcitx instance ...")
                FcitxDaemon.restartFcitx()
            } else {
                Timber.i("Received broadcast '${intent.action}', but there's no fcitx instance")
            }
        }
    }

    private val pluginPackageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.data?.schemeSpecificPart == packageName) return
            if (pluginRefreshPending) return
            pluginRefreshPending = true
            coroutineScope.launch {
                try {
                    val synced = DataManager.getSyncedPluginSet()
                    val detected = DataManager.detectPlugins()
                    if (synced != detected) {
                        Timber.i("Plugin package state changed, restart fcitx to refresh plugin data")
                        FcitxDaemon.getFirstConnectionOrNull()?.also {
                            FcitxDaemon.restartFcitx()
                        }
                    }
                } finally {
                    pluginRefreshPending = false
                }
            }
        }
    }

    var isDirectBootMode = false
        private set

    val directBootAwareContext: Context
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isDirectBootMode) {
            createDeviceProtectedStorageContext()
        } else {
            applicationContext
        }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(wrapChineseLocale(base))
    }

    override fun onCreate() {
        super.onCreate()
        // First breadcrumb of the process: a small procUptime here means the process itself was cold-started.
        SleiLifecycleBreadcrumbs.mark(
            "process start pid=${Process.myPid()} procUptime=${SleiLifecycleBreadcrumbs.processUptimeMs()}ms"
        )
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("zh-CN"))
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        if (isUserLocked) {
            isDirectBootMode = true
            registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_UNLOCKED))
        }
        val ctx = directBootAwareContext

        if (!BuildConfig.DEBUG) {
            Thread.setDefaultUncaughtExceptionHandler { _, e ->
                val crashTime = System.currentTimeMillis()
                val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(ctx)
                val lastCrashTimePrefKey = "last_crash_time"
                val lastCrashTime = sharedPreferences.getLong(lastCrashTimePrefKey, -1L)
                // make sure it was written to persistent storage
                sharedPreferences.edit(commit = true) {
                    putLong(lastCrashTimePrefKey, crashTime)
                }
                if (crashTime - lastCrashTime <= 10_000L) {
                    // continuous crashes within 10 seconds, maybe in a crash loop. just bail
                    exitProcess(10)
                }
                // Record the crash as the newest breadcrumb, so the persisted
                // report carries the leading events leading up to it.
                SleiLifecycleBreadcrumbs.markCrash(e)
                // Persist the stack trace to internal storage so it survives after the
                // crash dialog is dismissed and can be reviewed in the data settings page.
                persistCrashReport(ctx, crashTime, e)
                startActivity<LogActivity> {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    putExtra(LogActivity.FROM_CRASH, true)
                    // avoid transaction overflow
                    val truncated = e.stackTraceToString().let {
                        if (it.length > MAX_STACKTRACE_SIZE)
                            it.take(MAX_STACKTRACE_SIZE) + "<truncated>"
                        else
                            it
                    }
                    putExtra(LogActivity.CRASH_STACK_TRACE, truncated)
                }
                exitProcess(10)
            }
        }

        instance = this
        // we don't have AppPrefs available yet
        val sharedPrefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        Timber.setupForest(verbose = sharedPrefs.getBoolean("verbose_log", false))

        Timber.d("isDirectBootMode=$isDirectBootMode")

        AppPrefs.init(sharedPrefs)
        SplitKeyboardStateManager.init(this)
        // Smart settings initialization (on first install)
        SmartDefaultInitializer.initialize(this, AppPrefs.getInstance())
        // record last pid for crash logs
        AppPrefs.getInstance().internal.pid.apply {
            val currentPid = Process.myPid()
            lastPid = getValue()
            Timber.d("Last pid is $lastPid. Set it to current pid: $currentPid")
            setValue(currentPid)
        }
        ClipboardManager.init(ctx)
        runCatching { InputStatsManager.init(ctx) }
            .onFailure { Timber.w(it, "InputStatsManager init failed, stats stay disabled") }
        ThemeManager.init(resources.configuration)
        if (!isDirectBootMode) {
            coroutineScope.launch(Dispatchers.IO) { installPersonalMisreadingAsset() }
            UserConfigFiles.seedBundledDefaultsIfMissing()
            val weightPref = AppPrefs.getInstance().advanced.userHistoryWeightPercent
            UserConfigFiles.syncHistoryWeightPercent(weightPref.getValue())
            weightPref.registerOnChangeListener(historyWeightListener)
            val spellPref = AppPrefs.getInstance().keyboard.englishSpellCandidates
            org.fcitx.fcitx5.android.data.pinyin.EnglishSpellSettings.persist(spellPref.getValue())
            spellPref.registerOnChangeListener(englishSpellListener)
        }
        // Start custom font I/O while the IME daemon is initializing so first view creation can
        // reuse the cached typefaces instead of doing all file work on the main thread.
        FontProviders.preloadFontsAsync()
        if (!isDirectBootMode) {
            coroutineScope.launch { CacheManager.trimTransientCaches() }
        }
        Locales.onLocaleChange(resources.configuration)
        registerReceiver(shutdownReceiver, IntentFilter(Intent.ACTION_SHUTDOWN))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isDirectBootMode) {
            AppPrefs.getInstance().syncToDeviceEncryptedStorage()
            ThemeManager.syncToDeviceEncryptedStorage()
        }
        ContextCompat.registerReceiver(
            this,
            restartFcitxInstanceReceiver,
            IntentFilter(ACTION_RESTART_FCITX_INSTANCE),
            PERMISSION_TEST_INPUT_METHOD,
            null,
            ContextCompat.RECEIVER_EXPORTED
        )
        registerReceiver(pluginPackageChangeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
    }

    // FCITX_DATA_HOME is set by native-lib.cpp to this same external-files
    // directory (with filesDir as fallback). No asset means leave user data alone.
    private fun installPersonalMisreadingAsset() {
        val bytes = try {
            assets.open("slei/slei_misreading_extra.txt").use { it.readBytes() }
        } catch (_: java.io.FileNotFoundException) {
            return
        } catch (e: java.io.IOException) {
            Timber.w(e, "Could not read personal misreading asset")
            return
        }
        runCatching {
            val target = File(getExternalFilesDir(null) ?: filesDir, "data/pinyin/slei_misreading_extra.txt")
            // Compare complete content, so changes cannot be missed by a stale header.
            if (target.isFile && target.readBytes().contentEquals(bytes)) return
            check(target.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
            val temp = File.createTempFile("slei-misreading-", ".tmp", target.parentFile)
            try {
                temp.writeBytes(bytes)
                check(temp.renameTo(target)) { "Cannot replace personal misreading table" }
            } finally {
                temp.delete()
            }
        }.onFailure { Timber.w(it, "Could not install personal misreading asset") }
    }

    private fun wrapChineseLocale(base: Context): Context {
        val locale = Locale.SIMPLIFIED_CHINESE
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        }
        return base.createConfigurationContext(config)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        ThemeManager.onSystemPlatteChange(newConfig)
        Locales.onLocaleChange(newConfig)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        SleiLifecycleBreadcrumbs.mark("onTrimMemory level=$level")
        ClipboardAdapter.trimMemory(level)
        // Never release the font caches on trims. Real fontset changes are pushed by
        // ConfigProviders' file watcher, so a trim can never leave the caches stale;
        // releasing Typeface objects only re-arms the next keyboard build to re-parse
        // (possibly multi-megabyte) font files on the main thread, which measured as
        // the dominant segment of mid-session cold rebuilds (kb:Text 1.5-1.9s).
    }

    override fun onLowMemory() {
        super.onLowMemory()
        SleiLifecycleBreadcrumbs.mark("onLowMemory")
        ClipboardAdapter.trimMemory(Int.MAX_VALUE)
        FontProviders.trimMemory()
    }

    /**
     * Write a self-contained crash report into internal storage and keep only the
     * newest [MAX_CRASH_REPORTS] files. Never throws: crash handling must not fail.
     */
    private fun persistCrashReport(context: Context, crashTime: Long, e: Throwable) {
        runCatching {
            val dir = File(context.filesDir, CRASH_REPORT_DIR)
            if (!dir.exists() && !dir.mkdirs()) return
            val stack = e.stackTraceToString().let {
                if (it.length > MAX_STACKTRACE_SIZE)
                    it.take(MAX_STACKTRACE_SIZE) + "<truncated>"
                else
                    it
            }
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
            val file = File(
                dir,
                "crash-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(crashTime)) + ".txt"
            )
            file.writeText(
                buildString {
                    append("time: ").append(formatter.format(Date(crashTime))).append('\n')
                    append("version: ").append(BuildConfig.VERSION_NAME)
                        .append(" (").append(BuildConfig.VERSION_CODE).append(")\n")
                    append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                        .append(", Android ").append(Build.VERSION.RELEASE)
                        .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                    append("thread: ").append(Thread.currentThread().name).append("\n\n")
                    append(stack)
                    if (!stack.endsWith("\n")) append('\n')
                    // Forensic context: the exact sequence of input lifecycle events
                    // (which app was focused, theme switches, window hidden/shown,
                    // config changes) that preceded this crash. Older entries first.
                    append("\n--- lifecycle breadcrumbs (old → new) ---\n")
                    append(SleiLifecycleBreadcrumbs.snapshot())
                    append('\n')
                }
            )
            val files = dir.listFiles()?.sortedBy { it.name } ?: return
            val staleCount = files.size - MAX_CRASH_REPORTS
            if (staleCount > 0) {
                // names are timestamp-ordered ascending, so the oldest files come first
                files.take(staleCount).forEach { it.delete() }
            }
        }
    }

    companion object {
        private var lastPid: Int? = null
        private var instance: FcitxApplication? = null
        fun getInstance() =
            instance ?: throw IllegalStateException("FcitxApplication has not been created!")

        fun getLastPid() = lastPid
        private const val MAX_STACKTRACE_SIZE = 128000
        private const val MAX_CRASH_REPORTS = 10
        const val CRASH_REPORT_DIR = "crash_reports"

        const val ACTION_RESTART_FCITX_INSTANCE =
            "${BuildConfig.APPLICATION_ID}.action.RESTART_FCITX_INSTANCE"

        /**
         * This permission is requested by com.android.shell, makes it possible to restart
         * fcitx instance from `adb shell am` command:
         * ```sh
         * adb shell am broadcast -a org.fcitx.fcitx5.android.action.RESTART_FCITX_INSTANCE
         * ```
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-7.0.0_r1/packages/Shell/AndroidManifest.xml#67
         *
         * other candidate: android.permission.TEST_INPUT_METHOD requires Android 14
         * https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-14.0.0_r1/packages/Shell/AndroidManifest.xml#628
         */
        const val PERMISSION_TEST_INPUT_METHOD = "android.permission.READ_INPUT_STATE"
    }
}
