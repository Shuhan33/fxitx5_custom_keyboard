/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceFailoverTest {
    private val today = "2026-12-31"
    private fun at(hour: Int, day: String = today) = VoiceClock(day, hour)
    private fun failedAt(vararg clocks: VoiceClock): VoiceFailureRecord? =
        clocks.fold(null as VoiceFailureRecord?) { record, clock -> VoiceFailureRecord.add(record, clock) }

    @Test
    fun neverPausesWithBothSwitchesOff() {
        val policy = VoicePausePolicy(hourly = false, daily = false)
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9), at(10)), at(10)))
    }

    @Test
    fun hourlyPausesOnlyTheHourWithTheError() {
        val policy = VoicePausePolicy(hourly = true, daily = false)
        assertEquals(VoicePause.None, policy.pauseFor(null, at(9)))
        assertEquals(VoicePause.Hour, policy.pauseFor(failedAt(at(9)), at(9)))
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9)), at(10)))
        assertEquals(VoicePause.Hour, policy.pauseFor(failedAt(at(9), at(10)), at(10)))
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9), at(10)), at(11)))
    }

    @Test
    fun dailyPausesUntilTheNextDay() {
        val policy = VoicePausePolicy(hourly = false, daily = true)
        assertEquals(VoicePause.Day, policy.pauseFor(failedAt(at(9)), at(9)))
        assertEquals(VoicePause.Day, policy.pauseFor(failedAt(at(9)), at(23)))
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9)), at(9, "2027-01-01")))
    }

    @Test
    fun bothPauseTheHourFirstAndTheDayAfterASecondBadHour() {
        val policy = VoicePausePolicy(hourly = true, daily = true)
        // Several errors in one hour still count as one bad hour.
        assertEquals(VoicePause.Hour, policy.pauseFor(failedAt(at(9), at(9)), at(9)))
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9)), at(10)))
        assertEquals(VoicePause.Day, policy.pauseFor(failedAt(at(9), at(10)), at(10)))
        assertEquals(VoicePause.Day, policy.pauseFor(failedAt(at(9), at(10)), at(15)))
        assertEquals(VoicePause.None, policy.pauseFor(failedAt(at(9), at(10)), at(0, "2027-01-01")))
    }

    @Test
    fun aNewDayStartsWithoutOldErrors() {
        val record = failedAt(at(22), at(23), at(0, "2027-01-01"))
        assertEquals(VoiceFailureRecord("2027-01-01", setOf(0)), record)
    }

    @Test
    fun movesOnToTheNextServiceAfterAnError() = runBlocking {
        val called = mutableListOf<String>()
        val failed = mutableListOf<Pair<String, VoiceError>>()
        val text = VoiceFailover.firstReply(listOf("a", "b", "c"), { s, e -> failed += s to e }) {
            called += it
            if (it == "a") throw VoiceAsrException(VoiceError.Unauthorized)
            "text from $it"
        }
        assertEquals("text from b", text)
        assertEquals(listOf("a", "b"), called)
        assertEquals(listOf("a" to VoiceError.Unauthorized), failed)
    }

    @Test
    fun silenceIsAReplyAndDoesNotTryTheNextService() = runBlocking {
        var calls = 0
        val text = VoiceFailover.firstReply(listOf("a", "b"), { _, _ -> }) { calls++; "" }
        assertEquals("", text)
        assertEquals(1, calls)
    }

    @Test
    fun reportsTheLastErrorWhenAllFail() {
        val errors = mapOf("a" to VoiceError.Unauthorized, "b" to VoiceError.RateLimited)
        val failure = assertThrows(VoiceAsrException::class.java) {
            runBlocking {
                VoiceFailover.firstReply(listOf("a", "b"), { _, _ -> }) {
                    throw VoiceAsrException(errors.getValue(it))
                }
            }
        }
        assertEquals(VoiceError.RateLimited, failure.error)
    }

    @Test
    fun connectionTroubleDoesNotCountAgainstTheKey() {
        listOf(VoiceError.Network, VoiceError.Timeout, VoiceError.Tls, VoiceError.ContentFiltered)
            .forEach { assertFalse(it.name, VoiceFailover.blamesService(it)) }
        listOf(VoiceError.Unauthorized, VoiceError.InsufficientBalance, VoiceError.RateLimited, VoiceError.ServerError)
            .forEach { assertTrue(it.name, VoiceFailover.blamesService(it)) }
    }
}
