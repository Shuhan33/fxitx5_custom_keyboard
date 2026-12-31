/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import androidx.annotation.StringRes
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceScreen

/** The row a search result points to. The page that has it scrolls there once and forgets it. */
object SettingsHighlight {
    var pendingKey: String? = null
}

/** Moves the rows with [keys] below a new heading, in the order given. Missing rows are skipped. */
fun PreferenceScreen.section(@StringRes title: Int, vararg keys: String): PreferenceCategory? {
    val rows = keys.mapNotNull { findPreference<Preference>(it) }
    if (rows.isEmpty()) return null
    val category = PreferenceCategory(context).apply {
        setTitle(title)
        isIconSpaceReserved = false
    }
    addPreference(category)
    rows.forEach { row ->
        row.parent?.removePreference(row)
        // The old position would otherwise decide the place inside the category.
        row.order = Preference.DEFAULT_ORDER
        category.addPreference(row)
    }
    return category
}
