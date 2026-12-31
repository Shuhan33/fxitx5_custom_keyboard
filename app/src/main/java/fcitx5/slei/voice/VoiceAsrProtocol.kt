/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import kotlin.io.encoding.Base64

class VoiceHttpRequest(
    val url: String,
    val headers: Map<String, String>,
    val contentType: String,
    val body: ByteArray,
)

/** Builds recognition requests and reads the replies. No Android or network dependency. */
object VoiceAsrProtocol {

    const val DASHSCOPE_PATH = "/services/aigc/multimodal-generation/generation"

    fun buildRequest(
        config: VoiceAsrConfig,
        wav: ByteArray,
        boundary: String,
    ): VoiceHttpRequest = when (config.format) {
        VoiceApiFormat.ChatAudio -> buildChatAudioRequest(config, wav)
        VoiceApiFormat.DashScope -> buildDashScopeRequest(config, wav)
        VoiceApiFormat.Transcription -> buildTranscriptionRequest(config, wav, boundary)
    }

    /** MiMo documents its own header; everyone else uses a bearer token. */
    fun authHeaders(config: VoiceAsrConfig): Map<String, String> = when (config.provider) {
        VoiceProvider.MiMo -> mapOf("api-key" to config.apiKey)
        VoiceProvider.OpenAiCompatible,
        VoiceProvider.Custom -> mapOf("Authorization" to "Bearer ${config.apiKey}")
    }

    fun modelsUrl(config: VoiceAsrConfig): String = config.baseUrl + "/models"

    private fun buildChatAudioRequest(config: VoiceAsrConfig, wav: ByteArray): VoiceHttpRequest {
        val body = buildJsonObject {
            put("model", config.model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("content") {
                        addJsonObject {
                            put("type", "input_audio")
                            putJsonObject("input_audio") {
                                put("data", dataUri(wav))
                            }
                        }
                    }
                }
            }
            // Only MiMo documents "auto"; other services detect the language when it is left out.
            val language = config.language.code
                ?: "auto".takeIf { config.provider == VoiceProvider.MiMo }
            if (language != null) {
                putJsonObject("asr_options") {
                    put("language", language)
                }
            }
        }
        return VoiceHttpRequest(
            url = config.baseUrl + "/chat/completions",
            headers = authHeaders(config),
            contentType = "application/json",
            body = body.toString().encodeToByteArray(),
        )
    }

    private fun buildDashScopeRequest(config: VoiceAsrConfig, wav: ByteArray): VoiceHttpRequest {
        val body = buildJsonObject {
            put("model", config.model)
            putJsonObject("input") {
                putJsonArray("messages") {
                    addJsonObject {
                        put("role", "user")
                        putJsonArray("content") {
                            addJsonObject { put("audio", dataUri(wav)) }
                        }
                    }
                }
            }
            // The language must be left out for automatic detection.
            config.language.code?.let { language ->
                putJsonObject("parameters") {
                    putJsonObject("asr_options") { put("language", language) }
                }
            }
        }
        return VoiceHttpRequest(
            url = config.baseUrl + DASHSCOPE_PATH,
            headers = authHeaders(config),
            contentType = "application/json",
            body = body.toString().encodeToByteArray(),
        )
    }

    private fun dataUri(wav: ByteArray) = "data:audio/wav;base64," + Base64.encode(wav)

    private fun buildTranscriptionRequest(
        config: VoiceAsrConfig,
        wav: ByteArray,
        boundary: String,
    ): VoiceHttpRequest {
        val out = ByteArrayOutputStream(wav.size + 1024)
        fun text(value: String) = out.write(value.encodeToByteArray())
        fun field(name: String, value: String) {
            text("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n")
        }
        field("model", config.model)
        field("response_format", "json")
        config.language.code?.let { field("language", it) }
        text(
            "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n"
        )
        out.write(wav)
        text("\r\n--$boundary--\r\n")
        return VoiceHttpRequest(
            url = config.baseUrl + "/audio/transcriptions",
            headers = authHeaders(config),
            contentType = "multipart/form-data; boundary=$boundary",
            body = out.toByteArray(),
        )
    }

    /**
     * Returns the recognized text, which is empty when nothing was said.
     * Throws [VoiceAsrException] for HTTP errors and replies that are not a recognition result.
     */
    fun parseResponse(format: VoiceApiFormat, status: Int, body: String, apiKey: String): String {
        if (status !in 200..299) {
            throw VoiceAsrException(errorForStatus(status), errorDetail(status, body, apiKey), status)
        }
        val root = parseObject(body) ?: throw VoiceAsrException(VoiceError.BadResponse)
        return when (format) {
            VoiceApiFormat.ChatAudio -> parseChatCompletion(root)
            VoiceApiFormat.DashScope -> parseChatCompletion(
                root["output"] as? JsonObject ?: throw VoiceAsrException(VoiceError.BadResponse)
            )
            VoiceApiFormat.Transcription ->
                root["text"].stringOrNull() ?: throw VoiceAsrException(VoiceError.BadResponse)
        }.trim()
    }

    /**
     * Returns the model ids of a `GET {base}/models` reply, likely speech models first.
     * Throws [VoiceAsrException] for HTTP errors and replies that are not a model list.
     */
    fun parseModels(status: Int, body: String, apiKey: String): List<String> {
        if (status !in 200..299) {
            throw VoiceAsrException(errorForStatus(status), errorDetail(status, body, apiKey), status)
        }
        val data = parseObject(body)?.get("data") as? JsonArray
            ?: throw VoiceAsrException(VoiceError.BadResponse)
        return data
            .mapNotNull { (it as? JsonObject)?.get("id").stringOrNull()?.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .sortedWith(compareByDescending<String> { looksLikeSpeechModel(it) }.thenBy { it.lowercase() })
    }

    private fun looksLikeSpeechModel(id: String): Boolean =
        SPEECH_MODEL_HINTS.any { id.contains(it, ignoreCase = true) }

    private fun parseChatCompletion(root: JsonObject): String {
        val choice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
            ?: throw VoiceAsrException(VoiceError.BadResponse)
        val message = choice["message"] as? JsonObject
            ?: throw VoiceAsrException(VoiceError.BadResponse)
        // OpenAI style replies hold a string, DashScope a list of parts such as {"text": "..."}.
        val text = when (val content = message["content"]) {
            is JsonArray -> content.joinToString("") {
                (it as? JsonObject)?.get("text").stringOrNull().orEmpty()
            }
            else -> content.stringOrNull().orEmpty()
        }
        if (text.isBlank() && choice["finish_reason"].stringOrNull() == "content_filter") {
            throw VoiceAsrException(VoiceError.ContentFiltered)
        }
        return text
    }

    fun errorForStatus(status: Int): VoiceError = when (status) {
        401 -> VoiceError.Unauthorized
        402 -> VoiceError.InsufficientBalance
        403 -> VoiceError.Forbidden
        404, 405 -> VoiceError.NotFound
        408 -> VoiceError.Timeout
        413 -> VoiceError.TooLarge
        // MiMo documents 421 as "Content Filter".
        421 -> VoiceError.ContentFiltered
        429 -> VoiceError.RateLimited
        in 500..599 -> VoiceError.ServerError
        // Redirects are not followed, so the key is never sent to a different address.
        in 300..399 -> VoiceError.InvalidEndpoint
        else -> VoiceError.BadRequest
    }

    /** Short text for the settings page, with the key removed in case the server echoes it. */
    private fun errorDetail(status: Int, body: String, apiKey: String): String {
        val root = parseObject(body)
        val message = when (val error = root?.get("error")) {
            is JsonObject -> error["message"].stringOrNull()
            else -> error.stringOrNull()
        } ?: root?.get("message").stringOrNull()
        val cleaned = message.orEmpty()
            .let { if (apiKey.isEmpty()) it else it.replace(apiKey, "***") }
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_DETAIL_LENGTH)
        return if (cleaned.isEmpty()) "HTTP $status" else "HTTP $status: $cleaned"
    }

    private fun parseObject(body: String): JsonObject? =
        runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject

    private fun JsonElement?.stringOrNull(): String? =
        (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private val SPEECH_MODEL_HINTS =
        listOf("asr", "whisper", "transcribe", "speech-to-text", "stt", "sensevoice", "paraformer")

    private const val MAX_DETAIL_LENGTH = 160
}
