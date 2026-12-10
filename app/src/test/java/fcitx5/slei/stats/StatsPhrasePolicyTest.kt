/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsPhrasePolicyTest {

    @Test
    fun ordinaryPhrasesAreKept() {
        assertEquals("你好", StatsPhrasePolicy.phraseFor("你好"))
        assertEquals("输入法", StatsPhrasePolicy.phraseFor("输入法"))
        assertEquals("hello", StatsPhrasePolicy.phraseFor("hello"))
        assertEquals("abc123", StatsPhrasePolicy.phraseFor("abc123"))
        assertEquals("3天", StatsPhrasePolicy.phraseFor("3天"))
    }

    @Test
    fun whitespaceIsTrimmedAndCollapsed() {
        assertEquals("我 爱 你", StatsPhrasePolicy.phraseFor("  我   爱\t你 "))
    }

    @Test
    fun singleCharacterAndOverlongPhrasesAreRejected() {
        assertNull(StatsPhrasePolicy.phraseFor("我"))
        assertNull(StatsPhrasePolicy.phraseFor(""))
        assertNull(StatsPhrasePolicy.phraseFor("a".repeat(StatsPhrasePolicy.MAX_LENGTH + 1)))
        assertEquals("a".repeat(StatsPhrasePolicy.MAX_LENGTH),
            StatsPhrasePolicy.phraseFor("a".repeat(StatsPhrasePolicy.MAX_LENGTH)))
    }

    @Test
    fun digitsPunctuationAndWhitespaceOnlyAreRejected() {
        // OTP codes, phone numbers, amounts and separators
        assertNull(StatsPhrasePolicy.phraseFor("123456"))
        assertNull(StatsPhrasePolicy.phraseFor("13800138000"))
        assertNull(StatsPhrasePolicy.phraseFor("3.14"))
        assertNull(StatsPhrasePolicy.phraseFor("-- ,,"))
        assertNull(StatsPhrasePolicy.phraseFor("   "))
    }

    @Test
    fun emailLikePhrasesAreRejected() {
        assertNull(StatsPhrasePolicy.phraseFor("user@example.com"))
        assertNull(StatsPhrasePolicy.phraseFor("me@qq.com"))
        assertNull(StatsPhrasePolicy.phraseFor("a@b.c"))
        // an '@' without a dot after it is not treated as an address
        assertEquals("@你好", StatsPhrasePolicy.phraseFor("@你好"))
    }

    @Test
    fun urlLikePhrasesAreRejected() {
        assertNull(StatsPhrasePolicy.phraseFor("https://example.com"))
        assertNull(StatsPhrasePolicy.phraseFor("HTTP://EXAMPLE.ORG"))
        assertNull(StatsPhrasePolicy.phraseFor("www.example"))
        assertNull(StatsPhrasePolicy.phraseFor("see www.x"))
    }

    @Test
    fun structuredFieldFlagsAreAllClassified() {
        assertTrue(StatsPhrasePolicy.isStructuredField(true, false, false, false, false, false))
        assertTrue(StatsPhrasePolicy.isStructuredField(false, true, false, false, false, false))
        assertTrue(StatsPhrasePolicy.isStructuredField(false, false, true, false, false, false))
        assertTrue(StatsPhrasePolicy.isStructuredField(false, false, false, true, false, false))
        assertTrue(StatsPhrasePolicy.isStructuredField(false, false, false, false, true, false))
        assertTrue(StatsPhrasePolicy.isStructuredField(false, false, false, false, false, true))
    }

    @Test
    fun plainTextFieldIsNotStructured() {
        assertFalse(StatsPhrasePolicy.isStructuredField(false, false, false, false, false, false))
    }
}
