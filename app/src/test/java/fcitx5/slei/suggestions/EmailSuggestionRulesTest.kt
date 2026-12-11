/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.suggestions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailSuggestionRulesTest {

    @Test
    fun extractsOnlyTheAsciiLocalPartRunImmediatelyBeforeTheCursor() {
        assertEquals(
            "lei.shu+han_7%ok-",
            EmailSuggestionRules.localPartTokenBeforeCursor("前文 lei.shu+han_7%ok-"),
        )
        assertEquals("abc", EmailSuggestionRules.localPartTokenBeforeCursor("x@abc"))
        assertEquals(null, EmailSuggestionRules.localPartTokenBeforeCursor("中文 "))
        assertEquals(null, EmailSuggestionRules.localPartTokenBeforeCursor(""))
    }

    @Test
    fun matchesLocalPartCaseInsensitivelyInNewestFirstOrderAndCapsAtThree() {
        val learnedNewestFirst = listOf(
            "lei.newest@hotmail.com",
            "lei_shuhan@163.com",
            "lei.shuhan@hotmail.com",
            "leila@example.com",
            "leila.more@example.net",
            "other@example.com",
        )

        val suggestions = EmailSuggestionRules.localPartSuggestions(
            learnedEmailsNewestFirst = learnedNewestFirst,
            typedToken = "LEI",
            minimumLength = 3,
        )

        assertEquals(
            listOf(
                "lei.newest@hotmail.com",
                "lei_shuhan@163.com",
                "lei.shuhan@hotmail.com",
            ),
            suggestions.map { it.label },
        )
        assertTrue(suggestions.all { it.commitSuffix == it.label && it.replaceLength == 3 })
    }

    @Test
    fun localPartThresholdCanBeOneInEmailFieldsAndThreeElsewhere() {
        val learned = listOf("lei.shuhan@hotmail.com", "lin@example.com")

        assertTrue(
            EmailSuggestionRules.localPartSuggestions(learned, "l", minimumLength = 3).isEmpty(),
        )
        assertEquals(
            listOf("lei.shuhan@hotmail.com", "lin@example.com"),
            EmailSuggestionRules.localPartSuggestions(learned, "l", minimumLength = 1)
                .map { it.label },
        )
    }

    @Test
    fun learnedAddressGateAllowsEnglishOrAnEmailFieldButNeverActiveChineseComposition() {
        assertTrue(EmailSuggestionRules.canOfferLearnedAddresses(false, false, false))
        assertTrue(EmailSuggestionRules.canOfferLearnedAddresses(true, true, false))
        assertFalse(EmailSuggestionRules.canOfferLearnedAddresses(true, false, false))
        assertFalse(EmailSuggestionRules.canOfferLearnedAddresses(false, true, true))
        assertFalse(EmailSuggestionRules.canOfferLearnedAddresses(true, true, true))
    }

    @Test
    fun asciiPeriodDecisionKeepsChineseSentencesAndCompositionChinese() {
        assertFalse(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "中文",
                activeChineseComposition = false,
            ),
        )
        assertFalse(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "lei",
                activeChineseComposition = true,
            ),
        )
        assertFalse(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "中文lei",
                activeChineseComposition = false,
            ),
        )
        assertFalse(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "word ",
                activeChineseComposition = false,
            ),
        )
    }

    @Test
    fun asciiPeriodDecisionAcceptsAddressUrlAndStandaloneAsciiTokens() {
        assertTrue(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = true,
                textBeforeCursor = "中文",
                activeChineseComposition = true,
            ),
        )
        assertTrue(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "lei.shuhan@",
                activeChineseComposition = false,
            ),
        )
        assertTrue(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "https://",
                activeChineseComposition = false,
            ),
        )
        assertTrue(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "www.example",
                activeChineseComposition = false,
            ),
        )
        assertTrue(
            EmailSuggestionRules.shouldUseAsciiPeriod(
                emailOrUrlField = false,
                textBeforeCursor = "lei",
                activeChineseComposition = false,
            ),
        )
    }
}
