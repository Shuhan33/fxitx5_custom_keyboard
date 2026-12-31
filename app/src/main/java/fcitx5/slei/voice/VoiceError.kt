/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

/** Every way a voice session can end without text. The UI maps each one to a Chinese message. */
enum class VoiceError {
    SensitiveField,
    DeviceLocked,
    Composing,
    NotEnabled,
    AllPaused,
    InvalidEndpoint,
    MissingModel,
    MissingApiKey,
    InvalidApiKey,
    NoMicrophonePermission,
    MicrophoneUnavailable,
    TooShort,
    NoSound,
    NoSpeech,
    Network,
    Timeout,
    Tls,
    Unauthorized,
    InsufficientBalance,
    Forbidden,
    NotFound,
    TooLarge,
    RateLimited,
    ContentFiltered,
    BadRequest,
    ServerError,
    BadResponse;

    /** Problems the user can fix on the voice settings page. */
    val fixableInSettings: Boolean
        get() = when (this) {
            NotEnabled, AllPaused, InvalidEndpoint, MissingModel, MissingApiKey, InvalidApiKey,
            NoMicrophonePermission, Unauthorized, NotFound -> true
            else -> false
        }
}

/** [detail] is server text for the settings page only. It is never logged. */
class VoiceAsrException(
    val error: VoiceError,
    val detail: String? = null,
    val httpStatus: Int? = null,
) : Exception(error.name)
