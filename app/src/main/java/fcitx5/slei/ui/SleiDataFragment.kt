/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.stats.InputStatsManager
import fcitx5.slei.voice.VoiceUsageStore
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SleiDataFragment : PaddingPreferenceFragment() {
    private var overviewPreference: Preference? = null
    private var topPhrasesPreference: Preference? = null
    private var voiceUsagePreference: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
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
                addPreference(R.string.slei_stats_clear) { showClearDialog() }
            }
        }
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
                .take(5)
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
                    setOnClickListener {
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
                    }
                }, ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            dialog.show()
        }
    }

    private fun today() = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date())
}
