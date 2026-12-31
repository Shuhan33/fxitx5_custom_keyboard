/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceUsageTest {
    private val now = 1_767_000_000_000L
    private val dayMs = 24 * 3600 * 1000L

    private fun call(
        service: String = "a",
        audioMs: Long = 3000,
        latencyMs: Long = 1000,
        characters: Int = 10,
        outcome: String = VoiceCall.SUCCEEDED,
        time: Long = now,
    ) = VoiceCall(time, "custom", "model-$service", audioMs, latencyMs, characters, outcome, service)

    @Test
    fun emptyUsageHasNoAverages() {
        val totals = VoiceUsage().totals
        assertNull(totals.averageAudioMs)
        assertNull(totals.averageLatencyMs)
        assertNull(totals.realtimeFactor)
        assertNull(totals.charactersPerSecond)
        assertNull(totals.successRate)
    }

    @Test
    fun failedAndCancelledCallsCountButDoNotAffectSpeed() {
        val totals = (VoiceUsage() + call() + call(audioMs = 5000, latencyMs = 3000, characters = 30) +
            call(latencyMs = 60_000, characters = 0, outcome = VoiceError.Timeout.name) +
            call(latencyMs = 10, characters = 0, outcome = VoiceCall.CANCELLED)).totals
        assertEquals(4L, totals.calls)
        assertEquals(2L, totals.succeeded)
        assertEquals(1L, totals.failed)
        assertEquals(1L, totals.cancelled)
        assertEquals(3_500L, totals.averageAudioMs)
        assertEquals(2_000L, totals.averageLatencyMs)
        assertEquals(2.0, totals.realtimeFactor!!, 1e-9)
        assertEquals(10.0, totals.charactersPerSecond!!, 1e-9)
        // The cancelled call is left out: two of three finished calls worked.
        assertEquals(2.0 / 3, totals.successRate!!, 1e-9)
    }

    @Test
    fun keepsEachApiApart() {
        val usage = VoiceUsage() + call("a", latencyMs = 1000) + call("b", latencyMs = 500) +
            call("a", latencyMs = 3000)
        assertEquals(setOf("a", "b"), usage.services.keys)
        assertEquals(2_000L, usage.services.getValue("a").totals.averageLatencyMs)
        assertEquals(500L, usage.services.getValue("b").totals.averageLatencyMs)
        assertEquals("model-b", usage.services.getValue("b").model)
        assertEquals(3L, usage.totals.calls)
    }

    @Test
    fun sumsPerDayAndRange() {
        val usage = VoiceUsage() + call("a", time = now - 10 * dayMs) + call("a", time = now - dayMs) +
            call("b", time = now)
        val today = VoiceUsage.lastDays(1, now)
        val week = VoiceUsage.lastDays(7, now)
        assertEquals(1, today.size)
        assertEquals(today.single(), week.last())
        assertEquals(1L, usage.day(today.single()).calls)
        assertEquals(setOf("b"), usage.perService(today).keys)
        assertEquals(mapOf("a" to 1L, "b" to 1L), usage.perService(week).mapValues { it.value.calls })
        assertEquals(mapOf("a" to 2L, "b" to 1L), usage.perService(null).mapValues { it.value.calls })
    }

    @Test
    fun oldDaysAndCallsAreDroppedButTotalsStay() {
        val count = VoiceUsage.MAX_RECENT + 5
        val usage = (1..count).fold(VoiceUsage()) { sum, i -> sum + call(time = now + i * dayMs) }
        assertEquals(count.toLong(), usage.totals.calls)
        assertEquals(VoiceUsage.MAX_RECENT, usage.recent.size)
        assertEquals(now + count * dayMs, usage.recent.first().time)
        assertEquals(VoiceUsage.MAX_DAYS, usage.daily.size)
        assertEquals(VoiceUsage.dayOf(now + count * dayMs), usage.daily.keys.max())
    }

    @Test
    fun keepsTheTotalsOfOlderVersions() {
        val old = """{"calls":60,"succeeded":55,"cancelled":2,"audioMs":300000,
            "succeededAudioMs":280000,"succeededLatencyMs":55000,"characters":900,
            "recent":[{"time":$now,"provider":"mimo","model":"m","audioMs":3000,"latencyMs":900,"characters":7}]}"""
        val usage = Json.decodeFromString(VoiceUsage.serializer(), old).upgraded()
        assertEquals(60L, usage.totals.calls)
        assertEquals(3L, usage.totals.failed)
        assertEquals(1_000L, usage.totals.averageLatencyMs)
        assertEquals(1L, usage.day(VoiceUsage.dayOf(now)).calls)
        assertEquals(1, usage.recent.size)
        // Upgrading twice must not count anything twice.
        assertEquals(usage, usage.upgraded())
        assertEquals(61L, (usage + call()).totals.calls)
    }

    @Test
    fun zeroLatencyHasNoRealtimeFactor() {
        assertNull(call(latencyMs = 0).realtimeFactor)
        assertNull(call(outcome = VoiceCall.CANCELLED).realtimeFactor)
        assertEquals(3.0, call().realtimeFactor!!, 1e-9)
    }

    @Test
    fun survivesSerialization() {
        val usage = VoiceUsage() + call() + call("b", outcome = VoiceError.Network.name)
        val text = Json.encodeToString(VoiceUsage.serializer(), usage)
        assertEquals(usage, Json.decodeFromString(VoiceUsage.serializer(), text))
    }
}
