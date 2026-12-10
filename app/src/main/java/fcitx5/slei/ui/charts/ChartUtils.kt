/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.charts

import android.content.Context
import android.util.TypedValue

internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

internal fun Context.dp(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.sp(value: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_SP,
    value,
    resources.displayMetrics
)

internal fun Context.resolveColor(attribute: Int): Int {
    val typed = TypedValue()
    theme.resolveAttribute(attribute, typed, true)
    return typed.data
}
