/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.format.Formatter
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.suggestions.EmailSuggestionManager
import fcitx5.slei.voice.VoiceUsageStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.clipboardsync.MainService
import org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardSyncSettingsActivity
import org.fcitx.fcitx5.android.data.clipboard.ClipboardCategory
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import java.io.File

/**
 * 「隐私与数据」：集中查看本机保存的输入统计、已学习邮箱、剪贴板历史、同步状态和崩溃报告，
 * 并提供带确认的清理入口。
 *
 * Reads and writes run on Dispatchers.IO. Writes use NonCancellable so that leaving the page
 * midway cannot leave a clear half-finished. Refreshes are tied to the view lifecycle.
 */
class SleiPrivacyFragment : PaddingPreferenceFragment() {
    private var statsSwitch: SwitchPreferenceCompat? = null
    private var statsOverview: Preference? = null
    private var statsFileRow: Preference? = null
    private var learningSwitch: SwitchPreferenceCompat? = null
    private var learnedRow: Preference? = null
    private var clipboardSensitiveAutoDeleteSwitch: SwitchPreferenceCompat? = null
    private var clipboardRow: Preference? = null
    private var syncRow: Preference? = null
    private var crashRow: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addStatsCategory(ctx)
            addEmailCategory(ctx)
            addClipboardCategory(ctx)
            addSyncCategory(ctx)
            addCrashCategory(ctx)
            addNoteCategory(ctx)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshAll()
    }

    private fun PreferenceScreen.addStatsCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_stats_category) {
            statsSwitch = SwitchPreferenceCompat(ctx).apply {
                title = ctx.getString(R.string.slei_stats_collection)
                summary = ctx.getString(R.string.slei_stats_collection_summary)
                setOnPreferenceChangeListener { _, newValue ->
                    val enabled = newValue as Boolean
                    runWrite(scopeOrNull()) { InputStatsManager.setCollectionEnabled(enabled) }
                    true
                }
            }.also { addPreference(it) }
            statsOverview = Preference(ctx).apply {
                title = ctx.getString(R.string.slei_stats_overview)
                isSelectable = false
                isIconSpaceReserved = false
            }.also { addPreference(it) }
            statsFileRow = Preference(ctx).apply {
                title = ctx.getString(R.string.slei_privacy_stats_file)
                isSelectable = false
                isIconSpaceReserved = false
            }.also { addPreference(it) }
            addPreference(R.string.slei_weekly_report, R.string.slei_weekly_report_summary) {
                navigateWithAnim(SettingsRoute.SleiWeeklyReport)
            }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_clear_phrases,
                R.string.slei_privacy_clear_phrases_summary
            ) {
                confirmStatsClear(
                    R.string.slei_privacy_clear_phrases,
                    R.string.slei_privacy_confirm_clear_phrases,
                    InputStatsManager.ClearMode.Phrases
                )
            }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_clear_counters,
                R.string.slei_privacy_clear_counters_summary
            ) {
                confirmStatsClear(
                    R.string.slei_privacy_clear_counters,
                    R.string.slei_privacy_confirm_clear_counters,
                    InputStatsManager.ClearMode.Counters
                )
            }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_clear_all_stats,
                R.string.slei_privacy_clear_all_stats_summary
            ) {
                confirmStatsClear(
                    R.string.slei_privacy_clear_all_stats,
                    R.string.slei_privacy_confirm_clear_all_stats,
                    InputStatsManager.ClearMode.All
                )
            }
        }
    }

    private fun PreferenceScreen.addEmailCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_email_category) {
            learningSwitch = SwitchPreferenceCompat(ctx).apply {
                title = ctx.getString(R.string.slei_email_learning)
                summary = ctx.getString(R.string.slei_email_learning_summary)
                setOnPreferenceChangeListener { _, newValue ->
                    val enabled = newValue as Boolean
                    runWrite(scopeOrNull()) { EmailSuggestionManager.setLearningEnabled(ctx, enabled) }
                    true
                }
            }.also { addPreference(it) }
            learnedRow = Preference(ctx).apply {
                title = ctx.getString(R.string.slei_learned_emails)
                setOnPreferenceClickListener {
                    showLearnedEmails()
                    true
                }
            }.also { addPreference(it) }
        }
    }

    private fun PreferenceScreen.addClipboardCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_clipboard_category) {
            val sensitiveAutoDeletePref = AppPrefs.getInstance().clipboard.clipboardSensitiveAutoDelete
            clipboardSensitiveAutoDeleteSwitch = SwitchPreferenceCompat(ctx).apply {
                title = ctx.getString(R.string.clipboard_sensitive_auto_delete)
                summary = ctx.getString(R.string.clipboard_sensitive_auto_delete_summary)
                isChecked = sensitiveAutoDeletePref.getValue()
                setOnPreferenceChangeListener { _, newValue ->
                    val enabled = newValue as Boolean
                    runWrite(scopeOrNull()) { sensitiveAutoDeletePref.setValue(enabled) }
                    true
                }
            }.also { addPreference(it) }
            clipboardRow = Preference(ctx).apply {
                title = ctx.getString(R.string.slei_privacy_clipboard_history)
                isSelectable = false
                isIconSpaceReserved = false
            }.also { addPreference(it) }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_clipboard_clear_unpinned,
                R.string.slei_privacy_clipboard_clear_unpinned_summary
            ) {
                confirmClipboardClear(skipPinned = true)
            }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_clipboard_clear_all,
                R.string.slei_privacy_clipboard_clear_all_summary
            ) {
                confirmClipboardClear(skipPinned = false)
            }
        }
    }

    private fun PreferenceScreen.addSyncCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_sync_category) {
            syncRow = Preference(ctx).apply {
                title = ctx.getString(R.string.slei_privacy_sync_status)
                isSelectable = false
                isIconSpaceReserved = false
            }.also { addPreference(it) }
            addPreference(R.string.clipboard_sync_settings, R.string.clipboard_sync_settings_summary) {
                startActivity(Intent(ctx, ClipboardSyncSettingsActivity::class.java))
            }
        }
    }

    private fun PreferenceScreen.addCrashCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_crash_category) {
            crashRow = Preference(ctx).apply {
                isSelectable = false
                isIconSpaceReserved = false
            }.also { addPreference(it) }
            addDestructivePreference(
                ctx,
                R.string.slei_privacy_crash_delete,
                R.string.slei_privacy_crash_delete_summary
            ) {
                confirmDeleteCrashReports()
            }
        }
    }

    private fun PreferenceScreen.addNoteCategory(ctx: Context) {
        addCategory(R.string.slei_privacy_note_category) {
            addPreference(Preference(ctx).apply {
                title = ctx.getString(R.string.slei_privacy_note_title)
                summary = ctx.getString(R.string.slei_privacy_note)
                isSelectable = false
                isIconSpaceReserved = false
            })
        }
    }

    private fun PreferenceGroup.addDestructivePreference(
        ctx: Context,
        @StringRes titleRes: Int,
        @StringRes summaryRes: Int,
        onClick: () -> Unit,
    ) {
        addPreference(Preference(ctx).apply {
            setTitle(destructiveText(ctx, ctx.getString(titleRes)))
            setSummary(ctx.getString(summaryRes))
            isIconSpaceReserved = false
            setOnPreferenceClickListener {
                onClick()
                true
            }
        })
    }

    private fun confirmStatsClear(
        @StringRes title: Int,
        @StringRes message: Int,
        mode: InputStatsManager.ClearMode,
    ) {
        val ctx = context ?: return
        val scope = scopeOrNull() ?: return
        showDestructiveConfirm(ctx, title, message) {
            runWrite(scope) {
                InputStatsManager.clear(mode)
                if (mode == InputStatsManager.ClearMode.All) VoiceUsageStore.clear(ctx)
            }
        }
    }

    private fun confirmClipboardClear(skipPinned: Boolean) {
        val ctx = context ?: return
        val scope = scopeOrNull() ?: return
        val title = if (skipPinned) {
            R.string.slei_privacy_clipboard_clear_unpinned
        } else {
            R.string.slei_privacy_clipboard_clear_all
        }
        val message = if (skipPinned) {
            R.string.slei_privacy_confirm_clear_unpinned
        } else {
            R.string.slei_privacy_confirm_clear_clipboard_all
        }
        showDestructiveConfirm(ctx, title, message) {
            scope.launch {
                val removed = withContext(Dispatchers.IO + NonCancellable) { purgeClipboard(ctx, skipPinned) }
                Toast.makeText(
                    ctx,
                    ctx.getString(R.string.slei_privacy_clipboard_cleared, removed),
                    Toast.LENGTH_SHORT
                ).show()
                refreshAll()
            }
        }
    }

    /**
     * Soft-deletes the matching entries, then hard-deletes soft-deleted rows. There is no undo on
     * this page. The keyboard window's own undo snackbar is not consulted.
     */
    private suspend fun purgeClipboard(ctx: Context, skipPinned: Boolean): Int {
        val suppressedContents = ClipboardManager.remoteSuppressionContents(ClipboardCategory.All, skipPinned)
        val removed = ClipboardManager.deleteAll(ClipboardCategory.All, skipPinned)
        if (removed.isNotEmpty()) {
            MainService.suppressRemoteClipboardContents(ctx, suppressedContents)
        }
        ClipboardManager.realDelete()
        return removed.size
    }

    private fun confirmDeleteCrashReports() {
        val ctx = context ?: return
        val scope = scopeOrNull() ?: return
        showDestructiveConfirm(ctx, R.string.slei_privacy_crash_delete, R.string.slei_privacy_confirm_crash_delete) {
            runWrite(scope) { crashReportFiles(ctx).forEach { it.delete() } }
        }
    }

    /** Learned addresses, newest first. Read off the main thread, then shown in a per-row delete dialog. */
    private fun showLearnedEmails() {
        val ctx = context ?: return
        val scope = scopeOrNull() ?: return
        scope.launch {
            val emails = withContext(Dispatchers.IO) { EmailSuggestionManager.storedEmails(ctx) }
            if (emails.isEmpty()) {
                Toast.makeText(ctx, R.string.slei_learned_emails_empty, Toast.LENGTH_SHORT).show()
                return@launch
            }
            buildLearnedEmailDialog(ctx, scope, emails)
        }
    }

    private fun buildLearnedEmailDialog(ctx: Context, scope: CoroutineScope, emails: List<String>) {
        val density = resources.displayMetrics.density
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val horizontal = (20 * density).toInt()
            val vertical = (6 * density).toInt()
            setPadding(horizontal, vertical, horizontal, vertical)
        }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.slei_learned_emails)
            .setView(ScrollView(ctx).apply { addView(content) })
            .setNeutralButton(R.string.slei_learned_emails_clear_all) { _, _ -> confirmClearLearnedEmails(ctx) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        emails.forEach { email ->
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                TextView(ctx).apply {
                    text = email
                    textSize = 17f
                    setPadding(0, (12 * density).toInt(), 0, (12 * density).toInt())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            row.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.slei_learned_email_delete)
                textSize = 15f
                setTextColor(destructiveColor(ctx))
                setPadding((12 * density).toInt(), (12 * density).toInt(), 0, (12 * density).toInt())
                setOnClickListener {
                    scope.launch {
                        withContext(Dispatchers.IO + NonCancellable) {
                            EmailSuggestionManager.forgetEmail(ctx, email)
                        }
                        content.removeView(row)
                        refreshAll()
                        if (content.childCount == 0) dialog.dismiss()
                    }
                }
            })
            content.addView(
                row,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(destructiveColor(ctx))
    }

    private fun confirmClearLearnedEmails(ctx: Context) {
        val scope = scopeOrNull() ?: return
        showDestructiveConfirm(
            ctx,
            R.string.slei_learned_emails_clear_all,
            R.string.slei_learned_emails_clear_confirm
        ) {
            runWrite(scope) { EmailSuggestionManager.clearLearned(ctx) }
        }
    }

    private fun showDestructiveConfirm(
        ctx: Context,
        @StringRes title: Int,
        @StringRes message: Int,
        onConfirm: () -> Unit,
    ) {
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(title) { _, _ -> onConfirm() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(destructiveColor(ctx))
    }

    /**
     * Runs a write off the main thread and refreshes the numbers afterwards. NonCancellable so the
     * write completes even if the page is left while it runs. A null scope (view already gone) is a no-op.
     */
    private fun runWrite(scope: CoroutineScope?, block: suspend () -> Unit) {
        scope?.launch {
            withContext(Dispatchers.IO + NonCancellable) { block() }
            refreshAll()
        }
    }

    /** The view-lifecycle scope, or null once the view is gone. Avoids touching viewLifecycleOwner after onDestroyView. */
    private fun scopeOrNull(): CoroutineScope? =
        if (view != null) viewLifecycleOwner.lifecycleScope else null

    private fun refreshAll() {
        val scope = scopeOrNull() ?: return
        val ctx = context ?: return
        scope.launch {
            val state = withContext(Dispatchers.IO) { loadState(ctx) }
            applyState(ctx, state)
        }
    }

    private suspend fun loadState(ctx: Context): PrivacyState {
        val (characters, phrases) = safely(0L to 0) {
            InputStatsManager.snapshot().let { it.totalCharacters to it.phraseFrequency.size }
        }
        val (clipboardTotal, clipboardPinned) = safely(0 to 0) {
            ClipboardManager.liveEntryCount() to ClipboardManager.pinnedEntryCount()
        }
        return PrivacyState(
            statsEnabled = InputStatsManager.isCollectionEnabled(),
            totalCharacters = characters,
            phraseCount = phrases,
            statsFileBytes = safely(0L) { InputStatsManager.storedFileBytes() },
            learningEnabled = safely(false) { EmailSuggestionManager.isLearningEnabled(ctx) },
            learnedCount = safely(0) { EmailSuggestionManager.storedEmails(ctx).size },
            clipboardTotal = clipboardTotal,
            clipboardPinned = clipboardPinned,
            clipboardSensitiveAutoDeleteEnabled = safely(true) {
                AppPrefs.getInstance().clipboard.clipboardSensitiveAutoDelete.getValue()
            },
            syncOn = safely(false) { MainService.shouldAutoStart(ctx) },
            crashCount = safely(0) { crashReportFiles(ctx).size },
        )
    }

    private fun applyState(ctx: Context, s: PrivacyState) {
        if (view == null) return
        statsSwitch?.isChecked = s.statsEnabled
        statsOverview?.summary = ctx.getString(R.string.slei_privacy_stats_summary, s.totalCharacters, s.phraseCount)
        statsFileRow?.summary = Formatter.formatShortFileSize(ctx, s.statsFileBytes)
        learningSwitch?.isChecked = s.learningEnabled
        clipboardSensitiveAutoDeleteSwitch?.isChecked = s.clipboardSensitiveAutoDeleteEnabled
        learnedRow?.summary = if (s.learnedCount == 0) {
            ctx.getString(R.string.slei_learned_emails_empty)
        } else {
            ctx.getString(R.string.slei_learned_emails_count, s.learnedCount)
        }
        clipboardRow?.summary = ctx.getString(
            R.string.slei_privacy_clipboard_count,
            s.clipboardTotal,
            s.clipboardPinned
        )
        syncRow?.summary = ctx.getString(
            if (s.syncOn) R.string.slei_privacy_sync_on else R.string.slei_privacy_sync_off
        )
        crashRow?.summary = if (s.crashCount == 0) {
            ctx.getString(R.string.slei_crash_none)
        } else {
            ctx.getString(R.string.slei_privacy_crash_count, s.crashCount)
        }
    }

    /**
     * Crash reports live in credential-encrypted filesDir normally, but a crash before the first
     * unlock is written to device-protected storage, so both directories are considered.
     * Mirrors the lookup in SleiDataFragment.
     */
    private fun crashReportFiles(ctx: Context): List<File> {
        val dirs = listOfNotNull(
            File(ctx.filesDir, FcitxApplication.CRASH_REPORT_DIR),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                File(ctx.createDeviceProtectedStorageContext().filesDir, FcitxApplication.CRASH_REPORT_DIR)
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

    private fun destructiveText(ctx: Context, text: String): CharSequence =
        SpannableString(text).apply {
            setSpan(ForegroundColorSpan(destructiveColor(ctx)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

    private fun destructiveColor(ctx: Context): Int {
        val night = (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        // Apple system red, light and dark variants.
        return if (night) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()
    }

    private data class PrivacyState(
        val statsEnabled: Boolean,
        val totalCharacters: Long,
        val phraseCount: Int,
        val statsFileBytes: Long,
        val learningEnabled: Boolean,
        val learnedCount: Int,
        val clipboardTotal: Int,
        val clipboardPinned: Int,
        val clipboardSensitiveAutoDeleteEnabled: Boolean,
        val syncOn: Boolean,
        val crashCount: Int,
    )
}

/**
 * Runs a read that may fail (I/O, uninitialized storage) and falls back to [fallback]. Cancellation
 * is rethrown so structured concurrency still works.
 */
private inline fun <T> safely(fallback: T, block: () -> T): T =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        fallback
    }
