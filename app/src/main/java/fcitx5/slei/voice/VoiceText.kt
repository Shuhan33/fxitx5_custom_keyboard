/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

/** Optional clean-up of recognized text before it is typed. */
object VoiceText {
    private const val FULL_STOPS = "。．｡."

    /**
     * Removes the full stop that recognition services add to the end of a sentence. Other
     * punctuation, stops inside the text, and an ellipsis written as several stops are kept.
     */
    fun dropTrailingFullStop(text: String): String {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty() || trimmed.last() !in FULL_STOPS) return text
        val rest = trimmed.dropLast(1)
        if (rest.isNotEmpty() && rest.last() in FULL_STOPS) return text
        return rest.trimEnd()
    }
}
