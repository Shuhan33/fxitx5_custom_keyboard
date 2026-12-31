/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.modified

import android.app.Dialog
import fcitx5.slei.ui.SettingsChoiceSheet
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

abstract class MyPreferenceFragment : PreferenceFragmentCompat() {
    private var sheet: Dialog? = null

    private fun showChoices(preference: ListPreference) {
        val values = preference.entryValues ?: return
        sheet?.dismiss()
        sheet = SettingsChoiceSheet.show(
            ctx = requireContext(),
            title = preference.dialogTitle ?: preference.title,
            options = preference.entries?.toList().orEmpty(),
            selected = preference.findIndexOfValue(preference.value),
            onReset = { preference.restore() },
            onSelected = { index ->
                val value = values[index].toString()
                if (preference.callChangeListener(value)) preference.value = value
            },
        )
    }

    override fun onDestroyView() {
        sheet?.dismiss()
        sheet = null
        super.onDestroyView()
    }

    @Suppress("DEPRECATION")
    override fun onDisplayPreferenceDialog(preference: Preference) {
        if (parentFragmentManager.findFragmentByTag(javaClass.name) != null) return
        val f = when (preference) {
            is EditTextPreference -> MyEditTextPreferenceDialogFragment.newInstance(preference.key)
            is ListPreference -> {
                showChoices(preference)
                return
            }
            else -> return super.onDisplayPreferenceDialog(preference)
        }
        f.setTargetFragment(this, 0)
        f.show(parentFragmentManager, javaClass.name)
    }
}