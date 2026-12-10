package org.fcitx.fcitx5.android.data.clipboard

import android.content.ClipDescription
import android.os.Build

/**
 * Reads the "sensitive" flag that the copying app sets on a clip (password managers, OTP apps).
 * Android 13+ exposes it as ClipDescription.EXTRA_IS_SENSITIVE; earlier releases use the same key as a literal.
 */
object ClipboardSensitivity {

    private val EXTRA_IS_SENSITIVE = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        "android.content.extra.IS_SENSITIVE"
    }

    fun isSensitive(description: ClipDescription?): Boolean {
        if (description == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return description.extras?.getBoolean(EXTRA_IS_SENSITIVE, false) == true
    }
}
