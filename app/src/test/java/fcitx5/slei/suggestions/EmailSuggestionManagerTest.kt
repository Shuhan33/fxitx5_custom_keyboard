/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 slei keyboard contributors
 */
package fcitx5.slei.suggestions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailSuggestionManagerTest {

    @Test
    fun extractionRequiresATerminatorDuringTyping() {
        val address = "shuhan.lei@mail.utoronto.ca"
        assertEquals(emptyList<String>(), EmailSuggestionManager.extractFinishedAddresses(address))
        assertEquals(emptyList<String>(), EmailSuggestionManager.extractFinishedAddresses("$address."))
        assertEquals(
            listOf(address, "slei@marvell.com"),
            EmailSuggestionManager.extractFinishedAddresses("$address, slei@marvell.com)"),
        )
    }

    @Test
    fun extractionAcceptsEachSpecifiedTerminator() {
        val separators = listOf(" ", "\n", ",", ";", "，", "；", "。", ")", ">", "\"", "'")
        val addresses = separators.mapIndexed { index, _ -> "user$index@mail.example.com" }
        val text = addresses.zip(separators).joinToString("") { (email, separator) -> email + separator }
        assertEquals(addresses, EmailSuggestionManager.extractFinishedAddresses(text))
    }

    @Test
    fun finishMayLearnAValidTrailingAddress() {
        assertEquals(
            "shuhan.lei@mail.utoronto.ca",
            EmailSuggestionManager.extractTrailingAddress("typed shuhan.lei@mail.utoronto.ca"),
        )
        assertEquals(null, EmailSuggestionManager.extractTrailingAddress("typed shuhan.lei@mail.utoronto"))
        assertEquals(null, EmailSuggestionManager.extractTrailingAddress("typed shuhan.lei@mail.utouto.ca"))
    }

    @Test
    fun validatesLocalDomainAndTldRules() {
        assertTrue(EmailSuggestionManager.isValidEmail("shuhan.lei@mail.utoronto.ca"))
        assertTrue(EmailSuggestionManager.isValidEmail("slei@marvell.com"))
        // The explicit two-letter ccTLD rule also admits this screenshot entry.
        assertTrue(EmailSuggestionManager.isValidEmail("shuhan.lei@mail.utoronto.cc"))
        assertFalse(EmailSuggestionManager.isValidEmail(".slei@marvell.com"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei..lei@marvell.com"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei@marvell.cscs"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei@-marvell.com"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei@marvell..com"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei@utouto.ca"))
        assertFalse(EmailSuggestionManager.isValidEmail("slei@utoroutoro.com"))
    }

    @Test
    fun cleanupDropsInvalidDoubledAndStrictPrefixEntriesInOrder() {
        val intended = "shuhan.lei@mail.utoronto.ca"
        val screenshotEntries = listOf(
            "shuhan.lei@mail.ut",
            "shuhan.lei@mail.uto",
            "shuhan.lei@mail.utor",
            "shuhan.lei@mail.utoro",
            "shuhan.lei@mail.utoront",
            "shuhan.lei@mail.utoronto",
            "shuhan.lei@mail.utoronto.cscs",
            "shuhan.lei@mail.utouto",
            "shuhan.lei@mail.utoroutoro",
            "shuhan.lei@mail.utoronutoron",
            "shuhan.lei@mail.utorontutoront",
            "shuhan.lei@mail.utorontoutoronto",
        )
        val screenshotCcAddress = "shuhan.lei@mail.utoronto.cc"
        val validOther = "slei@marvell.com"
        assertEquals(
            listOf(intended, screenshotCcAddress, validOther),
            EmailSuggestionManager.cleanupEmails(
                screenshotEntries + listOf(intended, screenshotCcAddress, validOther),
            ),
        )
    }
}