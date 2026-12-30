/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.keyboard
import androidx.lifecycle.lifecycleScope
import fcitx5.slei.privacy.DeviceLockGate
import fcitx5.slei.voice.VoiceError
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeyState
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dialog.AddMoreInputMethodsPrompt
import org.fcitx.fcitx5.android.input.dialog.InputMethodPickerDialog
import org.fcitx.fcitx5.android.input.japanese.JapaneseInputComponent
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Reset
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Selection
import org.fcitx.fcitx5.android.input.keyboard.CommonKeyActionListener.BackspaceSwipeState.Stopped
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.CommitAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.DeleteSelectionAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.DirectCommitAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.FcitxKeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.LangSwitchAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.JapaneseSpaceSwipeAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.MoveSelectionAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.PickerSwitchAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.QuickPhraseAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.ShowInputMethodPickerAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.SpaceLongPressAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.SymAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.UnicodeAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.VoiceInputHoldEnd
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.VoiceInputHoldMove
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.voice.VoiceInputProviderManager
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.InputMethodUtil
import org.fcitx.fcitx5.android.utils.switchToNextIME
import org.mechdancer.dependency.Dependent
import org.mechdancer.dependency.UniqueComponent
import org.mechdancer.dependency.manager.ManagedHandler
import org.mechdancer.dependency.manager.managedHandler
import org.mechdancer.dependency.manager.must

class CommonKeyActionListener :
    UniqueComponent<CommonKeyActionListener>(), Dependent, ManagedHandler by managedHandler() {

    enum class BackspaceSwipeState {
        Stopped, Selection, Reset
    }

    private val context by manager.context()
    private val fcitx by manager.fcitx()
    private val service by manager.inputMethodService()
    private val preeditState: PreeditEmptyStateComponent by manager.must()
    private val horizontalCandidate: HorizontalCandidateComponent by manager.must()
    private val windowManager: InputWindowManager by manager.must()
    private val japaneseInput: JapaneseInputComponent by manager.must()

    private var lastPickerType by AppPrefs.getInstance().internal.lastPickerType

    private val kbdPrefs = AppPrefs.getInstance().keyboard

    private val spaceKeyLongPressBehavior by kbdPrefs.spaceKeyLongPressBehavior
    private val langSwitchKeyBehavior by kbdPrefs.langSwitchKeyBehavior
    private val preferredVoiceInput by kbdPrefs.preferredVoiceInput

    private var backspaceSwipeState = Stopped

    private var voiceHoldActive = false
    private var backspaceHoldJob: Job? = null

    /**
     * Symbol picker selections should share the swipe-symbol behavior during an active Chinese
     * composition, while preserving normal commit behavior in all other states.
     */
    fun shouldUseComposeLiteralForPickerSymbol(symbolPicker: Boolean): Boolean =
        shouldComposePickerSymbol(
            symbolPicker = symbolPicker,
            chineseInputMethod = fcitx.runImmediately {
                inputMethodEntryCached.languageCode.startsWith("zh")
            },
            preeditActive = !preeditState.isEmpty,
            japaneseModeActive = japaneseInput.isActive
        )

    // there should be a new fcitx API for this
    private suspend fun FcitxAPI.commitAndReset(includePredictionCandidates: Boolean = true) {
        if (inputMethodEntryCached.languageCode.startsWith("zh")) {
            // Chinese: select 1st candidate if available
            // Check for candidates in prediction mode (preedit empty but candidates available)
            val hasCandidates = includePredictionCandidates &&
                horizontalCandidate.adapter.itemCount > 0
            if (clientPreeditCached.isNotEmpty() || inputPanelCached.preedit.isNotEmpty() || hasCandidates) {
                // preedit not empty or prediction candidates available, select the first candidate
                select(0)
            }
        } else {
            // Other languages: commit preedit as-is
            service.finishComposing()
        }
        reset()
    }

    private fun showInputMethodPicker() {
        fcitx.launchOnReady {
            service.lifecycleScope.launch {
                service.showDialog(InputMethodPickerDialog.build(it, service, context))
            }
        }
    }

    /** Typing during a voice session means the user moved on, so the session is dropped. */
    internal fun interruptCloudVoiceOnTyping(action: KeyAction) {
        when (action) {
            is SpaceLongPressAction, is VoiceInputHoldEnd, is VoiceInputHoldMove -> {}
            else -> service.interruptCloudVoice()
        }
    }

    private fun startCloudVoice() {
        val voice = service.cloudVoice
        when {
            service.isVoiceBlockedByEditor() -> voice.reject(VoiceError.SensitiveField)
            DeviceLockGate.locked -> voice.reject(VoiceError.DeviceLocked)
            // The composition stays exactly as it is: neither committed nor cleared.
            !preeditState.isEmpty || service.hasActiveComposition() ->
                voice.reject(VoiceError.Composing)
            else -> {
                if (!horizontalCandidate.dismissLocalSuggestions() &&
                    horizontalCandidate.adapter.itemCount > 0
                ) {
                    // Only predictions are left here. They would be stale after the dictation.
                    service.postFcitxJob { reset() }
                }
                voice.onHoldStarted()
            }
        }
    }

    private fun switchToVoiceInput(): Boolean {
        val isPasswordField = service.currentInputEditorInfo?.let {
            CapabilityFlags.fromEditorInfo(it).has(CapabilityFlag.Password)
        } ?: false
        if (isPasswordField) return false
        if (VoiceInputProviderManager.isProviderId(preferredVoiceInput)) {
            return VoiceInputProviderManager.toggle(
                service = service,
                id = preferredVoiceInput,
                onReady = {
                    VoiceInputProviderManager.voiceReadyCallback?.invoke()
                },
                onPartialResult = {},
                onError = { msg ->
                    VoiceInputProviderManager.voiceErrorCallback?.invoke(msg)
                },
                onLevel = { rms ->
                    VoiceInputProviderManager.voiceLevelCallback?.invoke(rms)
                },
                onFinished = {
                    VoiceInputProviderManager.voiceFinishedCallback?.invoke()
                },
                onStatus = { status ->
                    VoiceInputProviderManager.voiceStatusCallback?.invoke(status)
                },
            )
        }
        val (id, subtype) = InputMethodUtil.findVoiceSubtype(preferredVoiceInput) ?: return false
        InputMethodUtil.switchInputMethod(service, id, subtype)
        return true
    }

    val listener by lazy {
        KeyActionListener { action, _ ->
            interruptCloudVoiceOnTyping(action)
            when (action) {
                is FcitxKeyAction -> service.postFcitxJob {
                    sendKey(action.act, action.states.states, action.code, action.up)
                }
                is SymAction -> {
                    // Prediction candidates have no preedit. Fcitx consumes Backspace to dismiss
                    // that list, which previously meant the editor never received the deletion.
                    // Capture the state before dispatch: normal composition Backspace must remain
                    // owned by Fcitx, while prediction Backspace dismisses suggestions and deletes
                    // one character from the editor in the same user action.
                    val deleteAfterDismissingPrediction =
                        action.sym.sym == FcitxKeyMapping.FcitxKey_BackSpace &&
                            preeditState.isEmpty &&
                            !horizontalCandidate.hasLocalSuggestions() &&
                            horizontalCandidate.adapter.itemCount > 0
                    service.postFcitxJob {
                        sendKey(action.sym, action.states)
                        if (deleteAfterDismissingPrediction) {
                            service.lifecycleScope.launch { service.handleBackspaceDirectly() }
                        }
                    }
                }
                is CommitAction -> {
                    val composing =
                        !preeditState.isEmpty || horizontalCandidate.adapter.itemCount > 0
                    if (!composing) {
                        service.lifecycleScope.launch { service.commitText(action.text) }
                    } else {
                        service.postFcitxJob {
                            commitAndReset()
                            service.lifecycleScope.launch { service.commitText(action.text) }
                        }
                    }
                }
                is DirectCommitAction -> service.postFcitxJob {
                    // Literal uppercase input in Chinese may follow either an active
                    // composition or a post-commit prediction list. Commit real preedit,
                    // but never accept a prediction merely because a letter was pressed.
                    commitAndReset(includePredictionCandidates = false)
                    service.lifecycleScope.launch { service.commitText(action.text) }
                }
                is KeyAction.ComposeLiteralAction -> {
                    val codePoints = action.text.codePoints().toArray()
                    service.postFcitxJob {
                        // The dedicated native event is handled by the active engine. This avoids
                        // guessing the language from asynchronously updated UI/IME metadata and
                        // cannot be mistaken for a numeric candidate-selection shortcut.
                        for (codePoint in codePoints) {
                            sendComposeLiteral(codePoint)
                        }
                    }
                }
                is QuickPhraseAction -> service.postFcitxJob {
                    commitAndReset()
                    triggerQuickPhrase()
                }
                is UnicodeAction -> service.postFcitxJob {
                    commitAndReset()
                    triggerUnicode()
                }
                is KeyAction.ToggleEnglishSpellAction -> {
                    org.fcitx.fcitx5.android.data.pinyin.EnglishSpellSettings.toggle()
                }
                is KeyAction.ClearPreeditAction -> {
                    if (!preeditState.isEmpty || horizontalCandidate.adapter.itemCount > 0) {
                        service.postFcitxJob { reset() }
                    }
                }
                is KeyAction.BackspaceHoldStartAction -> {
                    backspaceHoldJob?.cancel()
                    val composing =
                        !preeditState.isEmpty || horizontalCandidate.adapter.itemCount > 0
                    if (composing) {
                        service.postFcitxJob { reset() }
                    } else {
                        backspaceHoldJob = service.lifecycleScope.launch {
                            while (isActive) {
                                service.handleBackspaceDirectly()
                                delay(50L)
                            }
                        }
                    }
                }
                is KeyAction.BackspaceHoldEndAction -> {
                    cancelOngoingActions()
                }
                is LangSwitchAction -> {
                    when (languageKeyRoute(japaneseInput.isActive)) {
                        LanguageKeyRoute.ReturnToPreviousInputMethod ->
                            japaneseInput.leaveToAnchorInputMethod()
                        LanguageKeyRoute.EnumerateInputMethods -> when (langSwitchKeyBehavior) {
                            LangSwitchBehavior.Enumerate -> service.postFcitxJob {
                                    if (enabledIme().size < 2) {
                                        service.lifecycleScope.launch {
                                            service.showDialog(AddMoreInputMethodsPrompt.build(context))
                                        }
                                    } else {
                                        enumerateIme()
                                    }
                            }
                            LangSwitchBehavior.ToggleActivate -> {
                                service.postFcitxJob {
                                    toggleIme()
                                }
                            }
                            LangSwitchBehavior.NextInputMethodApp -> {
                                service.switchToNextIME()
                            }
                        }
                    }
                }
                is JapaneseSpaceSwipeAction -> japaneseInput.toggleFromSpaceSwipe()
                is ShowInputMethodPickerAction -> showInputMethodPicker()
                is MoveSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {
                            backspaceSwipeState = if (
                                preeditState.isEmpty &&
                                horizontalCandidate.adapter.total <= 0 // total is -1 on initialization
                            ) {
                                service.applySelectionOffset(action.start, action.end)
                                Selection
                            } else {
                                Reset
                            }
                        }
                        Selection -> {
                            service.applySelectionOffset(action.start, action.end)
                        }
                        Reset -> {}
                    }
                }
                is DeleteSelectionAction -> {
                    when (backspaceSwipeState) {
                        Stopped -> {}
                        Selection -> service.deleteSelection()
                        Reset -> if (action.totalCnt < 0) { // swipe left
                            service.postFcitxJob { reset() }
                        }
                    }
                    backspaceSwipeState = Stopped
                }
                is PickerSwitchAction -> {
                    val key = action.key?.also { k -> lastPickerType = k.name }
                        ?: runCatching { PickerWindow.Key.valueOf(lastPickerType) }.getOrNull()
                        ?: PickerWindow.Key.Emoji
                    (windowManager.getEssentialWindow(KeyboardWindow) as? KeyboardWindow)
                        ?.prepareCompanionKeyboardHeightPercentOverride()
                    windowManager.attachWindow(key)
                }
                is SpaceLongPressAction -> {
                    when (spaceKeyLongPressBehavior) {
                        SpaceLongPressBehavior.None -> {}
                        SpaceLongPressBehavior.Enumerate -> service.postFcitxJob {
                            enumerateIme()
                        }
                        SpaceLongPressBehavior.ToggleActivate -> service.postFcitxJob {
                            toggleIme()
                        }
                        SpaceLongPressBehavior.ShowPicker -> showInputMethodPicker()
                        SpaceLongPressBehavior.VoiceInput -> { switchToVoiceInput() }
                        SpaceLongPressBehavior.VoiceInputHold -> {
                            val started = switchToVoiceInput()
                            if (VoiceInputProviderManager.isProviderId(preferredVoiceInput)) {
                                voiceHoldActive = started
                            }
                        }
                        SpaceLongPressBehavior.CloudVoice -> startCloudVoice()
                    }
                }
                is VoiceInputHoldMove -> service.cloudVoiceOrNull?.onHoldMoved(action.aboveKeyDp)
                is VoiceInputHoldEnd -> {
                    service.cloudVoiceOrNull?.onHoldEnded(action.aborted)
                    if (voiceHoldActive) {
                        switchToVoiceInput()
                        voiceHoldActive = false
                    }
                }
                else -> {}
            }
        }
    }

    fun cancelOngoingActions() {
        backspaceHoldJob?.cancel()
        backspaceHoldJob = null
        backspaceSwipeState = Stopped
        voiceHoldActive = false
    }
}
