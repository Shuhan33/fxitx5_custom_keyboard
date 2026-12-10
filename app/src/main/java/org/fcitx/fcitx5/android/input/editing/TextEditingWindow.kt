/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.editing

import android.view.KeyEvent
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.IconThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.utils.clipboardManager
import org.mechdancer.dependency.manager.must

class TextEditingWindow : InputWindow.ExtendedInputWindow<TextEditingWindow>(),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val hapticOnRepeat by AppPrefs.getInstance().keyboard.hapticOnRepeat

    private val buttonRipple by ThemeManager.prefs.keyRippleEffect
    private val buttonBorder by ThemeManager.prefs.keyBorder
    private val buttonRadius by ThemeManager.prefs.textEditingButtonRadius

    private var hasSelection = false
    private var userSelection = false

    private val iconThemeListener = IconThemeManager.OnIconThemeChangeListener {
        ui.refreshThemedIcons()
    }

    private fun sendDirectionKey(keyEventCode: Int) {
        service.sendCombinationKeyEvents(keyEventCode, shift = hasSelection || userSelection)
    }

    /**
     * slei: copy/cut/paste is usually a one-shot action, so after it succeeds go back to the
     * keyboard. Attaching [KeyboardWindow] without switching layout restores whichever keyboard
     * (Chinese/English, Japanese, number, symbol) was showing before this panel was opened,
     * same as the title bar's return button.
     */
    private fun returnToKeyboard() {
        windowManager.attachWindow(KeyboardWindow)
    }

    /**
     * Copy/cut always reach the editor. The result counts as "done" (return to keyboard) only when
     * the action succeeded and there was a selection before it ran. The tracked selection can be
     * stale, so the editor's own selected text is checked too. Checked before the action because
     * cut removes the selection.
     */
    private fun performSelectionAction(actionId: Int): Boolean {
        val ic = service.currentInputConnection ?: return false
        val range = service.currentInputSelection
        val hadSelection = range.start != range.end ||
            runCatching { !ic.getSelectedText(0).isNullOrEmpty() }.getOrDefault(false)
        val performed = ic.performContextMenuAction(actionId)
        return performed && hadSelection
    }

    /**
     * Paste counts when the system clipboard has a clip. Only metadata is read here; clip content is
     * never read on the main thread from this path.
     */
    private fun performPaste(): Boolean {
        val clipboard = context.clipboardManager
        val hasClip = clipboard.hasPrimaryClip() && clipboard.primaryClipDescription != null
        if (!hasClip) return false
        return service.currentInputConnection?.performContextMenuAction(android.R.id.paste) == true
    }

    private val ui by lazy {
        TextEditingUi(context, theme, buttonRipple, buttonBorder, buttonRadius.toFloat()).apply {
            fun CustomGestureView.onClickWithRepeating(block: () -> Unit) {
                setOnClickListener { block() }
                repeatEnabled = true
                onRepeatListener = {
                    block()
                    if (hapticOnRepeat) InputFeedbacks.hapticFeedback(this)
                }
            }

            leftButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_LEFT) }

            upButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_UP) }

            downButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_DOWN) }

            rightButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_RIGHT) }

            homeButton.setOnClickListener { sendDirectionKey(KeyEvent.KEYCODE_MOVE_HOME) }
            endButton.setOnClickListener { sendDirectionKey(KeyEvent.KEYCODE_MOVE_END) }
            selectButton.setOnClickListener {
                if (hasSelection) {
                    userSelection = false
                    service.cancelSelection()
                } else {
                    userSelection = !userSelection
                    updateSelection(false, userSelection)
                }
            }
            selectAllButton.setOnClickListener {
                // activate select button after operation
                userSelection = true
                service.currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
            }
            cutButton.setOnClickListener {
                // deactivate select button after operation
                userSelection = false
                if (performSelectionAction(android.R.id.cut)) returnToKeyboard()
            }
            copyButton.setOnClickListener {
                userSelection = false
                if (performSelectionAction(android.R.id.copy)) returnToKeyboard()
            }
            pasteButton.setOnClickListener {
                userSelection = false
                if (performPaste()) returnToKeyboard()
            }
            backspaceButton.onClickWithRepeating {
                userSelection = false
                service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
            }
            clipboardButton.setOnClickListener {
                windowManager.attachWindow(ClipboardWindow())
            }
        }
    }

    override fun onCreateView(): View = ui.root

    override fun onAttached() {
        IconThemeManager.addOnChangedListener(iconThemeListener)
        val range = service.currentInputSelection
        onSelectionUpdate(range.start, range.end)
    }

    override fun onDetached() {
        IconThemeManager.removeOnChangedListener(iconThemeListener)
    }

    override fun onSelectionUpdate(start: Int, end: Int) {
        hasSelection = start != end
        ui.updateSelection(hasSelection, userSelection)
    }

    override val title by lazy {
        context.getString(R.string.text_editing)
    }

    override fun onCreateBarExtension(): View = ui.extension
}
