/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui.perf

import android.content.Context
import android.util.TypedValue
import org.fcitx.fcitx5.android.R
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Colour resources for the reloadLayout stacked bars, in stacking order; the last one is "unattributed". */
internal object PerfPalette {
    val segmentColorRes = intArrayOf(
        R.color.apple_blue,            // prep
        R.color.apple_teal,            // sig
        R.color.apple_green,           // layout
        R.color.apple_orange,          // build
        R.color.apple_purple,          // aux
        R.color.apple_indigo,          // place
        R.color.apple_red,             // rest
        R.color.apple_secondary_label  // unattributed
    )
}

internal fun Context.perfSp(value: Float): Float =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

internal fun Context.perfDp(value: Float): Float = value * resources.displayMetrics.density

internal fun Context.themeColor(attribute: Int): Int {
    val typed = TypedValue()
    theme.resolveAttribute(attribute, typed, true)
    return typed.data
}

private val NICE_STEPS = doubleArrayOf(1.0, 1.2, 1.5, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0)

/** Smallest value of the form k * 10^n (k from [NICE_STEPS]) that is at least [value]. */
internal fun niceCeil(value: Double): Double {
    if (value <= 0.0) return 1.0
    val base = 10.0.pow(floor(log10(value)))
    for (step in NICE_STEPS) {
        if (step * base >= value) return step * base
    }
    return 10.0 * base
}

/** Nearest-rank percentile of an ascending list; [p] in 0..1. */
internal fun percentileOf(sorted: List<Long>, p: Double): Long {
    if (sorted.isEmpty()) return 0L
    val rank = ceil(p * sorted.size).toInt().coerceIn(1, sorted.size)
    return sorted[rank - 1]
}

/** Median of an ascending list; the mean of the two middle values for an even count. */
internal fun medianOf(sorted: List<Long>): Long {
    if (sorted.isEmpty()) return 0L
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
}
