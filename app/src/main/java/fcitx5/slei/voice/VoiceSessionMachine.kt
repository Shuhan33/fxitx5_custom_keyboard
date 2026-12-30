/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

sealed interface VoiceState {
    data object Idle : VoiceState

    /** The space key is held. [listening] turns true once the microphone delivers audio. */
    data class Recording(
        val session: Int,
        val listening: Boolean = false,
        val cancelArmed: Boolean = false,
    ) : VoiceState

    data class Recognizing(val session: Int) : VoiceState
}

sealed interface VoiceEvent {
    data object HoldStarted : VoiceEvent

    /** Finger moved while holding. [aboveKeyDp] is its distance above the top edge of the key. */
    data class HoldMoved(val aboveKeyDp: Float) : VoiceEvent
    data object HoldReleased : VoiceEvent

    /** The touch was taken away by the system, not lifted by the user. */
    data object HoldAborted : VoiceEvent
    data class Listening(val session: Int) : VoiceEvent
    data class TimeLimitReached(val session: Int) : VoiceEvent
    data class Recognized(val session: Int, val text: String) : VoiceEvent
    data class Failed(val session: Int, val error: VoiceError) : VoiceEvent

    /** Editor changed, keyboard hidden, screen off, typing, or the user tapped the status bar. */
    data object Interrupted : VoiceEvent
}

sealed interface VoiceEffect {
    data class Start(val session: Int) : VoiceEffect

    /** Stop recording and send the audio. */
    data class Finish(val session: Int) : VoiceEffect

    /** Stop recording, drop the audio and cancel any request. */
    data class Abort(val session: Int) : VoiceEffect
    data class Commit(val session: Int, val text: String) : VoiceEffect
    data class ShowError(val error: VoiceError) : VoiceEffect
    data object ShowCancelled : VoiceEffect
}

/**
 * Hold-to-talk state machine. Main thread only.
 *
 * Every session has its own number. Results carry the number they belong to, so a late reply from
 * an aborted session can never be committed.
 */
class VoiceSessionMachine {
    var state: VoiceState = VoiceState.Idle
        private set

    private var lastSession = 0

    fun handle(event: VoiceEvent): List<VoiceEffect> {
        val current = state
        return when (event) {
            VoiceEvent.HoldStarted -> {
                // A second hold while the previous one is being recognized is ignored.
                if (current != VoiceState.Idle) return emptyList()
                val session = ++lastSession
                state = VoiceState.Recording(session)
                listOf(VoiceEffect.Start(session))
            }
            is VoiceEvent.HoldMoved -> {
                if (current is VoiceState.Recording) {
                    val threshold = if (current.cancelArmed) DISARM_DP else ARM_DP
                    state = current.copy(cancelArmed = event.aboveKeyDp >= threshold)
                }
                emptyList()
            }
            VoiceEvent.HoldReleased -> if (current is VoiceState.Recording) release(current) else emptyList()
            VoiceEvent.HoldAborted -> if (current is VoiceState.Recording) {
                state = VoiceState.Idle
                listOf(VoiceEffect.Abort(current.session), VoiceEffect.ShowCancelled)
            } else {
                emptyList()
            }
            is VoiceEvent.Listening -> {
                if (current is VoiceState.Recording && current.session == event.session) {
                    state = current.copy(listening = true)
                }
                emptyList()
            }
            is VoiceEvent.TimeLimitReached ->
                if (current is VoiceState.Recording && current.session == event.session) {
                    release(current)
                } else {
                    emptyList()
                }
            is VoiceEvent.Recognized -> {
                if (current !is VoiceState.Recognizing || current.session != event.session) {
                    return emptyList()
                }
                state = VoiceState.Idle
                if (event.text.isBlank()) {
                    listOf(VoiceEffect.ShowError(VoiceError.NoSpeech))
                } else {
                    listOf(VoiceEffect.Commit(event.session, event.text))
                }
            }
            is VoiceEvent.Failed -> {
                if (current.sessionOrNull() != event.session) return emptyList()
                state = VoiceState.Idle
                listOf(VoiceEffect.Abort(event.session), VoiceEffect.ShowError(event.error))
            }
            VoiceEvent.Interrupted -> {
                val session = current.sessionOrNull() ?: return emptyList()
                state = VoiceState.Idle
                listOf(VoiceEffect.Abort(session))
            }
        }
    }

    private fun release(recording: VoiceState.Recording): List<VoiceEffect> =
        if (recording.cancelArmed) {
            state = VoiceState.Idle
            listOf(VoiceEffect.Abort(recording.session), VoiceEffect.ShowCancelled)
        } else {
            state = VoiceState.Recognizing(recording.session)
            listOf(VoiceEffect.Finish(recording.session))
        }

    private fun VoiceState.sessionOrNull(): Int? = when (this) {
        VoiceState.Idle -> null
        is VoiceState.Recording -> session
        is VoiceState.Recognizing -> session
    }

    companion object {
        /** Slide this far above the key to arm cancelling, and back below [DISARM_DP] to undo it. */
        const val ARM_DP = 40f
        const val DISARM_DP = 20f
    }
}
