/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceServiceTest {
    private fun service(id: String, key: String = "k") = VoiceService(id, "mimo", apiKey = key)

    @Test
    fun keepsTheOldSettingsWithTheProviderInUseFirst() {
        val old = mapOf(
            "provider" to "custom",
            "api_key_mimo" to "mimo-key",
            "base_url_custom" to "https://api.example.com/api/v1",
            "model_custom" to "qwen3-asr-flash",
            "api_key_custom" to "custom-key",
            "format_custom" to "dashscope",
            "base_url_openai" to "https://unused.example.com/v1",
        )
        val services = VoiceService.fromLegacy(old::get)
        assertEquals(listOf("custom", "mimo"), services.map { it.provider })
        val custom = services[0].config()
        assertEquals("https://api.example.com/api/v1", custom.baseUrl)
        assertEquals("qwen3-asr-flash", custom.model)
        assertEquals("custom-key", custom.apiKey)
        assertEquals(VoiceApiFormat.DashScope, custom.format)
        val miMo = services[1].config()
        assertEquals(VoiceProvider.MiMo.defaultBaseUrl, miMo.baseUrl)
        assertEquals("mimo-key", miMo.apiKey)
        assertNull(miMo.problem())
    }

    @Test
    fun aFreshInstallHasNoServices() {
        assertEquals(emptyList<VoiceService>(), VoiceService.fromLegacy { null })
    }

    @Test
    fun followsTheDraggedOrder() {
        val services = listOf(service("a"), service("b"), service("c"))
        fun order(vararg ids: String) = VoiceService.reorder(services, ids.toList()).map { it.id }
        assertEquals(listOf("c", "a", "b"), order("c", "a", "b"))
        // An entry added meanwhile is kept, and a deleted one is ignored.
        assertEquals(listOf("b", "a", "c"), order("b", "gone", "a"))
    }

    @Test
    fun entriesOfTheFirstListVersionAreEnabled() {
        val old = """{"id":"1","provider":"mimo","baseUrl":"","model":"","apiKey":"k","format":""}"""
        val service = Json.decodeFromString(VoiceService.serializer(), old)
        assertTrue(service.enabled)
        assertEquals("", service.name)
        assertNull(service.lastTest)
    }

    @Test
    fun aSecondEntryCopiesEverythingButTheKey() {
        val first = VoiceService("1", "custom", "https://api.example.com/v1", "m", "secret", "dashscope")
        val second = VoiceService.create("2", VoiceProvider.Custom, first)
        assertEquals(first.copy(id = "2", apiKey = ""), second)
    }

    @Test
    fun theKeyIsNotPrinted() {
        val service = service("a", "sk-1234567890abcdef")
        assertFalse(service.toString().contains("1234"))
        assertEquals("cdef", service.keyHint)
        assertNull(service("a", "short").keyHint)
    }

    @Test
    fun survivesSerialization() {
        val service = VoiceService("1", "custom", "https://api.example.com/v1", "m", "secret", "dashscope")
        val text = Json.encodeToString(VoiceService.serializer(), service)
        assertEquals(service, Json.decodeFromString(VoiceService.serializer(), text))
    }
}
