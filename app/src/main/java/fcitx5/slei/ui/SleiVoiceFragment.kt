/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import fcitx5.slei.voice.VoiceLanguage
import fcitx5.slei.voice.VoicePause
import fcitx5.slei.voice.VoiceProvider
import fcitx5.slei.voice.VoiceService
import fcitx5.slei.voice.VoiceSettings
import fcitx5.slei.voice.messageRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.voice.VoiceInputAudioCapture
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import java.util.UUID

/** 「语音输入」：开启长按空格说话、管理多个 API 及其调用顺序、设置出错后的处理方式。 */
class SleiVoiceFragment : SleiVoicePreferenceFragment() {
    private var settings: VoiceSettings? = null

    private var enabledSwitch: SwitchPreferenceCompat? = null
    private var microphoneRow: Preference? = null
    private var languageRow: Preference? = null
    private var servicesGroup: PreferenceGroup? = null

    /** Hosts to enable once the microphone permission, the only thing missing, is granted. */
    private var enableAfterPermission: List<String>? = null

    /** Asked once per visit, so declining is not answered with the same question again. */
    private var askedAboutNewHosts = false

    private val microphoneLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val hosts = enableAfterPermission
        enableAfterPermission = null
        when {
            granted -> if (hosts != null) settings?.enable(hosts)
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
                switch(
                    ctx, R.string.voice_drop_full_stop, R.string.voice_drop_full_stop_summary,
                    settings.dropTrailingFullStop
                ) { settings.dropTrailingFullStop = it }
                languageRow = row(ctx, R.string.voice_language) { chooseLanguage(settings) }
                microphoneRow = row(ctx, R.string.voice_microphone_permission) {
                    if (VoiceInputAudioCapture.hasPermission(ctx)) openAppDetails()
                    else microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            addCategory(R.string.voice_category_services) { servicesGroup = this }
            addCategory(R.string.voice_category_pause) {
                switch(
                    ctx, R.string.voice_pause_hourly, R.string.voice_pause_hourly_summary,
                    settings.pausePolicy.hourly
                ) {
                    settings.pausePolicy = settings.pausePolicy.copy(hourly = it)
                    refresh()
                }
                switch(
                    ctx, R.string.voice_pause_daily, R.string.voice_pause_daily_summary,
                    settings.pausePolicy.daily
                ) {
                    settings.pausePolicy = settings.pausePolicy.copy(daily = it)
                    refresh()
                }
                note(ctx, R.string.voice_pause_note_title, R.string.voice_pause_note)
            }
            addCategory(R.string.voice_category_about) {
                note(ctx, R.string.voice_how_to_title, R.string.voice_how_to)
                note(ctx, R.string.voice_privacy_title, R.string.voice_privacy)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        askAboutNewHosts()
    }

    override fun refresh() {
        val ctx = context ?: return
        val settings = settings ?: return
        enabledSwitch?.isChecked = settings.isEnabled()
        languageRow?.setSummary(settings.language.labelRes)
        microphoneRow?.setSummary(
            if (VoiceInputAudioCapture.hasPermission(ctx)) R.string.voice_permission_granted
            else R.string.voice_permission_missing
        )
        servicesGroup?.apply {
            removeAll()
            settings.services.forEachIndexed { index, service ->
                addPreference(Preference(ctx).apply {
                    title = "${index + 1}. ${getString(service.voiceProvider.labelRes)}"
                    summary = describe(settings, service)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        navigateWithAnim(SettingsRoute.SleiVoiceService(service.id))
                        true
                    }
                })
            }
            row(ctx, R.string.voice_service_add) { addService(settings) }
                .setSummary(R.string.voice_service_add_summary)
        }
    }

    private fun describe(settings: VoiceSettings, service: VoiceService): String {
        val config = service.config()
        val problem = config.problem()
        val state = when {
            problem != null -> getString(problem.messageRes)
            settings.isTurnedOn() && !settings.hasConsentFor(config.host) ->
                getString(R.string.voice_service_no_consent)
            else -> when (settings.pauseOf(service.id)) {
                VoicePause.None -> null
                VoicePause.Hour -> getString(R.string.voice_paused_hour)
                VoicePause.Day -> getString(R.string.voice_paused_day)
            }
        }
        val details = listOfNotNull(
            config.model.ifEmpty { null },
            config.host.ifEmpty { null },
            service.keyHint?.let { getString(R.string.voice_key_hint, it) },
        ).joinToString(" · ")
        return listOfNotNull(details.ifEmpty { null }, state).joinToString("\n")
    }

    private fun addService(settings: VoiceSettings) {
        val providers = VoiceProvider.entries
        choose(R.string.voice_service_add, providers.map { getString(it.labelRes) }, -1) { which ->
            val provider = providers[which]
            val services = settings.services
            val service = VoiceService.create(
                id = UUID.randomUUID().toString(),
                provider = provider,
                like = services.lastOrNull { it.voiceProvider == provider },
            )
            settings.services = services + service
            navigateWithAnim(SettingsRoute.SleiVoiceService(service.id))
        }
    }

    private fun requestEnable(settings: VoiceSettings) {
        val hosts = settings.hosts()
        if (hosts.isEmpty()) {
            toast(
                settings.services.firstNotNullOfOrNull { it.config().problem() }?.messageRes
                    ?: R.string.voice_service_none
            )
            return
        }
        askConsent(settings, R.string.voice_enable, hosts)
    }

    /** An API added or moved to a new address is not used until the user agrees to that address. */
    private fun askAboutNewHosts() {
        val settings = settings ?: return
        if (askedAboutNewHosts || !settings.isTurnedOn()) return
        val hosts = settings.hosts().filterNot(settings::hasConsentFor)
        if (hosts.isEmpty()) return
        askedAboutNewHosts = true
        askConsent(settings, R.string.voice_consent_new_host, hosts)
    }

    private fun askConsent(settings: VoiceSettings, @StringRes title: Int, hosts: List<String>) {
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setMessage(getString(R.string.voice_consent, hosts.joinToString("、")))
            .setPositiveButton(R.string.voice_consent_agree) { _, _ ->
                if (VoiceInputAudioCapture.hasPermission(requireContext())) {
                    settings.enable(hosts)
                    refresh()
                } else {
                    enableAfterPermission = hosts
                    microphoneLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseLanguage(settings: VoiceSettings) {
        val items = VoiceLanguage.entries
        choose(
            R.string.voice_language, items.map { getString(it.labelRes) },
            items.indexOf(settings.language)
        ) { settings.language = items[it] }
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

    private val VoiceLanguage.labelRes: Int
        get() = when (this) {
            VoiceLanguage.Auto -> R.string.voice_language_auto
            VoiceLanguage.Chinese -> R.string.voice_language_zh
            VoiceLanguage.English -> R.string.voice_language_en
        }
}
