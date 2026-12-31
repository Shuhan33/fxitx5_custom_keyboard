/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.common

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.CallSuper
import androidx.core.view.updatePadding
import fcitx5.slei.ui.SettingsCardDecoration
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.modified.MyPreferenceFragment
import org.fcitx.fcitx5.android.utils.applyNavBarInsetsBottomPadding
import splitties.dimensions.dp

abstract class PaddingPreferenceFragment : MyPreferenceFragment() {

    @CallSuper
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ) = super.onCreateView(inflater, container, savedInstanceState).apply {
        setBackgroundColor(inflater.context.getColor(R.color.apple_grouped_bg))
        listView.applyNavBarInsetsBottomPadding()
        // slei: rows are drawn as cards with a margin instead of full-width lines.
        val margin = inflater.context.dp(16)
        listView.updatePadding(left = margin, right = margin)
        listView.scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        listView.addItemDecoration(SettingsCardDecoration(inflater.context))
        setDivider(null)
    }

    @SuppressLint("RestrictedApi")
    override fun onBindPreferences() {
        super.onBindPreferences()
        SettingsCardDecoration.alignTitles(preferenceScreen ?: return)
    }
}