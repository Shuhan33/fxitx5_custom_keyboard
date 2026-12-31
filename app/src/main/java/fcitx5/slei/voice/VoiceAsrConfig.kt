/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import java.net.URI

/** How audio is sent and text comes back. [id] is persisted, do not rename. */
enum class VoiceApiFormat(val id: String) {
    /** OpenAI style multipart upload to `{base}/audio/transcriptions`. */
    Transcription("transcription"),

    /** An `input_audio` part in a request to `{base}/chat/completions`. */
    ChatAudio("chat_audio"),

    /**
     * Alibaba Cloud DashScope, the only protocol its US region offers for qwen3-asr-flash.
     * https://www.alibabacloud.com/help/en/model-studio/qwen-asr-api-reference
     */
    DashScope("dashscope");

    companion object {
        fun fromId(id: String?): VoiceApiFormat =
            entries.firstOrNull { it.id == id } ?: Transcription
    }
}

/**
 * Speech recognition services the keyboard can call. [id] is persisted, do not rename.
 * [fixedFormat] is null when the user picks the format.
 */
enum class VoiceProvider(
    val id: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val fixedFormat: VoiceApiFormat?,
) {
    /**
     * Xiaomi MiMo. Audio goes into a chat completion request as an `input_audio` part.
     * https://mimo.mi.com/docs/en-US/api/audio/Speech-Recognition-post
     */
    MiMo("mimo", "https://api.xiaomimimo.com/v1", "mimo-v2.5-asr", VoiceApiFormat.ChatAudio),

    /** Any service with an OpenAI style `POST {base}/audio/transcriptions` endpoint. */
    OpenAiCompatible("openai", "", "", VoiceApiFormat.Transcription),

    /** Any other service: the user sets the address, request format, model and key. */
    Custom("custom", "", "", null);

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
    val format: VoiceApiFormat = provider.fixedFormat ?: VoiceApiFormat.Transcription,
) {
    val host: String get() = VoiceEndpoint.hostOf(baseUrl)

    fun sameTarget(other: VoiceAsrConfig): Boolean =
        provider == other.provider && baseUrl == other.baseUrl && model == other.model &&
            apiKey == other.apiKey && format == other.format

    /** The first problem that prevents a request, or null when the configuration is usable. */
    fun problem(): VoiceError? = when {
        baseUrl.isEmpty() -> VoiceError.InvalidEndpoint
        // Reported before the key, but not needed to list the available models.
        model.isBlank() || model.any { it.isISOControl() } -> VoiceError.MissingModel
        else -> connectionProblem()
    }

    /** Like [problem], but ignores the model, which is not known yet when listing models. */
    fun connectionProblem(): VoiceError? = when {
        baseUrl.isEmpty() -> VoiceError.InvalidEndpoint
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
    private val KNOWN_SUFFIXES = listOf(
        "/chat/completions",
        "/audio/transcriptions",
        VoiceAsrProtocol.DASHSCOPE_PATH,
        "/models",
    )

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
