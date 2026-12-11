/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.suggestions

/** Pure matching and input-context rules shared by the email suggestion UI and JVM tests. */
internal object EmailSuggestionRules {
    private const val MAX_LOCAL_PART_SUGGESTIONS = 3

    fun localPartTokenBeforeCursor(textBeforeCursor: String): String? {
        var start = textBeforeCursor.length
        while (start > 0 && isLocalPartCharacter(textBeforeCursor[start - 1])) {
            start--
        }
        return textBeforeCursor.substring(start).takeIf { it.isNotEmpty() }
    }

    fun localPartSuggestions(
        learnedEmailsNewestFirst: List<String>,
        typedToken: String,
        minimumLength: Int,
    ): List<EmailSuggestion> {
        if (typedToken.length < minimumLength || typedToken.any { !isLocalPartCharacter(it) }) {
            return emptyList()
        }
        return learnedEmailsNewestFirst.asSequence()
            .mapNotNull { email ->
                val at = email.indexOf('@')
                if (at <= 0) return@mapNotNull null
                val localPart = email.substring(0, at)
                if (!localPart.startsWith(typedToken, ignoreCase = true)) return@mapNotNull null
                EmailSuggestion(email, email, replaceLength = typedToken.length)
            }
            .distinctBy { it.label.lowercase() }
            .take(MAX_LOCAL_PART_SUGGESTIONS)
            .toList()
    }

    fun canOfferLearnedAddresses(
        chineseInputMethod: Boolean,
        emailField: Boolean,
        activeChineseComposition: Boolean,
    ): Boolean = (!chineseInputMethod || emailField) && !activeChineseComposition

    fun shouldUseAsciiPeriod(
        emailOrUrlField: Boolean,
        textBeforeCursor: String,
        activeChineseComposition: Boolean,
    ): Boolean {
        if (emailOrUrlField) return true
        if (activeChineseComposition) return false

        val currentSegment = textBeforeCursor.takeLastWhile { !it.isWhitespace() && !isCjk(it) }
        if (
            '@' in currentSegment ||
            "://" in currentSegment ||
            currentSegment.contains("www.", ignoreCase = true)
        ) {
            return true
        }

        val token = localPartTokenBeforeCursor(textBeforeCursor) ?: return false
        val tokenStart = textBeforeCursor.length - token.length
        val previous = textBeforeCursor.getOrNull(tokenStart - 1)
        return previous == null || (!previous.isWhitespace() && !isCjk(previous))
    }

    private fun isLocalPartCharacter(character: Char): Boolean =
        character in 'A'..'Z' || character in 'a'..'z' || character in '0'..'9' ||
            character == '.' || character == '_' || character == '%' ||
            character == '+' || character == '-'

    private fun isCjk(character: Char): Boolean =
        character in '\u3400'..'\u9FFF' ||
            character in '\uF900'..'\uFAFF' ||
            character in '\u3040'..'\u30FF' ||
            character in '\uAC00'..'\uD7AF'
}
