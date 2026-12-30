/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sends one recording and returns its text. Cancelling the coroutine cancels the HTTP call.
 *
 * Nothing here logs: requests hold the API key and the user's voice, replies hold their words.
 */
object VoiceAsrClient {
    private const val MAX_RESPONSE_BYTES = 1024L * 1024L

    // First touched from a background thread, when the first recording is sent.
    private val http by lazy {
        OkHttpClient.Builder()
            // TLS only, and no redirects, so the key and audio only go to the configured host.
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    /** Returns the recognized text, possibly empty. Throws [VoiceAsrException]. */
    suspend fun recognize(config: VoiceAsrConfig, pcm: ByteArray): String =
        withContext(Dispatchers.IO) {
            config.problem()?.let { throw VoiceAsrException(it) }
            val spec = VoiceAsrProtocol.buildRequest(
                config = config,
                wav = VoiceAudio.wav(pcm),
                boundary = "slei-" + UUID.randomUUID(),
            )
            val (status, body) = send(spec.url, spec.headers) {
                post(spec.body.toRequestBody(spec.contentType.toMediaType()))
            }
            VoiceAsrProtocol.parseResponse(config.format, status, body, config.apiKey)
        }

    /** Returns the models the service offers, possibly none. Throws [VoiceAsrException]. */
    suspend fun listModels(config: VoiceAsrConfig): List<String> =
        withContext(Dispatchers.IO) {
            config.connectionProblem()?.let { throw VoiceAsrException(it) }
            val (status, body) = send(
                VoiceAsrProtocol.modelsUrl(config),
                VoiceAsrProtocol.authHeaders(config),
            ) { get() }
            VoiceAsrProtocol.parseModels(status, body, config.apiKey)
        }

    private suspend fun send(
        url: String,
        headers: Map<String, String>,
        method: Request.Builder.() -> Request.Builder,
    ): Pair<Int, String> {
        val request = try {
            Request.Builder()
                .url(url)
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .method()
                .build()
        } catch (e: IllegalArgumentException) {
            // The original message can contain header values, so it is not kept.
            throw VoiceAsrException(VoiceError.InvalidEndpoint)
        }
        return try {
            execute(http.newCall(request))
        } catch (e: IOException) {
            throw VoiceAsrException(
                when (e) {
                    is InterruptedIOException -> VoiceError.Timeout
                    is SSLException -> VoiceError.Tls
                    else -> VoiceError.Network
                }
            )
        }
    }

    private suspend fun execute(call: Call): Pair<Int, String> =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use { it.code to it.peekBody(MAX_RESPONSE_BYTES).string() }
                    } catch (e: IOException) {
                        continuation.resumeWithException(e)
                        return
                    }
                    continuation.resume(result)
                }
            })
        }
}
