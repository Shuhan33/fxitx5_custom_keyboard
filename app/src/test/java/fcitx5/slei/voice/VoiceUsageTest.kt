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

    private fun call(
        audioMs: Long = 3000,
        latencyMs: Long = 1000,
        characters: Int = 10,
        outcome: String = VoiceCall.SUCCEEDED,
        time: Long = 1,
    ) = VoiceCall(time, "custom", "asr", audioMs, latencyMs, characters, outcome)

    @Test
    fun emptyUsageHasNoAverages() {
        val usage = VoiceUsage()
        assertNull(usage.averageAudioMs)
        assertNull(usage.averageLatencyMs)
        assertNull(usage.realtimeFactor)
        assertNull(usage.charactersPerSecond)
    }

    @Test
    fun failedAndCancelledCallsCountButDoNotAffectSpeed() {
        val usage = VoiceUsage() + call() + call(audioMs = 5000, latencyMs = 3000, characters = 30) +
            call(latencyMs = 60_000, characters = 0, outcome = VoiceError.Timeout.name) +
            call(latencyMs = 10, characters = 0, outcome = VoiceCall.CANCELLED)
        assertEquals(4L, usage.calls)
        assertEquals(2L, usage.succeeded)
        assertEquals(1L, usage.failed)
        assertEquals(1L, usage.cancelled)
        assertEquals(14_000L, usage.audioMs)
        assertEquals(3_500L, usage.averageAudioMs)
        assertEquals(2_000L, usage.averageLatencyMs)
        assertEquals(2.0, usage.realtimeFactor!!, 1e-9)
        assertEquals(10.0, usage.charactersPerSecond!!, 1e-9)
    }

    @Test
    fun keepsOnlyTheLatestCallsButAllTotals() {
        val count = VoiceUsage.MAX_RECENT + 5
        val usage = (1..count).fold(VoiceUsage()) { sum, i -> sum + call(time = i.toLong()) }
        assertEquals(count.toLong(), usage.calls)
        assertEquals(VoiceUsage.MAX_RECENT, usage.recent.size)
        assertEquals(count.toLong(), usage.recent.first().time)
    }

    @Test
    fun zeroLatencyHasNoRealtimeFactor() {
        assertNull(call(latencyMs = 0).realtimeFactor)
        assertNull(call(outcome = VoiceCall.CANCELLED).realtimeFactor)
        assertEquals(3.0, call().realtimeFactor!!, 1e-9)
    }

    @Test
    fun survivesSerialization() {
        val usage = VoiceUsage() + call() + call(outcome = VoiceError.Network.name)
        val text = Json.encodeToString(VoiceUsage.serializer(), usage)
        assertEquals(usage, Json.decodeFromString(VoiceUsage.serializer(), text))
    }
}
