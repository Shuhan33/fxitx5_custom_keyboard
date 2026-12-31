/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.os.Bundle
import android.view.View
import android.view.ViewTreeObserver
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import fcitx5.slei.ui.UncardedPreference
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardGroupFragment
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim

/** 设置首页：键盘状态、搜索，以及按用途分组的入口。 */
class MainFragment : PaddingPreferenceFragment() {

    private class PlainPreference(context: android.content.Context, layout: Int) :
        Preference(context), UncardedPreference {
        init {
            layoutResource = layout
        }
    }

    private var status: Preference? = null

    // The input method picker is a dialog of the system, so closing it does not resume this page.
    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
        if (focused) refreshStatus()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                v.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
            }

            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
            }
        })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val row = status ?: return
        if (!isAdded) return
        val enabled = InputMethodUtil.isEnabled()
        val active = enabled && InputMethodUtil.isSelected()
        row.setIcon(if (active) R.drawable.ic_baseline_check_circle_24 else R.drawable.ic_baseline_keyboard_24)
        row.isSelectable = !active
        when {
            active -> {
                row.setTitle(R.string.settings_status_active)
                row.summary = getString(R.string.settings_status_active_summary, Const.versionName)
            }
            enabled -> {
                row.setTitle(R.string.settings_status_not_selected)
                row.setSummary(R.string.settings_status_not_selected_summary)
            }
            else -> {
                row.setTitle(R.string.settings_status_disabled)
                row.setSummary(R.string.settings_status_disabled_summary)
            }
        }
    }

    private fun PreferenceCategory.page(
        @StringRes title: Int, @StringRes summary: Int, @DrawableRes icon: Int, route: SettingsRoute
    ) {
        addPreference(title, summary, icon) { navigateWithAnim(route) }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            status = PlainPreference(ctx, R.layout.preference_status).apply {
                setOnPreferenceClickListener {
                    if (InputMethodUtil.isEnabled()) InputMethodUtil.showPicker()
                    else InputMethodUtil.startSettingsActivity(ctx)
                    true
                }
            }.also { addPreference(it) }
            addPreference(PlainPreference(ctx, R.layout.preference_search).apply {
                setTitle(R.string.settings_search)
                setOnPreferenceClickListener {
                    navigateWithAnim(SettingsRoute.SettingsSearch)
                    true
                }
            })
            addCategory(R.string.settings_group_input) {
                page(
                    R.string.settings_ime, R.string.settings_ime_summary,
                    R.drawable.ic_baseline_language_24, SettingsRoute.InputMethodList
                )
                page(
                    R.string.settings_words, R.string.settings_words_summary,
                    R.drawable.ic_baseline_library_books_24, SettingsRoute.SleiWords
                )
                page(
                    R.string.voice_title, R.string.settings_voice_summary,
                    R.drawable.ic_baseline_keyboard_voice_24, SettingsRoute.SleiVoice
                )
            }
            addCategory(R.string.settings_group_keyboard) {
                page(
                    R.string.settings_theme, R.string.settings_theme_summary,
                    R.drawable.ic_baseline_palette_24, SettingsRoute.Theme
                )
                page(
                    R.string.keyboard_category_layout, R.string.settings_layout_summary,
                    R.drawable.ic_baseline_tune_24,
                    SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_LAYOUT)
                )
                page(
                    R.string.settings_behavior, R.string.settings_behavior_summary,
                    R.drawable.ic_baseline_keyboard_24,
                    SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR)
                )
                page(
                    R.string.settings_feedback, R.string.settings_feedback_summary,
                    R.drawable.ic_baseline_vibration_24,
                    SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_FEEDBACK)
                )
                page(
                    R.string.keyboard_category_toolbar, R.string.settings_toolbar_summary,
                    R.drawable.ic_baseline_list_alt_24,
                    SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR)
                )
            }
            addCategory(R.string.settings_group_content) {
                page(
                    R.string.clipboard, R.string.settings_clipboard_summary,
                    R.drawable.ic_clipboard, SettingsRoute.Clipboard
                )
                page(
                    R.string.emoji_and_symbols, R.string.settings_symbol_summary,
                    R.drawable.ic_baseline_tag_faces_24, SettingsRoute.Symbol
                )
            }
            addCategory(R.string.settings_group_data) {
                page(
                    R.string.settings_stats, R.string.settings_stats_summary,
                    R.drawable.ic_baseline_bar_chart_24, SettingsRoute.SleiData
                )
                page(
                    R.string.slei_privacy_title, R.string.settings_privacy_summary,
                    R.drawable.ic_baseline_lock_24, SettingsRoute.SleiPrivacy
                )
                page(
                    R.string.settings_backup, R.string.settings_backup_summary,
                    R.drawable.ic_baseline_settings_backup_restore_24, SettingsRoute.SleiBackup
                )
            }
            addCategory(R.string.settings_group_other) {
                page(
                    R.string.advanced, R.string.settings_advanced_summary,
                    R.drawable.ic_baseline_settings_24, SettingsRoute.Advanced
                )
                page(
                    R.string.about, R.string.settings_about_summary,
                    R.drawable.ic_baseline_info_24, SettingsRoute.About
                )
            }
        }
        refreshStatus()
    }
}
