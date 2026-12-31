/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import androidx.preference.Preference
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.webeditor.ImeWebEditorBridgeServer
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class KeyboardSettingsFragment : PaddingPreferenceFragment() {

    private var editorsPref: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(
                R.string.keyboard_category_layout,
                R.string.settings_layout_summary,
                R.drawable.ic_baseline_tune_24
            ) {
                navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_LAYOUT))
            }
            addPreference(R.string.settings_behavior, R.string.settings_behavior_summary, R.drawable.ic_baseline_keyboard_24) {
                navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR))
            }
            addPreference(R.string.settings_feedback, R.string.settings_feedback_summary, R.drawable.ic_baseline_vibration_24) {
                navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_FEEDBACK))
            }
            addPreference(R.string.keyboard_category_toolbar, R.string.settings_toolbar_summary, R.drawable.ic_baseline_list_alt_24) {
                navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR))
            }
            addPreference(
                R.string.settings_editors,
                R.string.settings_editors_summary,
                R.drawable.ic_baseline_edit_24
            ) {
                navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_EDITORS))
            }
            editorsPref = getPreference(preferenceCount - 1)
        }
    }

    override fun onResume() {
        super.onResume()
        val session = ImeWebEditorBridgeServer.currentSession()
        val pref = editorsPref
        pref?.summary = if (session != null) {
            getString(R.string.web_editor_bridge_running_indicator)
        } else getString(R.string.settings_editors_summary)
    }
}
