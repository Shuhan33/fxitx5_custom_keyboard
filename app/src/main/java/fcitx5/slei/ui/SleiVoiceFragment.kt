/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.voice.VoiceApiFormat
import fcitx5.slei.voice.VoiceAsrClient
import fcitx5.slei.voice.VoiceAsrConfig
import fcitx5.slei.voice.VoiceAsrException
import fcitx5.slei.voice.VoiceAudio
import fcitx5.slei.voice.VoiceEndpoint
import fcitx5.slei.voice.VoiceLanguage
import fcitx5.slei.voice.VoiceProvider
import fcitx5.slei.voice.VoiceSettings
import fcitx5.slei.voice.messageRes
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.voice.VoiceInputAudioCapture
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addCategory
import splitties.dimensions.dp

/** 「语音输入」：选择识别服务、填写密钥、授权麦克风，并开启长按空格说话。 */
class SleiVoiceFragment : PaddingPreferenceFragment() {
    private var settings: VoiceSettings? = null

    private var enabledSwitch: SwitchPreferenceCompat? = null
    private var microphoneRow: Preference? = null
    private var providerRow: Preference? = null
    private var formatRow: Preference? = null
    private var baseUrlRow: Preference? = null
    private var modelRow: Preference? = null
    private var fetchModelsRow: Preference? = null
    private var apiKeyRow: Preference? = null
    private var languageRow: Preference? = null
    private var testRow: Preference? = null

    /** The user agreed to turn voice input on and only the microphone permission was missing. */
    private var enableAfterPermission = false

    private val microphoneLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val enable = enableAfterPermission
        enableAfterPermission = false
        when {
            granted -> if (enable) settings?.enable()
            // Android no longer shows the dialog after repeated refusals.
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) -> openAppDetails()
            else -> toast(R.string.voice_err_no_microphone_permission)
        }
        refresh()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx)
        val settings = VoiceSettings.open(ctx) ?: return
        this.settings = settings
        preferenceScreen.apply {
            addCategory(R.string.voice_category_usage) {
                enabledSwitch = SwitchPreferenceCompat(ctx).apply {
                    setTitle(R.string.voice_enable)
                    setSummary(R.string.voice_enable_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceChangeListener { _, checked ->
                        if (checked as Boolean) {
                            requestEnable(settings)
                        } else {
                            settings.disable()
                            refresh()
                        }
                        // refresh() shows the real state, which may still be off.
                        false
                    }
                }.also { addPreference(it) }
                addPreference(SwitchPreferenceCompat(ctx).apply {
                    setTitle(R.string.voice_drop_full_stop)
                    setSummary(R.string.voice_drop_full_stop_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    isPersistent = false
                    isChecked = settings.dropTrailingFullStop
                    setOnPreferenceChangeListener { _, checked ->
                        settings.dropTrailingFullStop = checked as Boolean
                        true
                    }
                })
                microphoneRow = row(ctx, R.string.voice_microphone_permission) {
                    if (VoiceInputAudioCapture.hasPermission(ctx)) openAppDetails()
                    else microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            addCategory(R.string.voice_category_service) {
                providerRow = row(ctx, R.string.voice_provider) { chooseProvider(settings) }
                baseUrlRow = row(ctx, R.string.voice_base_url) { editBaseUrl(settings) }
                formatRow = row(ctx, R.string.voice_format) { chooseFormat(settings) }
                apiKeyRow = row(ctx, R.string.voice_api_key) { editApiKey(settings) }
                modelRow = row(ctx, R.string.voice_model) { editModel(settings) }
                fetchModelsRow = row(ctx, R.string.voice_fetch_models) { fetchModels(settings) }
                languageRow = row(ctx, R.string.voice_language) { chooseLanguage(settings) }
                testRow = row(ctx, R.string.voice_test) { testConnection(settings.config()) }
            }
            addCategory(R.string.voice_category_about) {
                note(ctx, R.string.voice_how_to_title, R.string.voice_how_to)
                note(ctx, R.string.voice_privacy_title, R.string.voice_privacy)
            }
        }
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun PreferenceGroup.row(ctx: Context, @StringRes titleRes: Int, onClick: () -> Unit) =
        Preference(ctx).apply {
            setTitle(titleRes)
            isIconSpaceReserved = false
            isSingleLineTitle = false
            setOnPreferenceClickListener {
                onClick()
                true
            }
        }.also { addPreference(it) }

    private fun PreferenceGroup.note(ctx: Context, @StringRes titleRes: Int, @StringRes textRes: Int) {
        addPreference(Preference(ctx).apply {
            setTitle(titleRes)
            setSummary(textRes)
            isSelectable = false
            isIconSpaceReserved = false
        })
    }

    private fun refresh() {
        val ctx = context ?: return
        val settings = settings ?: return
        val provider = settings.provider
        enabledSwitch?.isChecked = settings.isEnabled()
        microphoneRow?.setSummary(
            if (VoiceInputAudioCapture.hasPermission(ctx)) R.string.voice_permission_granted
            else R.string.voice_permission_missing
        )
        providerRow?.setSummary(provider.labelRes)
        apiKeyRow?.setSummary(
            if (settings.apiKey.isEmpty()) R.string.voice_not_set else R.string.voice_api_key_set
        )
        baseUrlRow?.summary = settings.baseUrl.ifEmpty { ctx.getString(R.string.voice_not_set) }
        modelRow?.summary = settings.model.ifEmpty { ctx.getString(R.string.voice_not_set) }
        formatRow?.isVisible = provider.fixedFormat == null
        formatRow?.setSummary(settings.format.labelRes)
        if (fetchModelsRow?.isEnabled == true) {
            fetchModelsRow?.setSummary(R.string.voice_fetch_models_summary)
        }
        languageRow?.setSummary(settings.language.labelRes)
        if (testRow?.isEnabled == true) testRow?.setSummary(R.string.voice_test_summary)
    }

    private fun requestEnable(settings: VoiceSettings) {
        val config = settings.config()
        config.problem()?.let {
            toast(it.messageRes)
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.voice_enable)
            .setMessage(getString(R.string.voice_consent, config.host))
            .setPositiveButton(R.string.voice_consent_agree) { _, _ ->
                if (VoiceInputAudioCapture.hasPermission(requireContext())) {
                    settings.enable()
                    refresh()
                } else {
                    enableAfterPermission = true
                    microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseProvider(settings: VoiceSettings) {
        val items = VoiceProvider.entries
        choose(R.string.voice_provider, items.map { it.labelRes }, items.indexOf(settings.provider)) {
            changeTarget(settings) { settings.provider = items[it] }
        }
    }

    private fun chooseFormat(settings: VoiceSettings) {
        val items = VoiceApiFormat.entries
        choose(R.string.voice_format, items.map { it.labelRes }, items.indexOf(settings.format)) {
            settings.format = items[it]
        }
    }

    private fun chooseLanguage(settings: VoiceSettings) {
        val items = VoiceLanguage.entries
        choose(R.string.voice_language, items.map { it.labelRes }, items.indexOf(settings.language)) {
            settings.language = items[it]
        }
    }

    private fun choose(
        @StringRes title: Int,
        labels: List<Int>,
        checked: Int,
        onChosen: (Int) -> Unit,
    ) = chooseText(title, labels.map { getString(it) }, checked, onChosen)

    private fun chooseText(
        @StringRes title: Int,
        labels: List<String>,
        checked: Int,
        onChosen: (Int) -> Unit,
    ) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                onChosen(which)
                refresh()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun editBaseUrl(settings: VoiceSettings) {
        val input = editText(InputType.TYPE_TEXT_VARIATION_URI).apply {
            setHint(R.string.voice_base_url_hint)
            setText(settings.baseUrl)
        }
        val help = if (settings.format == VoiceApiFormat.DashScope) {
            R.string.voice_base_url_help_dashscope
        } else {
            R.string.voice_base_url_help
        }
        editDialog(R.string.voice_base_url, help, input) {
            val typed = input.text.toString().trim()
            val url = if (typed.isEmpty()) {
                settings.provider.defaultBaseUrl
            } else {
                VoiceEndpoint.normalizeBaseUrl(typed)
            }
            if (url == null) {
                toast(R.string.voice_err_invalid_endpoint)
            } else {
                changeTarget(settings) { settings.baseUrl = url }
            }
        }.show()
    }

    private fun editModel(settings: VoiceSettings) {
        val input = editText(InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply {
            setHint(R.string.voice_model_hint)
            setText(settings.model)
        }
        editDialog(R.string.voice_model, null, input) {
            settings.model = input.text.toString().trim().ifEmpty { settings.provider.defaultModel }
        }.show()
    }

    /** The stored key is never put back on screen. */
    private fun editApiKey(settings: VoiceSettings) {
        val input = editText(InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            setHint(
                if (settings.apiKey.isEmpty()) R.string.voice_api_key_hint
                else R.string.voice_api_key_keep_hint
            )
        }
        val help = when (settings.provider) {
            VoiceProvider.MiMo -> R.string.voice_api_key_help_mimo
            VoiceProvider.OpenAiCompatible, VoiceProvider.Custom -> null
        }
        val builder = editDialog(R.string.voice_api_key, help, input) {
            val key = input.text.toString().trim()
            when {
                key.isEmpty() -> {}
                VoiceAsrConfig.isValidApiKey(key) -> settings.apiKey = key
                else -> toast(R.string.voice_err_invalid_api_key)
            }
        }
        if (settings.apiKey.isNotEmpty()) {
            builder.setNeutralButton(R.string.voice_api_key_clear) { _, _ ->
                settings.apiKey = ""
                refresh()
            }
        }
        builder.show().window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /** Consent is tied to the host, so moving to another one turns voice input off. */
    private fun changeTarget(settings: VoiceSettings, change: () -> Unit) {
        val wasEnabled = settings.isEnabled()
        change()
        if (wasEnabled && !settings.isEnabled()) toast(R.string.voice_host_changed)
    }

    private fun editText(inputTypeFlags: Int) = EditText(requireContext()).apply {
        inputType = InputType.TYPE_CLASS_TEXT or inputTypeFlags
        imeOptions = EditorInfo.IME_ACTION_DONE
        isSingleLine = true
    }

    private fun editDialog(
        @StringRes title: Int,
        @StringRes help: Int?,
        input: EditText,
        onSave: () -> Unit,
    ): AlertDialog.Builder {
        val ctx = requireContext()
        val container = FrameLayout(ctx).apply {
            setPadding(ctx.dp(20), ctx.dp(8), ctx.dp(20), 0)
            addView(
                input,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return AlertDialog.Builder(ctx)
            .setTitle(title)
            .apply { if (help != null) setMessage(help) }
            .setView(container)
            .setPositiveButton(R.string.voice_save) { _, _ ->
                onSave()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
    }

    /** Lists the service's models so the name does not have to be typed. */
    private fun fetchModels(settings: VoiceSettings) {
        val config = settings.config()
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
            // The list belongs to the service it was requested from.
            val current = settings.config()
            if (current.provider != config.provider || current.baseUrl != config.baseUrl) return@launch
            if (models.isEmpty()) {
                AlertDialog.Builder(ctx)
                    .setTitle(R.string.voice_fetch_models)
                    .setMessage(failure ?: getString(R.string.voice_fetch_models_empty))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            chooseText(R.string.voice_fetch_models_choose, models, models.indexOf(settings.model)) {
                settings.model = models[it]
            }
        }
    }

    /** Sends one second of silence, never microphone audio. */
    private fun testConnection(config: VoiceAsrConfig) {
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

    private fun openAppDetails() {
        val ctx = context ?: return
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", ctx.packageName, null)
            )
        )
    }

    private fun toast(@StringRes text: Int) {
        context?.let { Toast.makeText(it, text, Toast.LENGTH_SHORT).show() }
    }

    private val VoiceProvider.labelRes: Int
        get() = when (this) {
            VoiceProvider.MiMo -> R.string.voice_provider_mimo
            VoiceProvider.OpenAiCompatible -> R.string.voice_provider_openai
            VoiceProvider.Custom -> R.string.voice_provider_custom
        }

    private val VoiceApiFormat.labelRes: Int
        get() = when (this) {
            VoiceApiFormat.Transcription -> R.string.voice_format_transcription
            VoiceApiFormat.ChatAudio -> R.string.voice_format_chat_audio
            VoiceApiFormat.DashScope -> R.string.voice_format_dashscope
        }

    private val VoiceLanguage.labelRes: Int
        get() = when (this) {
            VoiceLanguage.Auto -> R.string.voice_language_auto
            VoiceLanguage.Chinese -> R.string.voice_language_zh
            VoiceLanguage.English -> R.string.voice_language_en
        }
}
