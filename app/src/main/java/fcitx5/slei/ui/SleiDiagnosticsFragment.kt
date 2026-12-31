/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import fcitx5.slei.performance.SleiPerformanceMetrics
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.CacheManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.toast
import java.io.File

/** 「性能与崩溃记录」：排查卡顿和崩溃用的报告。 */
class SleiDiagnosticsFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addPreference(getString(R.string.slei_performance_diagnostics), SleiPerformanceMetrics.summary())
            addPreference(R.string.slei_performance_detail, R.string.slei_performance_detail_summary) {
                navigateWithAnim(SettingsRoute.SleiPerformance)
            }
            addPreference(R.string.slei_performance_copy, R.string.slei_performance_copy_summary) {
                copyPerformanceReport()
            }
            addPreference(R.string.slei_crash_last, R.string.slei_crash_last_summary) { openLastCrashReport() }
            addPreference(R.string.clear_cache) {
                lifecycleScope.launch {
                    CacheManager.clearTransientCaches()
                    ctx.toast(R.string.clear_cache_done)
                }
            }
        }
    }

    private fun copyPerformanceReport() {
        val report = SleiPerformanceMetrics.report()
        // Do not let the IME pick this diagnostics copy up as the next clipboard suggestion.
        AppPrefs.getInstance().internal.suppressNextClipboardSuggestion.setValue(true)
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.slei_performance_diagnostics), report)
        )
        Toast.makeText(requireContext(), R.string.slei_performance_copied, Toast.LENGTH_SHORT).show()
    }

    private fun openLastCrashReport() {
        val latest = latestCrashReportText()
            ?: run {
                Toast.makeText(requireContext(), R.string.slei_crash_none, Toast.LENGTH_SHORT).show()
                return
            }
        val intent = Intent(requireContext(), LogActivity::class.java).apply {
            putExtra(LogActivity.FROM_CRASH, true)
            putExtra(LogActivity.CRASH_STACK_TRACE, latest)
        }
        startActivity(intent)
    }

    private fun latestCrashReportText(): String? {
        val file = crashReportFiles()
            .maxByOrNull { it.name }
            ?: return null
        return runCatching { file.readText().take(MAX_CRASH_REPORT_TEXT) }.getOrNull()
    }

    /**
     * Crash reports live in credential-encrypted filesDir normally, but a crash before the first
     * unlock is written to device-protected storage, so both directories are considered.
     */
    private fun crashReportFiles(): List<File> {
        val dirs = listOfNotNull(
            File(requireContext().filesDir, FcitxApplication.CRASH_REPORT_DIR),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                File(
                    requireContext().createDeviceProtectedStorageContext().filesDir,
                    FcitxApplication.CRASH_REPORT_DIR
                )
            } else {
                null
            }
        )
        return dirs.flatMap { dir ->
            dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("crash-") }
                .orEmpty()
        }
    }

    private companion object {
        const val MAX_CRASH_REPORT_TEXT = 20000
    }
}
