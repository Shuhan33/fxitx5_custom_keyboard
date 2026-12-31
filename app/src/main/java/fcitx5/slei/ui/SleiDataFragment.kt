/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.ClipData
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.EditTextPreference
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.performance.SleiPerformanceMetrics
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.suggestions.EmailSuggestionManager
import fcitx5.slei.voice.VoiceUsageStore
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.LogActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SleiDataFragment : PaddingPreferenceFragment() {
    private var overviewPreference: Preference? = null
    private var topPhrasesPreference: Preference? = null
    private var voiceUsagePreference: Preference? = null
    private var directoryPreference: Preference? = null

    private val prefs by lazy {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri -> uri?.let(::exportTo) }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.slei_stats_import)
            .setItems(arrayOf(getString(R.string.slei_stats_merge), getString(R.string.slei_stats_replace))) { _, which ->
                importFrom(uri, merge = which == 0)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val directoryLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            requireContext().contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            prefs.edit().putString(BACKUP_TREE_KEY, uri.toString()).apply()
        }.onFailure(::showError)
        refreshDirectorySummary()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.slei_privacy_category) {
                addPreference(R.string.slei_privacy_entry, R.string.slei_privacy_entry_summary) {
                    navigateWithAnim(SettingsRoute.SleiPrivacy)
                }
            }
            addCategory(R.string.slei_stats_category) {
                addPreference(SwitchPreferenceCompat(context).apply {
                    title = getString(R.string.slei_stats_collection)
                    summary = getString(R.string.slei_stats_collection_summary)
                    isChecked = InputStatsManager.isCollectionEnabled()
                    setOnPreferenceChangeListener { _, newValue ->
                        InputStatsManager.setCollectionEnabled(newValue as Boolean)
                        true
                    }
                })
                overviewPreference = Preference(context).apply {
                    title = getString(R.string.slei_stats_overview)
                    isSelectable = false
                }.also { addPreference(it) }
                topPhrasesPreference = Preference(context).apply {
                    title = getString(R.string.slei_stats_top_phrases)
                    summary = getString(R.string.slei_stats_manage_hint)
                    setOnPreferenceClickListener {
                        showPhraseManager()
                        true
                    }
                }.also { addPreference(it) }
                addPreference(R.string.slei_weekly_report, R.string.slei_weekly_report_summary) {
                    navigateWithAnim(SettingsRoute.SleiWeeklyReport)
                }
                voiceUsagePreference = Preference(context).apply {
                    title = getString(R.string.voice_usage_title)
                    setOnPreferenceClickListener {
                        navigateWithAnim(SettingsRoute.SleiVoiceUsage)
                        true
                    }
                }.also { addPreference(it) }
                addPreference(R.string.slei_stats_export) { exportStats() }
                addPreference(R.string.slei_stats_import) {
                    importLauncher.launch(arrayOf("application/json", "text/json", "text/plain"))
                }
                addPreference(R.string.slei_stats_clear) { showClearDialog() }
            }
            addCategory(R.string.slei_personalization_category) {
                addPreference(EditTextPreference(context).apply {
                    key = EmailSuggestionManager.PREF_DOMAINS
                    title = getString(R.string.slei_email_domains)
                    dialogTitle = title
                    text = prefs.getString(key, EmailSuggestionManager.DEFAULT_DOMAINS)
                    summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
                    setOnBindEditTextListener { editText ->
                        editText.isSingleLine = false
                        editText.minLines = 2
                    }
                })
                addPreference(R.string.slei_learned_emails, R.string.slei_learned_emails_managed_in_privacy) {
                    navigateWithAnim(SettingsRoute.SleiPrivacy)
                }
                addPreference(R.string.slei_personal_phrases, R.string.slei_personal_phrases_summary) {
                    navigateWithAnim(SettingsRoute.PinyinCustomPhrase)
                }
                addPreference(R.string.slei_dictionary_manager, R.string.slei_dictionary_manager_summary) {
                    navigateWithAnim(SettingsRoute.PinyinDict(""))
                }
                directoryPreference = Preference(context).apply {
                    title = getString(R.string.slei_backup_directory)
                    setOnPreferenceClickListener {
                        directoryLauncher.launch(selectedTreeUri())
                        true
                    }
                }.also { addPreference(it) }
            }
            addCategory(R.string.slei_performance_category) {
                addPreference(
                    getString(R.string.slei_performance_diagnostics),
                    SleiPerformanceMetrics.summary()
                )
                addPreference(
                    R.string.slei_performance_copy,
                    R.string.slei_performance_copy_summary
                ) { copyPerformanceReport() }
                addPreference(
                    R.string.slei_performance_detail,
                    R.string.slei_performance_detail_summary
                ) { navigateWithAnim(SettingsRoute.SleiPerformance) }
                addPreference(
                    R.string.slei_crash_last,
                    R.string.slei_crash_last_summary
                ) { openLastCrashReport() }
            }
        }
        refreshDirectorySummary()
        refreshStats()
    }

    override fun onResume() {
        super.onResume()
        refreshStats()
    }

    private fun refreshStats() {
        if (overviewPreference == null) return
        lifecycleScope.launch {
            val data = InputStatsManager.snapshot()
            overviewPreference?.summary = getString(
                R.string.slei_stats_overview_summary,
                data.totalCharacters,
                data.totalCommits,
                data.dailyCharacters[today()] ?: 0L
            ) + if (data.voiceCharacters > 0) {
                "\n" + getString(R.string.voice_usage_overview_share, data.voiceCharacters)
            } else {
                ""
            }
            topPhrasesPreference?.summary = data.phraseFrequency.entries
                .sortedByDescending { it.value }
                .take(10)
                .joinToString("\n") { "${it.key}  ·  ${it.value}" }
                .ifBlank { getString(R.string.slei_stats_empty) }
            val voice = VoiceUsageStore.snapshot(requireContext()).totals
            val latency = voice.averageLatencyMs
            voiceUsagePreference?.summary = when {
                voice.calls == 0L -> getString(R.string.voice_usage_empty)
                latency == null -> getString(R.string.voice_usage_summary_no_latency, voice.calls, voice.audioMs / 60_000.0)
                else -> getString(
                    R.string.voice_usage_summary, voice.calls, voice.audioMs / 60_000.0, latency / 1000.0
                )
            }
        }
    }

    private fun exportStats() {
        val tree = selectedTreeUri()?.let { DocumentFile.fromTreeUri(requireContext(), it) }
        if (tree?.canWrite() == true) {
            val name = exportFileName()
            val file = tree.createFile("application/json", name)
            if (file != null) exportTo(file.uri) else showError(IllegalStateException(getString(R.string.slei_export_failed)))
        } else {
            exportLauncher.launch(exportFileName())
        }
    }

    private fun exportTo(uri: Uri) {
        lifecycleScope.launch {
            runCatching {
                requireContext().contentResolver.openOutputStream(uri, "wt")!!.use {
                    InputStatsManager.exportTo(it)
                }
            }.onSuccess {
                Toast.makeText(requireContext(), R.string.slei_export_done, Toast.LENGTH_SHORT).show()
            }.onFailure(::showError)
        }
    }

    private fun importFrom(uri: Uri, merge: Boolean) {
        lifecycleScope.launch {
            runCatching {
                requireContext().contentResolver.openInputStream(uri)!!.use {
                    InputStatsManager.importFrom(it, merge)
                }
            }.onSuccess {
                Toast.makeText(requireContext(), R.string.slei_import_done, Toast.LENGTH_SHORT).show()
                refreshStats()
            }.onFailure(::showError)
        }
    }

    private fun showClearDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.slei_stats_clear)
            .setItems(
                arrayOf(
                    getString(R.string.slei_clear_counters),
                    getString(R.string.slei_clear_phrases),
                    getString(R.string.slei_clear_all)
                )
            ) { _, which ->
                val mode = when (which) {
                    0 -> InputStatsManager.ClearMode.Counters
                    1 -> InputStatsManager.ClearMode.Phrases
                    else -> InputStatsManager.ClearMode.All
                }
                lifecycleScope.launch {
                    InputStatsManager.clear(mode)
                    if (mode == InputStatsManager.ClearMode.All) VoiceUsageStore.clear(requireContext())
                    refreshStats()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showPhraseManager() {
        lifecycleScope.launch {
            val phrases = InputStatsManager.snapshot().phraseFrequency.entries
                .sortedByDescending { it.value }
                .take(50)
            if (phrases.isEmpty()) {
                Toast.makeText(requireContext(), R.string.slei_stats_empty, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val density = resources.displayMetrics.density
            val content = LinearLayout(requireContext()).apply {
                orientation = LinearLayout.VERTICAL
                val horizontal = (20 * density).toInt()
                val vertical = (6 * density).toInt()
                setPadding(horizontal, vertical, horizontal, vertical)
            }
            val dialog = AlertDialog.Builder(requireContext())
                .setTitle(R.string.slei_stats_manage_phrases)
                .setView(ScrollView(requireContext()).apply { addView(content) })
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            phrases.forEach { entry ->
                content.addView(TextView(requireContext()).apply {
                    text = "${entry.key}  ·  ${entry.value}"
                    textSize = 17f
                    setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
                    setOnLongClickListener {
                        AlertDialog.Builder(requireContext())
                            .setMessage(getString(R.string.slei_stats_hide_phrase_confirm, entry.key))
                            .setPositiveButton(R.string.slei_stats_hide) { _, _ ->
                                lifecycleScope.launch {
                                    InputStatsManager.hidePhrase(entry.key)
                                    dialog.dismiss()
                                    refreshStats()
                                    Toast.makeText(
                                        requireContext(),
                                        R.string.slei_stats_phrase_hidden,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                        true
                    }
                }, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            dialog.show()
        }
    }

    private fun selectedTreeUri(): Uri? = prefs.getString(BACKUP_TREE_KEY, null)?.let(Uri::parse)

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

    private fun refreshDirectorySummary() {
        directoryPreference?.summary = selectedTreeUri()?.toString()
            ?: getString(R.string.slei_backup_directory_summary)
    }

    private fun showError(error: Throwable) {
        Toast.makeText(requireContext(), error.message ?: getString(R.string.unknown_error), Toast.LENGTH_LONG).show()
    }

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
    private fun exportFileName() = "slei-input-stats-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())}.json"

    companion object {
        private const val BACKUP_TREE_KEY = "slei_backup_tree_uri"
        private const val MAX_CRASH_REPORT_TEXT = 20000
    }
}
