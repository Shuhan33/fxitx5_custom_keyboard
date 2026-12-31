/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import android.content.Context
import android.content.SharedPreferences
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.SpaceLongPressBehavior
import org.fcitx.fcitx5.android.utils.isUserLocked

/**
 * Voice service settings, including the API keys.
 *
 * They live in their own private file, which is excluded from cloud backup, device transfer and
 * user data export. The file is in credential storage, so [open] returns null before first unlock.
 *
 * There is no separate on/off flag. The feature is on when the space key is set to
 * [SpaceLongPressBehavior.CloudVoice] and the user agreed to send audio to a configured host.
 */
class VoiceSettings private constructor(private val prefs: SharedPreferences) {

    /** In calling order. */
    var services: List<VoiceService>
        get() = prefs.getString(KEY_SERVICES, null)?.let {
            runCatching { json.decodeFromString(servicesSerializer, it) }.getOrNull()
        }.orEmpty()
        set(value) = prefs.edit()
            .putString(KEY_SERVICES, json.encodeToString(servicesSerializer, value)).apply()

    fun service(id: String): VoiceService? = services.firstOrNull { it.id == id }

    fun update(id: String, change: (VoiceService) -> VoiceService) {
        services = services.map { if (it.id == id) change(it) else it }
    }

    /**
     * Changes the address, key, format or model. The entry gets a fresh start: errors and checks of
     * the old configuration no longer count.
     */
    fun reconfigure(id: String, change: (VoiceService) -> VoiceService) {
        update(id) { change(it).copy(lastTest = null) }
        clearFailures(id)
    }

    fun delete(id: String) {
        services = services.filterNot { it.id == id }
        clearFailures(id)
    }

    var language: VoiceLanguage
        get() = VoiceLanguage.fromId(prefs.getString(KEY_LANGUAGE, null))
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value.id).apply()

    /** Off by default: the text is typed exactly as the service returned it. */
    var dropTrailingFullStop: Boolean
        get() = prefs.getBoolean(KEY_DROP_TRAILING_FULL_STOP, false)
        set(value) = prefs.edit().putBoolean(KEY_DROP_TRAILING_FULL_STOP, value).apply()

    /** Both switches are off by default: every call starts with the first API again. */
    var pausePolicy: VoicePausePolicy
        get() = VoicePausePolicy(
            hourly = prefs.getBoolean(KEY_PAUSE_HOURLY, false),
            daily = prefs.getBoolean(KEY_PAUSE_DAILY, false),
        )
        set(value) = prefs.edit().apply {
            putBoolean(KEY_PAUSE_HOURLY, value.hourly)
            putBoolean(KEY_PAUSE_DAILY, value.daily)
            // Errors are only counted while a switch is on.
            if (!value.active) remove(KEY_FAILURES)
        }.apply()

    fun pauseOf(id: String, clock: VoiceClock = VoiceClock.now()): VoicePause =
        pausePolicy.pauseFor(failures()[id], clock)

    fun recordFailure(id: String, clock: VoiceClock = VoiceClock.now()) {
        if (!pausePolicy.active) return
        synchronized(lock) {
            val failures = failures()
            saveFailures(failures + (id to VoiceFailureRecord.add(failures[id], clock)))
        }
    }

    fun clearFailures(id: String) = synchronized(lock) {
        val failures = failures()
        if (id in failures) saveFailures(failures - id)
    }

    private fun failures(): Map<String, VoiceFailureRecord> =
        prefs.getString(KEY_FAILURES, null)?.let {
            runCatching { json.decodeFromString(failuresSerializer, it) }.getOrNull()
        }.orEmpty()

    private fun saveFailures(value: Map<String, VoiceFailureRecord>) = prefs.edit()
        .putString(KEY_FAILURES, json.encodeToString(failuresSerializer, value)).apply()

    /** Hosts the user agreed to send audio to. A new host needs a new confirmation. */
    private val consentHosts: Set<String>
        get() = prefs.getStringSet(KEY_CONSENT_HOSTS, null).orEmpty()

    fun hasConsentFor(host: String): Boolean = host.isNotEmpty() && host in consentHosts

    /** Hosts of complete, enabled entries, in calling order. */
    fun hosts(): List<String> =
        services.filter { it.enabled }.map { it.config() }.filter { it.problem() == null }.map { it.host }.distinct()

    /** The user turned voice input on, even if no entry can be used right now. */
    fun isTurnedOn(): Boolean =
        spacePreference.getValue() == SpaceLongPressBehavior.CloudVoice && consentHosts.isNotEmpty()

    fun isEnabled(): Boolean = isTurnedOn() && hosts().any(::hasConsentFor)

    /** Records consent for [hosts] and points the space key at voice input. */
    fun enable(hosts: Collection<String>) {
        val previous = spacePreference.getValue()
        prefs.edit().apply {
            putStringSet(KEY_CONSENT_HOSTS, consentHosts + hosts)
            if (previous != SpaceLongPressBehavior.CloudVoice) {
                putString(KEY_PREVIOUS_SPACE_BEHAVIOR, previous.name)
            }
        }.apply()
        spacePreference.setValue(SpaceLongPressBehavior.CloudVoice)
    }

    /** Withdraws consent and restores what the space key did before. */
    fun disable() {
        val previous = prefs.getString(KEY_PREVIOUS_SPACE_BEHAVIOR, null)
        prefs.edit().remove(KEY_CONSENT_HOSTS).remove(KEY_PREVIOUS_SPACE_BEHAVIOR).apply()
        if (spacePreference.getValue() == SpaceLongPressBehavior.CloudVoice) {
            spacePreference.setValue(
                SpaceLongPressBehavior.entries.firstOrNull {
                    it.name == previous && it != SpaceLongPressBehavior.CloudVoice
                } ?: SpaceLongPressBehavior.None
            )
        }
    }

    private val spacePreference get() = AppPrefs.getInstance().keyboard.spaceKeyLongPressBehavior

    /** Moves the single configuration per provider of 1.5.3 and older into [services]. */
    private fun migrate() {
        if (prefs.contains(KEY_SERVICES)) return
        synchronized(lock) { if (!prefs.contains(KEY_SERVICES)) migrateLocked() }
    }

    private fun migrateLocked() {
        val services = VoiceService.fromLegacy { prefs.getString(it, null) }
        prefs.edit().apply {
            putString(KEY_SERVICES, json.encodeToString(servicesSerializer, services))
            prefs.getString(LEGACY_CONSENT_HOST, null)?.let {
                putStringSet(KEY_CONSENT_HOSTS, setOf(it))
            }
            // No second copy of a key may outlive the entry the user can delete.
            prefs.all.keys.filter { key ->
                key == LEGACY_CONSENT_HOST || LEGACY_PREFIXES.any(key::startsWith)
            }.forEach(::remove)
        }.apply()
    }

    companion object {
        const val FILE_NAME = "slei_voice_private"
        private const val KEY_SERVICES = "services"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_DROP_TRAILING_FULL_STOP = "drop_trailing_full_stop"
        private const val KEY_PAUSE_HOURLY = "pause_hourly"
        private const val KEY_PAUSE_DAILY = "pause_daily"
        private const val KEY_FAILURES = "failures"
        private const val KEY_CONSENT_HOSTS = "consent_hosts"
        private const val KEY_PREVIOUS_SPACE_BEHAVIOR = "previous_space_behavior"

        private const val LEGACY_CONSENT_HOST = "consent_host"
        private val LEGACY_PREFIXES =
            listOf("provider", "base_url_", "model_", "api_key_", "format_")

        private val lock = Any()
        private val json = Json { ignoreUnknownKeys = true }
        private val servicesSerializer = ListSerializer(VoiceService.serializer())
        private val failuresSerializer =
            MapSerializer(String.serializer(), VoiceFailureRecord.serializer())

        fun open(context: Context): VoiceSettings? {
            if (context.isUserLocked) return null
            return VoiceSettings(context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))
                .also { it.migrate() }
        }
    }
}
