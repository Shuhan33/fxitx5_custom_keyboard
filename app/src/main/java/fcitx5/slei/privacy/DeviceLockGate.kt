/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.privacy

import android.content.Context
import org.fcitx.fcitx5.android.utils.isDeviceLockedForPrivacy

/**
 * Cached result of [isDeviceLockedForPrivacy] for the current input session.
 *
 * Refreshed once per session from onStartInputView. Features read [locked] instead of querying the
 * system, so there is no binder call per keystroke. It starts closed (true), so nothing
 * privacy-sensitive runs before the first session has been evaluated.
 */
object DeviceLockGate {
    @Volatile
    var locked: Boolean = true
        private set

    fun refresh(context: Context) {
        locked = context.isDeviceLockedForPrivacy()
    }
}
