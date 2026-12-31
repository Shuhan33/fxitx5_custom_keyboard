/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import fcitx5.slei.voice.VoiceApiFormat
import fcitx5.slei.voice.VoiceAsrClient
import fcitx5.slei.voice.VoiceAsrConfig
import fcitx5.slei.voice.VoiceAsrException
import fcitx5.slei.voice.VoiceAudio
import fcitx5.slei.voice.VoiceEndpoint
import fcitx5.slei.voice.VoicePause
import fcitx5.slei.voice.VoiceProvider
import fcitx5.slei.voice.VoiceService
import fcitx5.slei.voice.VoiceSettings
import fcitx5.slei.voice.messageRes
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.lazyRoute

/** 单个 API 的设置：调用顺序、地址、密钥和模型。 */
class SleiVoiceServiceFragment : SleiVoicePreferenceFragment() {
    private val args by lazyRoute<SettingsRoute.SleiVoiceService>()

    private var settings: VoiceSettings? = null

    private var orderRow: Preference? = null
    private var pauseRow: Preference? = null
    private var baseUrlRow: Preference? = null
    private var formatRow: Preference? = null
    private var apiKeyRow: Preference? = null
    private var modelRow: Preference? = null
    private var fetchModelsRow: Preference? = null
    private var testRow: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        // Built in onResume: the navigation arguments are not available yet when Android
        // recreates the page.
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun onResume() {
        super.onResume()
        if (settings == null) build()
        refresh()
    }

    private fun build() {
        val ctx = requireContext()
        val settings = VoiceSettings.open(ctx) ?: return
        val provider = settings.service(args.id)?.voiceProvider ?: return
        this.settings = settings
        preferenceScreen.apply {
            addCategory(provider.labelRes) {
                orderRow = row(ctx, R.string.voice_service_order) { chooseOrder(settings) }
                pauseRow = row(ctx, R.string.voice_pause_resume) {
                    settings.clearFailures(args.id)
                    refresh()
                }
                baseUrlRow = row(ctx, R.string.voice_base_url) { edit(::editBaseUrl) }
                formatRow = row(ctx, R.string.voice_format) { edit(::chooseFormat) }
                apiKeyRow = row(ctx, R.string.voice_api_key) { edit(::editApiKey) }
                modelRow = row(ctx, R.string.voice_model) { edit(::editModel) }
                fetchModelsRow = row(ctx, R.string.voice_fetch_models) { edit(::fetchModels) }
                testRow = row(ctx, R.string.voice_test) { edit(::testConnection) }
                row(ctx, R.string.voice_service_delete) { confirmDelete(settings) }
            }
        }
    }

    private fun edit(action: (VoiceSettings, VoiceService) -> Unit) {
        val settings = settings ?: return
        action(settings, settings.service(args.id) ?: return)
    }

    override fun refresh() {
        val ctx = context ?: return
        val settings = settings ?: return
        val services = settings.services
        val index = services.indexOfFirst { it.id == args.id }
        val service = services.getOrNull(index) ?: return
        orderRow?.summary = getString(R.string.voice_service_order_value, index + 1, services.size)
        val pause = settings.pauseOf(service.id)
        pauseRow?.isVisible = pause != VoicePause.None
        pauseRow?.setSummary(
            if (pause == VoicePause.Day) R.string.voice_paused_day else R.string.voice_paused_hour
        )
        val notSet = ctx.getString(R.string.voice_not_set)
        baseUrlRow?.summary = service.baseUrl.ifEmpty { notSet }
        formatRow?.isVisible = service.voiceProvider.fixedFormat == null
        formatRow?.setSummary(service.apiFormat.labelRes)
        apiKeyRow?.summary = when {
            service.apiKey.isEmpty() -> notSet
            else -> service.keyHint?.let { getString(R.string.voice_key_hint, it) }
                ?: getString(R.string.voice_api_key_set)
        }
        modelRow?.summary = service.model.ifEmpty { notSet }
        if (fetchModelsRow?.isEnabled == true) {
            fetchModelsRow?.setSummary(R.string.voice_fetch_models_summary)
        }
        if (testRow?.isEnabled == true) testRow?.setSummary(R.string.voice_test_summary)
    }

    private fun chooseOrder(settings: VoiceSettings) {
        val services = settings.services
        choose(
            R.string.voice_service_order,
            services.indices.map { getString(R.string.voice_service_position, it + 1) },
            services.indexOfFirst { it.id == args.id }
        ) { settings.services = VoiceService.move(settings.services, args.id, it) }
    }

    private fun chooseFormat(settings: VoiceSettings, service: VoiceService) {
        val items = VoiceApiFormat.entries
        choose(
            R.string.voice_format, items.map { getString(it.labelRes) },
            items.indexOf(service.apiFormat)
        ) { which -> settings.update(service.id) { it.copy(format = items[which].id) } }
    }

    private fun editBaseUrl(settings: VoiceSettings, service: VoiceService) {
        val input = editText(InputType.TYPE_TEXT_VARIATION_URI).apply {
            setHint(R.string.voice_base_url_hint)
            setText(service.baseUrl)
        }
        val help = if (service.apiFormat == VoiceApiFormat.DashScope) {
            R.string.voice_base_url_help_dashscope
        } else {
            R.string.voice_base_url_help
        }
        editDialog(R.string.voice_base_url, help, input) {
            val typed = input.text.toString().trim()
            val url = if (typed.isEmpty()) {
                service.voiceProvider.defaultBaseUrl
            } else {
                VoiceEndpoint.normalizeBaseUrl(typed)
            }
            if (url == null) {
                toast(R.string.voice_err_invalid_endpoint)
            } else {
                settings.update(service.id) { it.copy(baseUrl = url) }
            }
        }.show()
    }

    private fun editModel(settings: VoiceSettings, service: VoiceService) {
        val input = editText(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            setHint(R.string.voice_model_hint)
            setText(service.model)
        }
        editDialog(R.string.voice_model, null, input) {
            val model = input.text.toString().trim().ifEmpty { service.voiceProvider.defaultModel }
            settings.update(service.id) { it.copy(model = model) }
        }.show()
    }

    /** The stored key is never put back on screen. */
    private fun editApiKey(settings: VoiceSettings, service: VoiceService) {
        val input = editText(InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            setHint(
                if (service.apiKey.isEmpty()) R.string.voice_api_key_hint
                else R.string.voice_api_key_keep_hint
            )
        }
        val help = when (service.voiceProvider) {
            VoiceProvider.MiMo -> R.string.voice_api_key_help_mimo
            VoiceProvider.OpenAiCompatible, VoiceProvider.Custom -> null
        }
        val builder = editDialog(R.string.voice_api_key, help, input) {
            val key = input.text.toString().trim()
            when {
                key.isEmpty() -> {}
                VoiceAsrConfig.isValidApiKey(key) ->
                    settings.update(service.id) { it.copy(apiKey = key) }
                else -> toast(R.string.voice_err_invalid_api_key)
            }
        }
        if (service.apiKey.isNotEmpty()) {
            builder.setNeutralButton(R.string.voice_api_key_clear) { _, _ ->
                settings.update(service.id) { it.copy(apiKey = "") }
                refresh()
            }
        }
        builder.show().window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    private fun confirmDelete(settings: VoiceSettings) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.voice_service_delete)
            .setMessage(R.string.voice_service_delete_confirm)
            .setPositiveButton(R.string.voice_service_delete) { _, _ ->
                settings.delete(args.id)
                findNavController().popBackStack()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Lists the service's models so the name does not have to be typed. */
    private fun fetchModels(settings: VoiceSettings, service: VoiceService) {
        val config = service.config()
        config.connectionProblem()?.let {
            toast(it.messageRes)
            return
        }
        val row = fetchModelsRow ?: return
        row.isEnabled = false
        row.setSummary(R.string.voice_fetch_models_running)
        lifecycleScope.launch {
            var failure: String? = null
            val models = try {
                VoiceAsrClient.listModels(config)
            } catch (e: VoiceAsrException) {
                failure = listOfNotNull(
                    getString(R.string.voice_fetch_models_failed),
                    getString(e.error.messageRes),
                    e.detail,
                ).joinToString("\n\n")
                emptyList()
            }
            row.isEnabled = true
            refresh()
            val ctx = context ?: return@launch
            // The list belongs to the address it was requested from.
            val current = settings.service(service.id) ?: return@launch
            if (current.baseUrl != service.baseUrl) return@launch
            if (models.isEmpty()) {
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.voice_fetch_models)
                    .setMessage(failure ?: getString(R.string.voice_fetch_models_empty))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            choose(R.string.voice_fetch_models_choose, models, models.indexOf(current.model)) { which ->
                settings.update(service.id) { it.copy(model = models[which]) }
            }
        }
    }

    /** Sends one second of silence, never microphone audio. */
    private fun testConnection(settings: VoiceSettings, service: VoiceService) {
        val config = service.config(settings.language)
        config.problem()?.let {
            toast(it.messageRes)
            return
        }
        val row = testRow ?: return
        row.isEnabled = false
        row.setSummary(R.string.voice_test_running)
        lifecycleScope.launch {
            val message = try {
                VoiceAsrClient.recognize(config, VoiceAudio.silence(durationMs = 1000))
                // It works again, so a pause from an earlier error has no reason to last.
                settings.clearFailures(service.id)
                getString(R.string.voice_test_ok)
            } catch (e: VoiceAsrException) {
                listOfNotNull(getString(e.error.messageRes), e.detail).joinToString("\n\n")
            }
            row.isEnabled = true
            refresh()
            val ctx = context ?: return@launch
            AlertDialog.Builder(ctx)
                .setTitle(R.string.voice_test)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private val VoiceApiFormat.labelRes: Int
        get() = when (this) {
            VoiceApiFormat.Transcription -> R.string.voice_format_transcription
            VoiceApiFormat.ChatAudio -> R.string.voice_format_chat_audio
            VoiceApiFormat.DashScope -> R.string.voice_format_dashscope
        }
}
