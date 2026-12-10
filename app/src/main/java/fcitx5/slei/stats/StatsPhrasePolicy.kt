/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

/**
 * Pure rules for what the input-stats phrase rankings may store. No Android types, so it runs in
 * plain JVM unit tests.
 *
 * Character, hour and app counters are unaffected by these rules. Only the phrase rankings
 * (overall and weekly) are restricted.
 */
object StatsPhrasePolicy {
    const val MIN_LENGTH = 2
    const val MAX_LENGTH = 40

    /**
     * True when the focused field is one whose content should never feed phrase rankings
     * (numbers, phone numbers, email addresses, URLs, dates, times). Counting still happens.
     */
    fun isStructuredField(
        number: Boolean,
        dialable: Boolean,
        email: Boolean,
        url: Boolean,
        date: Boolean,
        time: Boolean,
    ): Boolean = number || dialable || email || url || date || time

    /**
     * Normalized phrase eligible for the rankings, or null when it must not be stored:
     * - length outside [MIN_LENGTH]..[MAX_LENGTH] after whitespace collapsing;
     * - no letter at all (purely digits, punctuation or whitespace: OTP codes, phone numbers, amounts);
     * - looks like an email address (an '@' with a '.' after it);
     * - looks like a URL ("://" or "www.").
     */
    fun phraseFor(raw: String): String? {
        val phrase = raw.trim().replace(WHITESPACE, " ")
        if (phrase.length !in MIN_LENGTH..MAX_LENGTH) return null
        if (phrase.none(Char::isLetter)) return null
        if (looksLikeEmail(phrase)) return null
        if (looksLikeUrl(phrase)) return null
        return phrase
    }

    private fun looksLikeEmail(phrase: String): Boolean {
        val at = phrase.indexOf('@')
        return at >= 0 && phrase.indexOf('.', startIndex = at + 1) >= 0
    }

    private fun looksLikeUrl(phrase: String): Boolean {
        val lower = phrase.lowercase()
        return lower.contains("://") || lower.contains("www.")
    }

    private val WHITESPACE = Regex("\\s+")
}
