/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import fcitx5.slei.voice.VoiceCall
import fcitx5.slei.voice.VoiceError
import fcitx5.slei.voice.VoiceUsage
import fcitx5.slei.voice.VoiceUsageStore
import fcitx5.slei.voice.messageRes
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import java.io.IOException
import java.util.Locale

/** 「语音识别统计」：调用次数、录音时长、延迟和吞吐量，以及最近的每次调用。 */
class SleiVoiceUsageFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        lifecycleScope.launch {
            val ctx = context ?: return@launch
            show(ctx, VoiceUsageStore.snapshot(ctx))
        }
    }

    private fun show(ctx: Context, usage: VoiceUsage) {
        preferenceScreen.removeAll()
        val none = getString(R.string.voice_usage_no_value)
        preferenceScreen.apply {
            addCategory(R.string.voice_usage_totals) {
                value(
                    ctx, R.string.voice_usage_calls, getString(
                        R.string.voice_usage_calls_value,
                        usage.calls, usage.succeeded, usage.failed, usage.cancelled
                    )
                )
                value(ctx, R.string.voice_usage_audio, totalDuration(usage.audioMs))
                value(
                    ctx, R.string.voice_usage_characters,
                    getString(R.string.voice_usage_characters_value, usage.characters)
                )
            }
            addCategory(R.string.voice_usage_averages) {
                value(ctx, R.string.voice_usage_average_audio, usage.averageAudioMs?.let(::seconds) ?: none)
                value(ctx, R.string.voice_usage_latency, usage.averageLatencyMs?.let(::seconds) ?: none)
                val audioRate = usage.realtimeFactor
                val textRate = usage.charactersPerSecond
                value(
                    ctx, R.string.voice_usage_throughput,
                    if (audioRate == null || textRate == null) none
                    else getString(R.string.voice_usage_throughput_value, audioRate, textRate)
                )
            }
            addCategory(R.string.voice_usage_recent) {
                if (usage.recent.isEmpty()) {
                    value(ctx, R.string.voice_usage_empty, null)
                }
                usage.recent.forEach { call -> addPreference(callRow(ctx, call)) }
            }
            addCategory(R.string.voice_category_about) {
                value(ctx, R.string.voice_usage_note_title, getString(R.string.voice_usage_note))
                addPreference(R.string.voice_usage_clear) { confirmClear(ctx) }
            }
        }
    }

    private fun PreferenceGroup.value(ctx: Context, @StringRes titleRes: Int, text: String?) {
        addPreference(Preference(ctx).apply {
            setTitle(titleRes)
            summary = text
            isSelectable = false
            isIconSpaceReserved = false
        })
    }

    private fun callRow(ctx: Context, call: VoiceCall) = Preference(ctx).apply {
        val time = DateUtils.formatDateTime(
            ctx, call.time,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_NUMERIC_DATE
        )
        title = "$time · ${call.model}"
        val factor = call.realtimeFactor
        summary = when {
            factor != null -> getString(
                R.string.voice_usage_call_ok,
                seconds(call.audioMs), seconds(call.latencyMs), factor, call.characters
            )
            else -> getString(
                R.string.voice_usage_call_other,
                seconds(call.audioMs), seconds(call.latencyMs), outcomeText(call)
            )
        }
        isSelectable = false
        isIconSpaceReserved = false
    }

    private fun outcomeText(call: VoiceCall): String = when (call.outcome) {
        VoiceCall.SUCCEEDED -> getString(R.string.voice_usage_succeeded)
        VoiceCall.CANCELLED -> getString(R.string.voice_bar_cancelled)
        else -> VoiceError.entries.firstOrNull { it.name == call.outcome }
            ?.let { getString(it.messageRes) } ?: call.outcome
    }

    private fun confirmClear(ctx: Context) {
        AlertDialog.Builder(ctx)
            .setTitle(R.string.voice_usage_clear)
            .setMessage(R.string.voice_usage_clear_confirm)
            .setPositiveButton(R.string.voice_api_key_clear) { _, _ ->
                lifecycleScope.launch {
                    try {
                        VoiceUsageStore.clear(ctx)
                    } catch (e: IOException) {
                        Toast.makeText(ctx, R.string.voice_usage_clear_failed, Toast.LENGTH_SHORT).show()
                    }
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f 秒", ms / 1000.0)

    private fun totalDuration(ms: Long): String {
        val total = ms / 1000
        val hours = total / 3600
        val minutes = total % 3600 / 60
        return when {
            hours > 0 -> "$hours 小时 $minutes 分 ${total % 60} 秒"
            minutes > 0 -> "$minutes 分 ${total % 60} 秒"
            else -> seconds(ms)
        }
    }
}
