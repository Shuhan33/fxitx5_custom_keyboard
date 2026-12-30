/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import android.content.Context
import android.content.SharedPreferences
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.utils.isUserLocked

/**
 * Voice service settings, including the API key.
 *
 * They live in their own private file, which is excluded from cloud backup, device transfer and
 * user data export. The file is in credential storage, so [open] returns null before first unlock.
 *
 * There is no separate on/off flag. The feature is on when the space key is set to
 * [SpaceLongPressBehavior.CloudVoice] and the user agreed to send audio to the configured host.
 */
class VoiceSettings private constructor(private val prefs: SharedPreferences) {

    var provider: VoiceProvider
        get() = VoiceProvider.fromId(prefs.getString(KEY_PROVIDER, null))
        set(value) = prefs.edit().putString(KEY_PROVIDER, value.id).apply()

    var language: VoiceLanguage
        get() = VoiceLanguage.fromId(prefs.getString(KEY_LANGUAGE, null))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.id).apply()

    // Each provider keeps its own address, model and key, so switching never sends one service's
    // key to another.
    var baseUrl: String
        get() = prefs.getString(providerKey(KEY_BASE_URL), null) ?: provider.defaultBaseUrl
        set(value) = prefs.edit().putString(providerKey(KEY_BASE_URL), value).apply()

    var model: String
        get() = prefs.getString(providerKey(KEY_MODEL), null) ?: provider.defaultModel
        set(value) = prefs.edit().putString(providerKey(KEY_MODEL), value).apply()

    var apiKey: String
        get() = prefs.getString(providerKey(KEY_API_KEY), null).orEmpty()
        set(value) = prefs.edit().putString(providerKey(KEY_API_KEY), value).apply()

    /** Off by default: the text is typed exactly as the service returned it. */
    var dropTrailingFullStop: Boolean
        get() = prefs.getBoolean(KEY_DROP_TRAILING_FULL_STOP, false)
        set(value) = prefs.edit().putBoolean(KEY_DROP_TRAILING_FULL_STOP, value).apply()

    /** Only the custom service stores this; the others always use their own format. */
    var format: VoiceApiFormat
        get() = provider.fixedFormat
            ?: VoiceApiFormat.fromId(prefs.getString(providerKey(KEY_FORMAT), null))
        set(value) = prefs.edit().putString(providerKey(KEY_FORMAT), value.id).apply()

    fun config(): VoiceAsrConfig = VoiceAsrConfig(
        provider = provider,
        baseUrl = VoiceEndpoint.normalizeBaseUrl(baseUrl).orEmpty(),
        model = model.trim(),
        apiKey = apiKey,
        language = language,
        format = format,
    )

    /** True when the user agreed to send audio to [host]. A new host needs a new confirmation. */
    fun hasConsentFor(host: String): Boolean =
        host.isNotEmpty() && prefs.getString(KEY_CONSENT_HOST, null) == host

    fun isEnabled(): Boolean =
        spacePreference.getValue() == SpaceLongPressBehavior.CloudVoice &&
            hasConsentFor(config().host)

    /** Records consent for the current host and points the space key at voice input. */
    fun enable() {
        val previous = spacePreference.getValue()
        prefs.edit().apply {
            putString(KEY_CONSENT_HOST, config().host)
            if (previous != SpaceLongPressBehavior.CloudVoice) {
                putString(KEY_PREVIOUS_SPACE_BEHAVIOR, previous.name)
            }
        }.apply()
        spacePreference.setValue(SpaceLongPressBehavior.CloudVoice)
    }

    /** Withdraws consent and restores what the space key did before. */
    fun disable() {
        val previous = prefs.getString(KEY_PREVIOUS_SPACE_BEHAVIOR, null)
        prefs.edit().remove(KEY_CONSENT_HOST).remove(KEY_PREVIOUS_SPACE_BEHAVIOR).apply()
        if (spacePreference.getValue() == SpaceLongPressBehavior.CloudVoice) {
            spacePreference.setValue(
                SpaceLongPressBehavior.entries.firstOrNull {
                    it.name == previous && it != SpaceLongPressBehavior.CloudVoice
                } ?: SpaceLongPressBehavior.None
            )
        }
    }

    private val spacePreference get() = AppPrefs.getInstance().keyboard.spaceKeyLongPressBehavior

    private fun providerKey(name: String) = "${name}_${provider.id}"

    companion object {
        const val FILE_NAME = "slei_voice_private"
        private const val KEY_PROVIDER = "provider"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_MODEL = "model"
        private const val KEY_FORMAT = "format"
        private const val KEY_API_KEY = "api_key"
        private const val KEY_DROP_TRAILING_FULL_STOP = "drop_trailing_full_stop"
        private const val KEY_CONSENT_HOST = "consent_host"
        private const val KEY_PREVIOUS_SPACE_BEHAVIOR = "previous_space_behavior"

        fun open(context: Context): VoiceSettings? {
            if (context.isUserLocked) return null
            return VoiceSettings(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))
        }
    }
}
