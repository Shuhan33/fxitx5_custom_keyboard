/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.Serializable
import java.util.Calendar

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
    /** [VoiceService.id]. Calls before 1.6.0 did not note which API they went to. */
    val service: String = VoiceUsage.UNKNOWN_SERVICE,
    /** [VoiceService.name], empty when the user did not choose one. */
    val name: String = "",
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

/** Sums over a group of calls. */
@Serializable
data class VoiceTotals(
    val calls: Long = 0,
    val succeeded: Long = 0,
    val cancelled: Long = 0,
    val audioMs: Long = 0,
    // Speed uses successful calls only: a refused or cancelled request says nothing about it.
    val succeededAudioMs: Long = 0,
    val succeededLatencyMs: Long = 0,
    val characters: Long = 0,
) {
    val failed: Long get() = calls - succeeded - cancelled

    val averageAudioMs: Long? get() = if (calls > 0) audioMs / calls else null

    val averageLatencyMs: Long? get() = if (succeeded > 0) succeededLatencyMs / succeeded else null

    val realtimeFactor: Double?
        get() = if (succeededLatencyMs > 0) succeededAudioMs.toDouble() / succeededLatencyMs else null

    val charactersPerSecond: Double?
        get() = if (succeededLatencyMs > 0) characters * 1000.0 / succeededLatencyMs else null

    /** Share of finished calls that worked. Cancelling is the user's choice, not a failure. */
    val successRate: Double?
        get() = (succeeded + failed).let { if (it > 0) succeeded.toDouble() / it else null }

    operator fun plus(other: VoiceTotals) = VoiceTotals(
        calls = calls + other.calls,
        succeeded = succeeded + other.succeeded,
        cancelled = cancelled + other.cancelled,
        audioMs = audioMs + other.audioMs,
        succeededAudioMs = succeededAudioMs + other.succeededAudioMs,
        succeededLatencyMs = succeededLatencyMs + other.succeededLatencyMs,
        characters = characters + other.characters,
    )

    companion object {
        fun of(call: VoiceCall) = VoiceTotals(
            calls = 1,
            succeeded = if (call.succeeded) 1 else 0,
            cancelled = if (call.outcome == VoiceCall.CANCELLED) 1 else 0,
            audioMs = call.audioMs,
            succeededAudioMs = if (call.succeeded) call.audioMs else 0,
            succeededLatencyMs = if (call.succeeded) call.latencyMs else 0,
            characters = if (call.succeeded) call.characters.toLong() else 0,
        )
    }
}

/** An API as it was called last, so that a deleted one can still be named. */
@Serializable
data class VoiceServiceUsage(
    val provider: String = "",
    val name: String = "",
    val model: String = "",
    val totals: VoiceTotals = VoiceTotals(),
)

/** All calls summed up per API and per day, plus the latest [MAX_RECENT] calls, newest first. */
@Serializable
data class VoiceUsage(
    // Written by 1.5.1 to 1.5.4, which kept one total for all APIs. Only read by [upgraded].
    val calls: Long = 0,
    val succeeded: Long = 0,
    val cancelled: Long = 0,
    val audioMs: Long = 0,
    val succeededAudioMs: Long = 0,
    val succeededLatencyMs: Long = 0,
    val characters: Long = 0,

    val recent: List<VoiceCall> = emptyList(),
    /** By [VoiceService.id], for all time. */
    val services: Map<String, VoiceServiceUsage> = emptyMap(),
    /** Day ("2026-12-31") to API to totals, for the last [MAX_DAYS] days with calls. */
    val daily: Map<String, Map<String, VoiceTotals>> = emptyMap(),
) {
    val totals: VoiceTotals get() = services.values.sum { it.totals }

    fun day(day: String): VoiceTotals = daily[day].orEmpty().values.sum { it }

    /** Totals per API over [days], or for all time when [days] is null. */
    fun perService(days: Collection<String>?): Map<String, VoiceTotals> {
        if (days == null) return services.mapValues { it.value.totals }
        val result = LinkedHashMap<String, VoiceTotals>()
        days.forEach { day ->
            daily[day].orEmpty().forEach { (id, totals) ->
                result[id] = (result[id] ?: VoiceTotals()) + totals
            }
        }
        return result
    }

    operator fun plus(call: VoiceCall): VoiceUsage {
        val added = VoiceTotals.of(call)
        val day = dayOf(call.time)
        val today = daily[day].orEmpty()
        val before = services[call.service]
        return copy(
            recent = (listOf(call) + recent).take(MAX_RECENT),
            services = services + (call.service to VoiceServiceUsage(
                provider = call.provider,
                name = call.name,
                model = call.model,
                totals = (before?.totals ?: VoiceTotals()) + added,
            )),
            daily = (daily + (day to today + (call.service to (today[call.service] ?: VoiceTotals()) + added)))
                .toSortedMap().let { days -> days.toList().takeLast(MAX_DAYS).toMap() },
        )
    }

    /**
     * Moves the single total of older versions to [UNKNOWN_SERVICE]. Their days can only be
     * restored from the calls that are still in [recent].
     */
    fun upgraded(): VoiceUsage {
        if (calls == 0L) return this
        val old = VoiceTotals(
            calls, succeeded, cancelled, audioMs, succeededAudioMs, succeededLatencyMs, characters
        )
        val days = recent.groupBy { dayOf(it.time) }.toSortedMap().mapValues { (_, calls) ->
            mapOf(UNKNOWN_SERVICE to calls.sum { VoiceTotals.of(it) })
        }
        return VoiceUsage(
            recent = recent,
            services = mapOf(UNKNOWN_SERVICE to VoiceServiceUsage(totals = old)),
            daily = days,
        )
    }

    companion object {
        const val MAX_RECENT = 50
        const val MAX_DAYS = 35
        const val UNKNOWN_SERVICE = "unknown"

        fun dayOf(time: Long): String =
            VoiceClock.now(Calendar.getInstance().apply { timeInMillis = time }).day

        /** The last [count] days up to the day of [now], oldest first. */
        fun lastDays(count: Int, now: Long = System.currentTimeMillis()): List<String> =
            (count - 1 downTo 0).map { ago ->
                VoiceClock.now(
                    Calendar.getInstance().apply {
                        timeInMillis = now
                        add(Calendar.DAY_OF_MONTH, -ago)
                    }
                ).day
            }

        private inline fun <T> Iterable<T>.sum(totals: (T) -> VoiceTotals): VoiceTotals =
            fold(VoiceTotals()) { sum, item -> sum + totals(item) }
    }
}
