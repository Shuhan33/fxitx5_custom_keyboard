/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.utils

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.UserManager
import android.os.Vibrator
import android.os.storage.StorageManager
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.core.content.getSystemService

val Context.audioManager
    get() = getSystemService<AudioManager>()!!

val Context.clipboardManager
    get() = getSystemService<ClipboardManager>()!!

val Context.inputMethodManager
    get() = getSystemService<InputMethodManager>()!!

val Context.notificationManager
    get() = getSystemService<NotificationManager>()!!

val Context.storageManager
    get() = getSystemService<StorageManager>()!!

val Context.vibrator
    get() = getSystemService<Vibrator>()!!

val Context.windowManager
    get() = getSystemService<WindowManager>()!!

val Context.userManager
    get() = getSystemService<UserManager>()!!

/**
 * Credential-encrypted storage is unavailable until the first unlock after boot (Direct Boot).
 * Anything touching default or credential-protected preferences must check this first.
 */
val Context.isUserLocked: Boolean
    get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !userManager.isUserUnlocked

/**
 * True while the screen is locked (keyguard shown) or before the first unlock.
 * Privacy-sensitive features (clipboard history, typed-text statistics, email learning) stay off
 * while this holds. Fails closed if the keyguard service is unavailable.
 */
fun Context.isDeviceLockedForPrivacy(): Boolean {
    if (isUserLocked) return true
    return getSystemService<KeyguardManager>()?.isKeyguardLocked ?: true
}
