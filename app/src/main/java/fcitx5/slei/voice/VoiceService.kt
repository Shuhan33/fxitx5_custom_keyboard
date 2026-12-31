/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.Serializable

/**
 * One configured API: a service, its address and one key. The list order is the calling order.
 * Two keys of the same service are two entries.
 */
@Serializable
data class VoiceService(
    val id: String,
    /** [VoiceProvider.id]. */
    val provider: String,
    val baseUrl: String = "",
    val model: String = "",
    val apiKey: String = "",
    /** [VoiceApiFormat.id], used only when the provider has no fixed format. */
    val format: String = "",
) {
    val voiceProvider: VoiceProvider get() = VoiceProvider.fromId(provider)

    val apiFormat: VoiceApiFormat
        get() = voiceProvider.fixedFormat ?: VoiceApiFormat.fromId(format)

    fun config(language: VoiceLanguage = VoiceLanguage.Auto) = VoiceAsrConfig(
        provider = voiceProvider,
        baseUrl = VoiceEndpoint.normalizeBaseUrl(baseUrl.ifBlank { voiceProvider.defaultBaseUrl })
            .orEmpty(),
        model = model.ifBlank { voiceProvider.defaultModel }.trim(),
        apiKey = apiKey,
        language = language,
        format = apiFormat,
    )

    /** Tells two keys apart without showing them. Null when the key is too short to hint at. */
    val keyHint: String? get() = apiKey.takeIf { it.length >= 16 }?.takeLast(4)

    // The generated one would print the key.
    override fun toString() = "VoiceService($id, $provider)"

    companion object {
        /** A new entry without a key. Address, format and model come from [like], if given. */
        fun create(id: String, provider: VoiceProvider, like: VoiceService?) = VoiceService(
            id = id,
            provider = provider.id,
            baseUrl = like?.baseUrl ?: provider.defaultBaseUrl,
            model = like?.model ?: provider.defaultModel,
            format = like?.format.orEmpty(),
        )

        /**
         * Converts the settings of 1.5.3 and older, which held one configuration per provider.
         * The provider in use comes first; the others are kept only when they have a key.
         */
        fun fromLegacy(read: (String) -> String?): List<VoiceService> {
            val current = VoiceProvider.fromId(read("provider"))
            return VoiceProvider.entries.sortedByDescending { it == current }.mapNotNull { provider ->
                val baseUrl = read("base_url_${provider.id}")
                val model = read("model_${provider.id}")
                val apiKey = read("api_key_${provider.id}").orEmpty()
                val customized = baseUrl != null || model != null
                if (apiKey.isEmpty() && !(provider == current && customized)) return@mapNotNull null
                VoiceService(
                    id = provider.id,
                    provider = provider.id,
                    baseUrl = baseUrl ?: provider.defaultBaseUrl,
                    model = model ?: provider.defaultModel,
                    apiKey = apiKey,
                    format = read("format_${provider.id}").orEmpty(),
                )
            }
        }

        /** Moves the entry [id] to [position], counted from 0. */
        fun move(services: List<VoiceService>, id: String, position: Int): List<VoiceService> {
            val service = services.firstOrNull { it.id == id } ?: return services
            val rest = services - service
            val index = position.coerceIn(0, rest.size)
            return rest.take(index) + service + rest.drop(index)
        }
    }
}
