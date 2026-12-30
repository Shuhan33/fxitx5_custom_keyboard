/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.io.encoding.Base64

class VoiceAsrProtocolTest {

    private val wav = byteArrayOf(1, 2, 3, 4, 5)

    private fun config(
        provider: VoiceProvider = VoiceProvider.MiMo,
        baseUrl: String = "https://api.example.com/v1",
        model: String = "some-model",
        apiKey: String = "test-key",
        language: VoiceLanguage = VoiceLanguage.Auto,
        format: VoiceApiFormat = provider.fixedFormat ?: VoiceApiFormat.Transcription,
    ) = VoiceAsrConfig(provider, baseUrl, model, apiKey, language, format)

    @Test
    fun miMoRequestMatchesTheDocumentedShape() {
        val request = VoiceAsrProtocol.buildRequest(
            config(language = VoiceLanguage.Chinese), wav, "unused"
        )
        assertEquals("https://api.example.com/v1/chat/completions", request.url)
        assertEquals(mapOf("api-key" to "test-key"), request.headers)
        assertEquals("application/json", request.contentType)

        val body = Json.parseToJsonElement(request.body.decodeToString()).jsonObject
        assertEquals("some-model", body.getValue("model").jsonPrimitive.content)
        assertEquals(
            "zh",
            body.getValue("asr_options").jsonObject.getValue("language").jsonPrimitive.content
        )
        val message = body.getValue("messages").jsonArray.single().jsonObject
        assertEquals("user", message.getValue("role").jsonPrimitive.content)
        val part = message.getValue("content").jsonArray.single().jsonObject
        assertEquals("input_audio", part.getValue("type").jsonPrimitive.content)
        val data = part.getValue("input_audio").jsonObject.getValue("data").jsonPrimitive.content
        val prefix = "data:audio/wav;base64,"
        assertTrue(data.startsWith(prefix))
        assertArrayEquals(wav, Base64.decode(data.removePrefix(prefix)))
    }

    @Test
    fun miMoAsksForAutoDetectionExplicitly() {
        val body = VoiceAsrProtocol.buildRequest(config(), wav, "unused").body.decodeToString()
        assertTrue(body.contains("\"asr_options\":{\"language\":\"auto\"}"))
    }

    @Test
    fun transcriptionRequestIsWellFormedMultipart() {
        val request = VoiceAsrProtocol.buildRequest(
            config(VoiceProvider.OpenAiCompatible, language = VoiceLanguage.English), wav, "BOUND"
        )
        assertEquals("https://api.example.com/v1/audio/transcriptions", request.url)
        assertEquals(mapOf("Authorization" to "Bearer test-key"), request.headers)
        assertEquals("multipart/form-data; boundary=BOUND", request.contentType)
        val expected = (
            "--BOUND\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\nsome-model\r\n" +
                "--BOUND\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n" +
                "--BOUND\r\nContent-Disposition: form-data; name=\"language\"\r\n\r\nen\r\n" +
                "--BOUND\r\nContent-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n" +
                "Content-Type: audio/wav\r\n\r\n"
            ).encodeToByteArray() + wav + "\r\n--BOUND--\r\n".encodeToByteArray()
        assertArrayEquals(expected, request.body)
    }

    @Test
    fun transcriptionRequestOmitsTheLanguageForAutoDetection() {
        val body = VoiceAsrProtocol
            .buildRequest(config(VoiceProvider.OpenAiCompatible), wav, "BOUND")
            .body.decodeToString()
        assertFalse(body.contains("name=\"language\""))
    }

    @Test
    fun readsTextFromBothReplyFormats() {
        val chat = """{"choices":[{"finish_reason":"stop","index":0,
            "message":{"role":"assistant","content":" 今天天气不错。\n"}}]}"""
        assertEquals("今天天气不错。", parse(VoiceProvider.MiMo, 200, chat))
        assertEquals("hello", parse(VoiceProvider.OpenAiCompatible, 200, """{"text":"hello"}"""))
    }

    @Test
    fun silenceIsAnEmptyResultNotAnError() {
        assertEquals("", parse(VoiceProvider.MiMo, 200, """{"choices":[{"message":{"content":""}}]}"""))
        assertEquals("", parse(VoiceProvider.MiMo, 200, """{"choices":[{"message":{"content":null}}]}"""))
        assertEquals("", parse(VoiceProvider.OpenAiCompatible, 200, """{"text":""}"""))
    }

    @Test
    fun rejectsRepliesThatAreNotRecognitionResults() {
        listOf("", "<html></html>", "[]", "{}", """{"choices":[]}""").forEach {
            assertEquals(VoiceError.BadResponse, failure(VoiceProvider.MiMo, 200, it).error)
        }
        assertEquals(
            VoiceError.BadResponse,
            failure(VoiceProvider.OpenAiCompatible, 200, """{"text":5}""").error
        )
    }

    @Test
    fun reportsFilteredContent() {
        val body = """{"choices":[{"finish_reason":"content_filter","message":{"content":""}}]}"""
        assertEquals(VoiceError.ContentFiltered, failure(VoiceProvider.MiMo, 200, body).error)
    }

    @Test
    fun mapsHttpStatusToAnActionableError() {
        mapOf(
            302 to VoiceError.InvalidEndpoint,
            400 to VoiceError.BadRequest,
            401 to VoiceError.Unauthorized,
            402 to VoiceError.InsufficientBalance,
            403 to VoiceError.Forbidden,
            404 to VoiceError.NotFound,
            413 to VoiceError.TooLarge,
            421 to VoiceError.ContentFiltered,
            429 to VoiceError.RateLimited,
            503 to VoiceError.ServerError,
        ).forEach { (status, error) ->
            assertEquals(error, failure(VoiceProvider.MiMo, status, "").error)
        }
    }

    @Test
    fun errorDetailNeverContainsTheKey() {
        val body = """{"error":{"message":"Incorrect key:\n test-key"}}"""
        assertEquals(
            "HTTP 401: Incorrect key: ***",
            failure(VoiceProvider.MiMo, 401, body).detail
        )
        assertEquals("HTTP 500", failure(VoiceProvider.MiMo, 500, "<html>").detail)
    }

    @Test
    fun acceptsOnlyPlainHttpsBaseUrls() {
        assertEquals(
            "https://api.example.com/v1",
            VoiceEndpoint.normalizeBaseUrl(" https://api.example.com/v1/ ")
        )
        assertEquals(
            "https://api.example.com/v1",
            VoiceEndpoint.normalizeBaseUrl("HTTPS://api.example.com/v1/chat/completions")
        )
        assertEquals(
            "https://api.example.com:8443/v1",
            VoiceEndpoint.normalizeBaseUrl("https://api.example.com:8443/v1/audio/transcriptions/")
        )
        listOf(
            "",
            "api.example.com/v1",
            "http://api.example.com/v1",
            "https://",
            "https://user:pass@api.example.com/v1",
            "https://api.example.com/v1?key=1",
            "https://api.example.com/v1#x",
            "https://api example.com",
        ).forEach { assertNull(it, VoiceEndpoint.normalizeBaseUrl(it)) }
    }

    @Test
    fun reportsTheFirstConfigurationProblem() {
        assertNull(config().problem())
        assertEquals(VoiceError.InvalidEndpoint, config(baseUrl = "").problem())
        assertEquals(VoiceError.MissingModel, config(model = " ").problem())
        assertEquals(VoiceError.MissingModel, config(model = "a\r\nb").problem())
        assertEquals(VoiceError.MissingApiKey, config(apiKey = "").problem())
        assertEquals(VoiceError.InvalidApiKey, config(apiKey = "密钥").problem())
        assertEquals(VoiceError.InvalidApiKey, config(apiKey = "a\nb").problem())
    }

    @Test
    fun customServiceUsesTheChosenFormatWithABearerToken() {
        val upload = VoiceAsrProtocol.buildRequest(config(VoiceProvider.Custom), wav, "BOUND")
        assertEquals("https://api.example.com/v1/audio/transcriptions", upload.url)
        assertEquals(mapOf("Authorization" to "Bearer test-key"), upload.headers)

        val chat = VoiceAsrProtocol.buildRequest(
            config(VoiceProvider.Custom, format = VoiceApiFormat.ChatAudio), wav, "BOUND"
        )
        assertEquals("https://api.example.com/v1/chat/completions", chat.url)
        assertEquals(mapOf("Authorization" to "Bearer test-key"), chat.headers)
        assertFalse(chat.body.decodeToString().contains("asr_options"))
    }

    @Test
    fun listingModelsNeedsNoModelButNeedsAKey() {
        assertNull(config(model = "").connectionProblem())
        assertEquals(VoiceError.InvalidEndpoint, config(baseUrl = "").connectionProblem())
        assertEquals(VoiceError.MissingApiKey, config(apiKey = "").connectionProblem())
        assertEquals("https://api.example.com/v1/models", VoiceAsrProtocol.modelsUrl(config()))
        assertEquals(
            "https://api.example.com/v1",
            VoiceEndpoint.normalizeBaseUrl("https://api.example.com/v1/models")
        )
    }

    @Test
    fun listsSpeechModelsFirstWithoutDuplicates() {
        val body = """{"object":"list","data":[{"id":"gpt-b"},{"id":"whisper-1"},{"id":"Gpt-a"},
            {"id":"whisper-1"},{"id":"x-ASR"},{"id":""},{"name":"no-id"},5]}"""
        assertEquals(
            listOf("whisper-1", "x-ASR", "Gpt-a", "gpt-b"),
            VoiceAsrProtocol.parseModels(200, body, "test-key")
        )
        assertEquals(emptyList<String>(), VoiceAsrProtocol.parseModels(200, """{"data":[]}""", "k"))
    }

    @Test
    fun modelListErrorsAreReported() {
        fun failure(status: Int, body: String) = assertThrows(VoiceAsrException::class.java) {
            VoiceAsrProtocol.parseModels(status, body, "test-key")
        }
        assertEquals(VoiceError.NotFound, failure(404, "").error)
        assertEquals(VoiceError.BadResponse, failure(200, "<html>").error)
        assertEquals(VoiceError.BadResponse, failure(200, "{}").error)
        assertEquals("HTTP 401: bad ***", failure(401, """{"error":"bad test-key"}""").detail)
    }

    @Test
    fun providerDefaultsAreUsable() {
        val miMo = VoiceProvider.MiMo
        assertEquals(miMo.defaultBaseUrl, VoiceEndpoint.normalizeBaseUrl(miMo.defaultBaseUrl))
        assertEquals("api.xiaomimimo.com", VoiceEndpoint.hostOf(miMo.defaultBaseUrl))
    }

    private fun parse(provider: VoiceProvider, status: Int, body: String) =
        VoiceAsrProtocol.parseResponse(provider.fixedFormat!!, status, body, "test-key")

    private fun failure(provider: VoiceProvider, status: Int, body: String): VoiceAsrException =
        assertThrows(VoiceAsrException::class.java) { parse(provider, status, body) }
}
