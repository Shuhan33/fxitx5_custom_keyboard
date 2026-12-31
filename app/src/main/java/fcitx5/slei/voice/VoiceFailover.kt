/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale

/** Local date and hour. Pauses end when the clock reaches the next hour or day. */
data class VoiceClock(val day: String, val hour: Int) {
    companion object {
        fun now(calendar: Calendar = Calendar.getInstance()) = VoiceClock(
            day = String.format(
                Locale.ROOT, "%04d-%02d-%02d",
                calendar.get(Calendar.YEAR),
                calendar.get(Calendar.MONTH) + 1,
                calendar.get(Calendar.DAY_OF_MONTH),
            ),
            hour = calendar.get(Calendar.HOUR_OF_DAY),
        )
    }
}

/** The hours of [day] in which an API returned an error. */
@Serializable
data class VoiceFailureRecord(val day: String, val hours: Set<Int>) {
    companion object {
        fun add(record: VoiceFailureRecord?, clock: VoiceClock) = VoiceFailureRecord(
            day = clock.day,
            hours = record?.takeIf { it.day == clock.day }?.hours.orEmpty() + clock.hour,
        )
    }
}

enum class VoicePause { None, Hour, Day }

/**
 * Whether an API that failed is skipped for a while. With both switches off it never is.
 *
 * With both on, the first bad hour pauses it for that hour, and a second bad hour on the same day
 * pauses it for the rest of the day.
 */
data class VoicePausePolicy(val hourly: Boolean, val daily: Boolean) {
    val active: Boolean get() = hourly || daily

    fun pauseFor(record: VoiceFailureRecord?, clock: VoiceClock): VoicePause {
        if (record == null || record.day != clock.day || record.hours.isEmpty()) return VoicePause.None
        val badHoursPerDay = if (hourly) 2 else 1
        return when {
            daily && record.hours.size >= badHoursPerDay -> VoicePause.Day
            hourly && clock.hour in record.hours -> VoicePause.Hour
            else -> VoicePause.None
        }
    }
}

object VoiceFailover {
    /**
     * Tries [services] in order and returns the first reply, which may be empty text. Any error
     * moves on to the next one; when all fail, the last error is thrown.
     */
    suspend fun <S> firstReply(
        services: List<S>,
        onError: suspend (S, VoiceError) -> Unit,
        call: suspend (S) -> String,
    ): String {
        var last: VoiceAsrException? = null
        for (service in services) {
            try {
                return call(service)
            } catch (e: VoiceAsrException) {
                last = e
                onError(service, e.error)
            }
        }
        throw last ?: VoiceAsrException(VoiceError.NotEnabled)
    }

    /**
     * True for errors the API itself returned. A phone without network, a slow connection or a
     * refused recording says nothing about the key, so those never pause it.
     */
    fun blamesService(error: VoiceError): Boolean = when (error) {
        VoiceError.InvalidEndpoint,
        VoiceError.Unauthorized,
        VoiceError.InsufficientBalance,
        VoiceError.Forbidden,
        VoiceError.NotFound,
        VoiceError.RateLimited,
        VoiceError.BadRequest,
        VoiceError.ServerError,
        VoiceError.BadResponse -> true
        else -> false
    }
}
