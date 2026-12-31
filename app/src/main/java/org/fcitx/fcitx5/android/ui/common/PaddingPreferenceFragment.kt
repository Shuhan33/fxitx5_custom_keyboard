/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.common

import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.EditText
import android.widget.LinearLayout
import androidx.annotation.CallSuper
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.preference.Preference
import fcitx5.slei.ui.SettingsCardDecoration
import fcitx5.slei.ui.SettingsHighlight
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.modified.MyPreferenceFragment
import org.fcitx.fcitx5.android.utils.applyNavBarInsetsBottomPadding
import splitties.dimensions.dp

abstract class PaddingPreferenceFragment : MyPreferenceFragment() {

    /** Keeps a text field at the bottom of the page, to feel a change without leaving it. */
    protected open val hasTryField: Boolean get() = false

    private var cards: SettingsCardDecoration? = null

    @CallSuper
    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ) = super.onCreateView(inflater, container, savedInstanceState).apply {
        val ctx = inflater.context
        setBackgroundColor(ctx.getColor(R.color.apple_grouped_bg))
        // slei: rows are drawn as cards with a margin instead of full-width lines.
        val margin = ctx.dp(16)
        val list = listView
        list.updatePadding(left = margin, right = margin, bottom = margin)
        list.clipToPadding = false
        list.scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        list.addItemDecoration(SettingsCardDecoration(ctx).also { cards = it })
        setDivider(null)
        if (hasTryField && this is LinearLayout) addTryField(this)
        else list.applyNavBarInsetsBottomPadding()
    }

    private fun addTryField(root: LinearLayout) {
        val ctx = root.context
        val field = EditText(ctx).apply {
            setHint(R.string.settings_try_hint)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
            setTextColor(ctx.getColor(R.color.apple_label))
            setHintTextColor(ctx.getColor(R.color.apple_secondary_label))
            setBackgroundResource(R.drawable.settings_field_background)
            setPadding(ctx.dp(20), ctx.dp(12), ctx.dp(20), ctx.dp(12))
            minHeight = ctx.dp(52)
        }
        root.addView(field, LinearLayout.LayoutParams(MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(12))
        })
        ViewCompat.setOnApplyWindowInsetsListener(field) { view, insets ->
            val types = WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()
            view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                bottomMargin = insets.getInsets(types).bottom + ctx.dp(12)
            }
            insets
        }
        // Otherwise the page opens with the keyboard already in front of it.
        root.isFocusableInTouchMode = true
    }

    @SuppressLint("RestrictedApi")
    override fun onBindPreferences() {
        super.onBindPreferences()
        SettingsCardDecoration.alignTitles(preferenceScreen ?: return)
        val key = SettingsHighlight.pendingKey ?: return
        val target = findPreference<Preference>(key) ?: return
        SettingsHighlight.pendingKey = null
        scrollToPreference(target)
        cards?.flash(listView, target)
    }

    override fun onDestroyView() {
        cards?.stop()
        cards = null
        super.onDestroyView()
    }
}
