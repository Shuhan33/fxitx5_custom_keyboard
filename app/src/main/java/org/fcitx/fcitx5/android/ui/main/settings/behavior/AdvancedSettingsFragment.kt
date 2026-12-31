/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import android.content.Intent
import fcitx5.slei.ui.section
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.icon.IconThemeListActivity
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.setup
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.utils.addPreference

class AdvancedSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().advanced) {

    // Shown on the page for words and phrases.
    override fun includePreferenceUiKey(key: String) =
        key != AppPrefs.getInstance().advanced.userHistoryWeightPercent.key

    private var allowedPrefixesPreference: Preference? = null

    private fun allowedPrefixesSummaryText(): String {
        return AppPrefs.getInstance().advanced.allowedPluginPrefixes
            .getValue()
            .joinToString(", ")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        childFragmentManager.setFragmentResultListener(
            PrefixListDialogFragment.REQUEST_KEY,
            this
        ) { _, _ ->
            allowedPrefixesPreference?.summary = allowedPrefixesSummaryText()
        }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val ctx = requireContext()

        // Set up click listener for allowed plugin prefixes
        allowedPrefixesPreference =
            screen.findPreference(AppPrefs.getInstance().advanced.allowedPluginPrefixes.key)
        allowedPrefixesPreference?.apply {
            setOnPreferenceClickListener {
                PrefixListDialogFragment().show(childFragmentManager, PrefixListDialogFragment.TAG)
                true
            }
            // Show current prefixes as summary
            summary = allowedPrefixesSummaryText()
        }

        fun page(
            title: Int, summary: Int, route: SettingsRoute
        ) = Preference(ctx).apply {
            setup(ctx.getString(title), ctx.getString(summary)) { navigateWithAnim(route) }
        }
        screen.addCategory(R.string.settings_section_engine) {
            addPreference(page(R.string.global_options, R.string.settings_global_summary, SettingsRoute.GlobalConfig))
            addPreference(page(R.string.addons, R.string.settings_addons_summary, SettingsRoute.AddonList))
            addPreference(R.string.plugins) { navigateWithAnim(SettingsRoute.Plugin) }
        }
        screen.addCategory(R.string.settings_section_customize) {
            addPreference(
                page(
                    R.string.settings_editors, R.string.settings_editors_summary,
                    SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_EDITORS)
                )
            )
            addPreference(R.string.icon_theme) {
                startActivity(Intent(ctx, IconThemeListActivity::class.java))
            }
            addPreference(
                page(
                    R.string.settings_candidates_window, R.string.settings_candidates_window_summary,
                    SettingsRoute.CandidatesWindow
                )
            )
        }
        screen.section(
            R.string.settings_section_compat,
            "keyboard_height_percent_base", "ignore_system_cursor", "ignore_system_window_insets",
            "vivo_keypress_workaround", "disable_animation", "hide_key_config"
        )
        screen.section(
            R.string.settings_section_plugins, "allow_original_plugins", "allowed_plugin_prefixes"
        )
        screen.addCategory(R.string.settings_section_diagnostics) {
            addPreference(
                page(
                    R.string.settings_diagnostics, R.string.slei_performance_detail_summary,
                    SettingsRoute.SleiDiagnostics
                )
            )
            addPreference(page(R.string.developer, R.string.settings_developer_summary, SettingsRoute.Developer))
        }
    }
}
