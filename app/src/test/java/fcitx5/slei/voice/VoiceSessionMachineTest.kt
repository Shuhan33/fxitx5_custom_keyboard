/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSessionMachineTest {

    private val machine = VoiceSessionMachine()
    private val nothing = emptyList<VoiceEffect>()

    private fun hold(): Int {
        val start = machine.handle(VoiceEvent.HoldStarted).single() as VoiceEffect.Start
        return start.session
    }

    private fun holdAndRelease(): Int = hold().also {
        machine.handle(VoiceEvent.Listening(it))
        machine.handle(VoiceEvent.HoldReleased)
    }

    @Test
    fun holdSpeakReleaseCommitsTheText() {
        val session = hold()
        machine.handle(VoiceEvent.Listening(session))
        assertEquals(VoiceState.Recording(session, listening = true), machine.state)
        assertEquals(listOf(VoiceEffect.Finish(session)), machine.handle(VoiceEvent.HoldReleased))
        assertEquals(VoiceState.Recognizing(session), machine.state)
        assertEquals(
            listOf(VoiceEffect.Commit(session, "你好")),
            machine.handle(VoiceEvent.Recognized(session, "你好"))
        )
        assertEquals(VoiceState.Idle, machine.state)
    }

    @Test
    fun slidingUpCancelsWithoutSendingAudio() {
        val session = hold()
        machine.handle(VoiceEvent.HoldMoved(VoiceSessionMachine.ARM_DP))
        assertEquals(
            listOf(VoiceEffect.Abort(session), VoiceEffect.ShowCancelled),
            machine.handle(VoiceEvent.HoldReleased)
        )
        assertEquals(VoiceState.Idle, machine.state)
    }

    @Test
    fun slidingBackDownResumesAndTheThresholdDoesNotFlicker() {
        hold()
        fun armed() = (machine.state as VoiceState.Recording).cancelArmed
        machine.handle(VoiceEvent.HoldMoved(30f))
        assertFalse(armed())
        machine.handle(VoiceEvent.HoldMoved(45f))
        assertTrue(armed())
        machine.handle(VoiceEvent.HoldMoved(30f))
        assertTrue(armed())
        machine.handle(VoiceEvent.HoldMoved(10f))
        assertFalse(armed())
    }

    @Test
    fun aTouchTakenAwayBySystemCancels() {
        val session = hold()
        assertEquals(
            listOf(VoiceEffect.Abort(session), VoiceEffect.ShowCancelled),
            machine.handle(VoiceEvent.HoldAborted)
        )
    }

    @Test
    fun lateResultOfAnInterruptedSessionIsDropped() {
        val session = holdAndRelease()
        assertEquals(listOf(VoiceEffect.Abort(session)), machine.handle(VoiceEvent.Interrupted))
        assertEquals(nothing, machine.handle(VoiceEvent.Recognized(session, "旧内容")))
        assertEquals(VoiceState.Idle, machine.state)
    }

    @Test
    fun resultOfAnOlderSessionCannotReachANewerOne() {
        val old = holdAndRelease()
        machine.handle(VoiceEvent.Interrupted)
        val new = holdAndRelease()
        assertEquals(nothing, machine.handle(VoiceEvent.Recognized(old, "旧内容")))
        assertEquals(nothing, machine.handle(VoiceEvent.Failed(old, VoiceError.Network)))
        assertEquals(VoiceState.Recognizing(new), machine.state)
    }

    @Test
    fun aResultBeforeReleaseIsIgnored() {
        val session = hold()
        assertEquals(nothing, machine.handle(VoiceEvent.Recognized(session, "x")))
        assertTrue(machine.state is VoiceState.Recording)
    }

    @Test
    fun holdingAgainWhileRecognizingKeepsTheFirstSession() {
        val session = holdAndRelease()
        assertEquals(nothing, machine.handle(VoiceEvent.HoldStarted))
        assertEquals(nothing, machine.handle(VoiceEvent.HoldReleased))
        assertEquals(VoiceState.Recognizing(session), machine.state)
    }

    @Test
    fun theTimeLimitSendsWhatWasRecordedUnlessCancelIsArmed() {
        val first = hold()
        assertEquals(
            listOf(VoiceEffect.Finish(first)),
            machine.handle(VoiceEvent.TimeLimitReached(first))
        )
        assertEquals(nothing, machine.handle(VoiceEvent.HoldReleased))
        machine.handle(VoiceEvent.Interrupted)

        val second = hold()
        machine.handle(VoiceEvent.HoldMoved(100f))
        assertEquals(
            listOf(VoiceEffect.Abort(second), VoiceEffect.ShowCancelled),
            machine.handle(VoiceEvent.TimeLimitReached(second))
        )
    }

    @Test
    fun failuresEndTheSessionInAnyPhase() {
        val recording = hold()
        assertEquals(
            listOf(
                VoiceEffect.Abort(recording),
                VoiceEffect.ShowError(VoiceError.MicrophoneUnavailable)
            ),
            machine.handle(VoiceEvent.Failed(recording, VoiceError.MicrophoneUnavailable))
        )
        val recognizing = holdAndRelease()
        machine.handle(VoiceEvent.Failed(recognizing, VoiceError.Timeout))
        assertEquals(VoiceState.Idle, machine.state)
    }

    @Test
    fun blankTextIsReportedInsteadOfCommitted() {
        val session = holdAndRelease()
        assertEquals(
            listOf(VoiceEffect.ShowError(VoiceError.NoSpeech)),
            machine.handle(VoiceEvent.Recognized(session, "  "))
        )
    }

    @Test
    fun strayEventsWhileIdleDoNothing() {
        listOf(
            VoiceEvent.HoldReleased,
            VoiceEvent.HoldAborted,
            VoiceEvent.HoldMoved(100f),
            VoiceEvent.Interrupted,
        ).forEach { assertEquals(nothing, machine.handle(it)) }
        assertEquals(VoiceState.Idle, machine.state)
    }
}
