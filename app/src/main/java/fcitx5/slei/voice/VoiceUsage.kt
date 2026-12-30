/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.Serializable

/**
 * One recognition request. Holds numbers only: never the audio, the recognized text, the address
 * or the API key.
 */
@Serializable
data class VoiceCall(
    /** Wall clock time the request was sent, in epoch milliseconds. */
    val time: Long,
    /** [VoiceProvider.id]. */
    val provider: String,
    val model: String,
    /** Length of the recording. */
    val audioMs: Long,
    /** From sending the request until the reply was read, including the upload. */
    val latencyMs: Long,
    val characters: Int = 0,
    /** [SUCCEEDED], [CANCELLED] or the name of a [VoiceError]. */
    val outcome: String = SUCCEEDED,
) {
    val succeeded: Boolean get() = outcome == SUCCEEDED

    /** Seconds of audio handled per second of waiting; null when it cannot be computed. */
    val realtimeFactor: Double?
        get() = if (succeeded && latencyMs > 0) audioMs.toDouble() / latencyMs else null

    companion object {
        const val SUCCEEDED = "ok"
        const val CANCELLED = "cancelled"
    }
}

/** Totals over all calls, plus the latest [MAX_RECENT] calls, newest first. */
@Serializable
data class VoiceUsage(
    val calls: Long = 0,
    val succeeded: Long = 0,
    val cancelled: Long = 0,
    val audioMs: Long = 0,
    // Speed uses successful calls only: a refused or cancelled request says nothing about it.
    val succeededAudioMs: Long = 0,
    val succeededLatencyMs: Long = 0,
    val characters: Long = 0,
    val recent: List<VoiceCall> = emptyList(),
) {
    val failed: Long get() = calls - succeeded - cancelled

    val averageAudioMs: Long? get() = if (calls > 0) audioMs / calls else null

    val averageLatencyMs: Long? get() = if (succeeded > 0) succeededLatencyMs / succeeded else null

    val realtimeFactor: Double?
        get() = if (succeededLatencyMs > 0) succeededAudioMs.toDouble() / succeededLatencyMs else null

    val charactersPerSecond: Double?
        get() = if (succeededLatencyMs > 0) characters * 1000.0 / succeededLatencyMs else null

    operator fun plus(call: VoiceCall): VoiceUsage = VoiceUsage(
        calls = calls + 1,
        succeeded = succeeded + if (call.succeeded) 1 else 0,
        cancelled = cancelled + if (call.outcome == VoiceCall.CANCELLED) 1 else 0,
        audioMs = audioMs + call.audioMs,
        succeededAudioMs = succeededAudioMs + if (call.succeeded) call.audioMs else 0,
        succeededLatencyMs = succeededLatencyMs + if (call.succeeded) call.latencyMs else 0,
        characters = characters + if (call.succeeded) call.characters else 0,
        recent = (listOf(call) + recent).take(MAX_RECENT),
    )

    companion object {
        const val MAX_RECENT = 50
    }
}
