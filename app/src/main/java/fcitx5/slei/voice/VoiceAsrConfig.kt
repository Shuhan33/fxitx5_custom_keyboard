/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import java.net.URI

/** Speech recognition services the keyboard can call. [id] is persisted, do not rename. */
enum class VoiceProvider(val id: String, val defaultBaseUrl: String, val defaultModel: String) {
    /**
     * Xiaomi MiMo. Audio goes into a chat completion request as an `input_audio` part.
     * https://mimo.mi.com/docs/en-US/api/audio/Speech-Recognition-post
     */
    MiMo("mimo", "https://api.xiaomimimo.com/v1", "mimo-v2.5-asr"),

    /** Any service with an OpenAI style `POST {base}/audio/transcriptions` endpoint. */
    OpenAiCompatible("openai", "", "");

    companion object {
        fun fromId(id: String?): VoiceProvider = entries.firstOrNull { it.id == id } ?: MiMo
    }
}

/** Recognition language. [code] is null when the service should detect it. */
enum class VoiceLanguage(val id: String, val code: String?) {
    Auto("auto", null),
    Chinese("zh", "zh"),
    English("en", "en");

    companion object {
        fun fromId(id: String?): VoiceLanguage = entries.firstOrNull { it.id == id } ?: Auto
    }
}

/** Not a data class: a generated toString() would print the key. */
class VoiceAsrConfig(
    val provider: VoiceProvider,
    /** Normalized by [VoiceEndpoint.normalizeBaseUrl]; empty when missing or invalid. */
    val baseUrl: String,
    val model: String,
    val apiKey: String,
    val language: VoiceLanguage,
) {
    val host: String get() = VoiceEndpoint.hostOf(baseUrl)

    /** The first problem that prevents a request, or null when the configuration is usable. */
    fun problem(): VoiceError? = when {
        baseUrl.isEmpty() -> VoiceError.InvalidEndpoint
        model.isBlank() || model.any { it.isISOControl() } -> VoiceError.MissingModel
        apiKey.isEmpty() -> VoiceError.MissingApiKey
        !isValidApiKey(apiKey) -> VoiceError.InvalidApiKey
        else -> null
    }

    companion object {
        /** Printable ASCII only. Anything else cannot be sent in an HTTP header. */
        fun isValidApiKey(key: String): Boolean = key.isNotEmpty() && key.all { it in '!'..'~' }
    }
}

object VoiceEndpoint {
    private val KNOWN_SUFFIXES = listOf("/chat/completions", "/audio/transcriptions")

    /**
     * Returns the canonical base URL, or null when [input] is not a plain https URL. A pasted full
     * endpoint is reduced to its base, because the request path is chosen by the provider.
     */
    fun normalizeBaseUrl(input: String): String? {
        var url = input.trim().trimEnd('/')
        KNOWN_SUFFIXES.firstOrNull { url.endsWith(it, ignoreCase = true) }?.let {
            url = url.dropLast(it.length).trimEnd('/')
        }
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true)) return null
        if (uri.host.isNullOrEmpty()) return null
        // Credentials, query strings and fragments have no place in a base URL.
        if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        return "https" + url.substring(uri.scheme.length)
    }

    fun hostOf(baseUrl: String): String =
        runCatching { URI(baseUrl).host }.getOrNull().orEmpty().lowercase()
}
