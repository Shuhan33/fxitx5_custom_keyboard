/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.voice.VoiceInputAudioCapture
import org.fcitx.fcitx5.android.utils.isDeviceLockedForPrivacy
import java.io.ByteArrayOutputStream

/** What the bar above the keys shows for voice input. */
sealed interface VoiceBarState {
    data object Hidden : VoiceBarState
    data object Preparing : VoiceBarState
    data object Listening : VoiceBarState
    data object ReleaseToCancel : VoiceBarState
    data object Recognizing : VoiceBarState
    data object Cancelled : VoiceBarState
    data class Error(val error: VoiceError) : VoiceBarState
}

/**
 * Runs hold-to-talk for the input method service: microphone, request, and committing the text.
 *
 * Main thread only. The service creates it on the first hold, so it costs nothing until then.
 * The recording stays in memory and is dropped when the session ends.
 */
class CloudVoiceController(
    private val service: FcitxInputMethodService,
    private val render: (VoiceBarState) -> Unit,
    private val renderLevel: (Int) -> Unit,
) {
    private val machine = VoiceSessionMachine()

    private var sessionJob: Job? = null
    private var stopRecording: CompletableDeferred<Unit>? = null

    /** Read together with the APIs at the start of each session. */
    private var language = VoiceLanguage.Auto

    /** Identifies the editor the session was started in. */
    private var editorGeneration = -1
    private var barState: VoiceBarState = VoiceBarState.Hidden
    private var hideJob: Job? = null
    private var screenOffReceiver: BroadcastReceiver? = null

    fun onHoldStarted() = dispatch(VoiceEvent.HoldStarted)

    fun onHoldMoved(aboveKeyDp: Float) {
        if (machine.state is VoiceState.Recording) dispatch(VoiceEvent.HoldMoved(aboveKeyDp))
    }

    fun onHoldEnded(aborted: Boolean) {
        if (machine.state is VoiceState.Recording) {
            dispatch(if (aborted) VoiceEvent.HoldAborted else VoiceEvent.HoldReleased)
        }
    }

    /** Shows why a hold did not start a recording. */
    fun reject(error: VoiceError) {
        if (machine.state == VoiceState.Idle) showBriefly(VoiceBarState.Error(error), ERROR_VISIBLE_MS)
    }

    /** Stops everything without committing, and hides the bar. Safe to call at any time. */
    fun interrupt() {
        if (machine.state != VoiceState.Idle) dispatch(VoiceEvent.Interrupted)
        if (barState != VoiceBarState.Hidden) show(VoiceBarState.Hidden)
    }

    private fun dispatch(event: VoiceEvent) {
        val effects = machine.handle(event)
        showActiveState()
        effects.forEach(::perform)
        if (machine.state == VoiceState.Idle) unregisterScreenOff()
    }

    private fun perform(effect: VoiceEffect) {
        when (effect) {
            is VoiceEffect.Start -> startSession(effect.session)
            is VoiceEffect.Finish -> stopRecording?.complete(Unit)
            is VoiceEffect.Abort -> {
                sessionJob?.cancel()
                sessionJob = null
                stopRecording = null
                show(VoiceBarState.Hidden)
            }
            is VoiceEffect.Commit -> commit(effect.text)
            is VoiceEffect.ShowError -> showBriefly(VoiceBarState.Error(effect.error), ERROR_VISIBLE_MS)
            VoiceEffect.ShowCancelled -> showBriefly(VoiceBarState.Cancelled, CANCELLED_VISIBLE_MS)
        }
    }

    private fun startSession(session: Int) {
        editorGeneration = service.inputSessionGenerationSnapshot
        registerScreenOff()
        val stop = CompletableDeferred<Unit>()
        stopRecording = stop
        sessionJob = service.lifecycleScope.launch {
            val event = try {
                VoiceEvent.Recognized(session, runSession(session, stop))
            } catch (e: CancellationException) {
                throw e
            } catch (e: VoiceAsrException) {
                VoiceEvent.Failed(session, e.error)
            } catch (e: Exception) {
                VoiceEvent.Failed(session, VoiceError.BadResponse)
            }
            dispatch(event)
        }
    }

    private suspend fun runSession(session: Int, stop: CompletableDeferred<Unit>): String {
        val services = withContext(Dispatchers.IO) { loadServices() }
        val pcm = record(session, stop)
        VoiceAudio.problem(pcm)?.let { throw VoiceAsrException(it) }
        val text = VoiceFailover.firstReply(
            services = services,
            onError = { target, error ->
                if (VoiceFailover.blamesService(error)) {
                    withContext(Dispatchers.IO) { VoiceSettings.open(service)?.recordFailure(target.id) }
                }
            },
            call = { target -> recognize(target, pcm) },
        )
        val dropFullStop = withContext(Dispatchers.IO) {
            VoiceSettings.open(service)?.dropTrailingFullStop == true
        }
        return if (dropFullStop) VoiceText.dropTrailingFullStop(text) else text
    }

    /** Sends the recording and notes how long it took. The usage record holds no audio or text. */
    private suspend fun recognize(target: VoiceService, pcm: ByteArray): String {
        val config = target.config(language)
        val sentAt = System.currentTimeMillis()
        val start = SystemClock.elapsedRealtime()
        var outcome = VoiceError.BadResponse.name
        var characters = 0
        try {
            val text = VoiceAsrClient.recognize(config, pcm)
            characters = text.codePointCount(0, text.length)
            outcome = VoiceCall.SUCCEEDED
            return text
        } catch (e: CancellationException) {
            outcome = VoiceCall.CANCELLED
            throw e
        } catch (e: VoiceAsrException) {
            outcome = e.error.name
            throw e
        } finally {
            VoiceUsageStore.record(
                service,
                VoiceCall(
                    time = sentAt,
                    provider = config.provider.id,
                    model = config.model,
                    service = target.id,
                    name = target.name,
                    audioMs = pcm.size * 1000L / VoiceAudio.BYTES_PER_SECOND,
                    latencyMs = SystemClock.elapsedRealtime() - start,
                    characters = characters,
                    outcome = outcome,
                )
            )
        }
    }

    /** The APIs to try, in calling order. Never empty. */
    private fun loadServices(): List<VoiceService> {
        val settings = VoiceSettings.open(service) ?: throw VoiceAsrException(VoiceError.DeviceLocked)
        language = settings.language
        val all = settings.services.filter { it.enabled }
        val complete = all.filter { it.config().problem() == null }
        if (complete.isEmpty()) {
            throw VoiceAsrException(
                all.firstNotNullOfOrNull { it.config().problem() } ?: VoiceError.MissingApiKey
            )
        }
        val allowed = complete.filter { settings.hasConsentFor(it.config().host) }
        if (allowed.isEmpty()) throw VoiceAsrException(VoiceError.NotEnabled)
        val usable = allowed.filter { settings.pauseOf(it.id) == VoicePause.None }
        if (usable.isEmpty()) throw VoiceAsrException(VoiceError.AllPaused)
        if (!VoiceInputAudioCapture.hasPermission(service)) {
            throw VoiceAsrException(VoiceError.NoMicrophonePermission)
        }
        return usable
    }

    private suspend fun record(session: Int, stop: CompletableDeferred<Unit>): ByteArray {
        val buffer = ByteArrayOutputStream()
        val capture = VoiceInputAudioCapture(
            context = service,
            onPcm = { bytes, offset, length, _ ->
                synchronized(buffer) { buffer.write(bytes, offset, length) }
            },
            onLevel = { level -> service.lifecycleScope.launch { onLevel(session, level) } },
            onError = {},
        )
        try {
            // Opening the microphone can block, so it stays off the main thread.
            if (!withContext(Dispatchers.IO) { capture.start() }) {
                throw VoiceAsrException(VoiceError.MicrophoneUnavailable)
            }
            dispatch(VoiceEvent.Listening(session))
            val limit = service.lifecycleScope.launch {
                delay(VoiceAudio.MAX_RECORDING_MS)
                dispatch(VoiceEvent.TimeLimitReached(session))
            }
            try {
                stop.await()
            } finally {
                limit.cancel()
            }
            // The last syllable is often still in the audio pipeline when the finger lifts.
            delay(TAIL_MS)
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { capture.stop() }
        }
        return synchronized(buffer) { buffer.toByteArray() }
    }

    private fun onLevel(session: Int, level: Int) {
        val state = machine.state
        if (state is VoiceState.Recording && state.session == session) renderLevel(level)
    }

    /** Last check before text reaches an editor: it must be the one the user spoke to. */
    private fun commit(text: String) {
        show(VoiceBarState.Hidden)
        if (editorGeneration != service.inputSessionGenerationSnapshot) return
        if (service.isDeviceLockedForPrivacy()) return
        if (service.isVoiceBlockedByEditor()) return
        if (service.hasActiveComposition()) {
            // Committing now would replace the pinyin the user is typing.
            showBriefly(VoiceBarState.Error(VoiceError.Composing), ERROR_VISIBLE_MS)
            return
        }
        service.commitText(text, voice = true)
    }

    private fun showActiveState() {
        when (val state = machine.state) {
            VoiceState.Idle -> Unit
            is VoiceState.Recording -> show(
                when {
                    state.cancelArmed -> VoiceBarState.ReleaseToCancel
                    state.listening -> VoiceBarState.Listening
                    else -> VoiceBarState.Preparing
                }
            )
            is VoiceState.Recognizing -> show(VoiceBarState.Recognizing)
        }
    }

    private fun show(state: VoiceBarState) {
        hideJob?.cancel()
        hideJob = null
        if (barState == state) return
        barState = state
        render(state)
    }

    private fun showBriefly(state: VoiceBarState, durationMs: Long) {
        show(state)
        hideJob = service.lifecycleScope.launch {
            delay(durationMs)
            show(VoiceBarState.Hidden)
        }
    }

    // Some devices keep the editor session open when the screen turns off.
    private fun registerScreenOff() {
        if (screenOffReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = interrupt()
        }
        ContextCompat.registerReceiver(
            service,
            receiver,
            IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenOffReceiver = receiver
    }

    private fun unregisterScreenOff() {
        screenOffReceiver?.let(service::unregisterReceiver)
        screenOffReceiver = null
    }

    companion object {
        private const val TAIL_MS = 150L
        private const val ERROR_VISIBLE_MS = 4_000L
        private const val CANCELLED_VISIBLE_MS = 1_200L
    }
}
