/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import fcitx5.slei.ui.charts.dp
import org.fcitx.fcitx5.android.R

/** Picks one of several options from the bottom of the screen; one tap chooses and closes. */
object SettingsChoiceSheet {
    fun show(
        ctx: Context,
        title: CharSequence?,
        options: List<CharSequence>,
        selected: Int,
        onReset: (() -> Unit)?,
        onSelected: (Int) -> Unit,
    ): BottomSheetDialog {
        val dialog = BottomSheetDialog(ctx, R.style.SettingsBottomSheet)
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.dp(8), ctx.dp(20), ctx.dp(8), ctx.dp(24))
            addView(LinearLayout(ctx).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(16), 0, ctx.dp(8), ctx.dp(8))
                addView(TextView(ctx).apply {
                    text = title
                    textSize = 20f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(ctx.getColor(R.color.apple_label))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (onReset != null) {
                    addView(TextView(ctx).apply {
                        setText(R.string.settings_reset_default)
                        textSize = 14f
                        gravity = Gravity.CENTER
                        minHeight = ctx.dp(44)
                        setPadding(ctx.dp(12), 0, ctx.dp(8), 0)
                        setTextColor(ctx.getColor(R.color.apple_blue))
                        setOnClickListener {
                            onReset()
                            dialog.dismiss()
                        }
                    })
                }
            })
            options.forEachIndexed { index, option ->
                addView(TextView(ctx).apply {
                    val active = index == selected
                    text = option
                    textSize = 16f
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = ctx.dp(52)
                    setPadding(ctx.dp(16), ctx.dp(8), ctx.dp(16), ctx.dp(8))
                    setBackgroundResource(ctx.resolveResource(android.R.attr.selectableItemBackground))
                    isSelected = active
                    setTextColor(ctx.getColor(if (active) R.color.apple_blue else R.color.apple_label))
                    if (active) {
                        typeface = Typeface.DEFAULT_BOLD
                        val check = ctx.getDrawable(R.drawable.ic_baseline_check_24)?.mutate()
                        check?.setTint(ctx.getColor(R.color.apple_blue))
                        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, check, null)
                    }
                    setOnClickListener {
                        onSelected(index)
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        dialog.setContentView(NestedScrollView(ctx).apply { addView(content) })
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
        return dialog
    }

    private fun Context.resolveResource(attribute: Int): Int =
        obtainStyledAttributes(intArrayOf(attribute)).let { array ->
            array.getResourceId(0, 0).also { array.recycle() }
        }
}
