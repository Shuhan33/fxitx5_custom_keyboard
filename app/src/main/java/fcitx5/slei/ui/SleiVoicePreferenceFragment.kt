/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.voice.VoiceAsrClient
import fcitx5.slei.voice.VoiceAsrException
import fcitx5.slei.voice.VoiceAudio
import fcitx5.slei.voice.VoiceProvider
import fcitx5.slei.voice.VoiceService
import fcitx5.slei.voice.VoiceSettings
import fcitx5.slei.voice.VoiceTestResult
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import splitties.dimensions.dp

/** Rows and dialogs shared by the voice input pages. Nothing here is stored by the framework. */
abstract class SleiVoicePreferenceFragment : PaddingPreferenceFragment() {

    /** Shows the stored state again after a dialog changed it. */
    protected abstract fun refresh()

    protected fun PreferenceGroup.row(ctx: Context, @StringRes titleRes: Int, onClick: () -> Unit) =
        Preference(ctx).apply {
            setTitle(titleRes)
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setOnPreferenceClickListener {
                onClick()
                true
            }
        }.also { addPreference(it) }

    protected fun PreferenceGroup.note(ctx: Context, @StringRes titleRes: Int, @StringRes textRes: Int) {
        addPreference(Preference(ctx).apply {
            setTitle(titleRes)
            setSummary(textRes)
            isSelectable = false
            isIconSpaceReserved = false
        })
    }

    protected fun PreferenceGroup.switch(
        ctx: Context,
        @StringRes titleRes: Int,
        @StringRes summaryRes: Int,
        checked: Boolean,
        onChange: (Boolean) -> Unit,
    ) = SwitchPreferenceCompat(ctx).apply {
        setTitle(titleRes)
        setSummary(summaryRes)
        isIconSpaceReserved = false
        isSingleLineTitle = false
        isPersistent = false
        isChecked = checked
        setOnPreferenceChangeListener { _, value ->
            onChange(value as Boolean)
            true
        }
    }.also { addPreference(it) }

    protected fun choose(
        @StringRes title: Int,
        labels: List<String>,
        checked: Int,
        onChosen: (Int) -> Unit,
    ) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                dialog.dismiss()
                onChosen(which)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    protected fun editText(inputTypeFlags: Int) = EditText(requireContext()).apply {
        inputType = InputType.TYPE_CLASS_TEXT or inputTypeFlags
        imeOptions = EditorInfo.IME_ACTION_DONE
        isSingleLine = true
    }

    protected fun editDialog(
        @StringRes title: Int,
        @StringRes help: Int?,
        input: EditText,
        onSave: () -> Unit,
    ): AlertDialog.Builder {
        val ctx = requireContext()
        val container = FrameLayout(ctx).apply {
            setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return AlertDialog.Builder(ctx)
            .setTitle(title)
            .apply { if (help != null) setMessage(help) }
            .setView(container)
            .setPositiveButton(R.string.voice_save) { _, _ ->
                onSave()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
    }

    /**
     * Sends one second of silence, never microphone audio, and stores the outcome with the entry.
     * Returns the error, or null when the API works.
     */
    protected suspend fun test(settings: VoiceSettings, service: VoiceService): VoiceAsrException? {
        val start = SystemClock.elapsedRealtime()
        val failure = try {
            VoiceAsrClient.recognize(
                service.config(settings.language), VoiceAudio.silence(durationMs = 1000)
            )
            null
        } catch (e: VoiceAsrException) {
            e
        }
        val result = VoiceTestResult(
            time = System.currentTimeMillis(),
            latencyMs = SystemClock.elapsedRealtime() - start,
            error = failure?.error?.name,
            httpStatus = failure?.httpStatus,
        )
        // The entry may have been edited or deleted while the test was running.
        if (settings.service(service.id)?.config()?.sameTarget(service.config()) == true) {
            settings.update(service.id) { it.copy(lastTest = result) }
            // It works again, so a pause from an earlier error has no reason to last.
            if (failure == null) settings.clearFailures(service.id)
        }
        return failure
    }

    protected fun toast(@StringRes text: Int) {
        context?.let { Toast.makeText(it, text, Toast.LENGTH_SHORT).show() }
    }

    protected fun titleOf(service: VoiceService): String =
        service.name.ifBlank { getString(service.voiceProvider.labelRes) }

    protected val VoiceProvider.labelRes: Int
        get() = when (this) {
            VoiceProvider.MiMo -> R.string.voice_provider_mimo
            VoiceProvider.OpenAiCompatible -> R.string.voice_provider_openai
            VoiceProvider.Custom -> R.string.voice_provider_custom
        }
}
