/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.os.Build
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import fcitx5.slei.suggestions.EmailSuggestionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim

/** 「词库与短语」：决定候选词从哪里来的所有设置。 */
class SleiWordsFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val prefs = AppPrefs.getInstance()
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.settings_section_dictionary) {
                addPreference(R.string.slei_dictionary_manager, R.string.slei_dictionary_manager_summary) {
                    navigateWithAnim(SettingsRoute.PinyinDict(""))
                }
                addManaged(prefs.advanced, prefs.advanced.userHistoryWeightPercent.key)
            }
            addCategory(R.string.settings_section_phrases) {
                addPreference(R.string.slei_personal_phrases, R.string.slei_personal_phrases_summary) {
                    navigateWithAnim(SettingsRoute.PinyinCustomPhrase)
                }
                addPreference(R.string.settings_quickphrase, R.string.settings_quickphrase_summary) {
                    navigateWithAnim(SettingsRoute.QuickPhraseList)
                }
            }
            addCategory(R.string.settings_section_suggestions) {
                addManaged(prefs.keyboard, prefs.keyboard.englishSpellCandidates.key)
                addPreference(EditTextPreference(context).apply {
                    key = EmailSuggestionManager.PREF_DOMAINS
                    setTitle(R.string.slei_email_domains)
                    dialogTitle = title
                    setDefaultValue(EmailSuggestionManager.DEFAULT_DOMAINS)
                    summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
                    setOnBindEditTextListener { editText ->
                        editText.isSingleLine = false
                        editText.minLines = 2
                    }
                })
                addPreference(R.string.slei_learned_emails, R.string.slei_learned_emails_managed_in_privacy) {
                    navigateWithAnim(SettingsRoute.SleiPrivacy)
                }
            }
        }
    }

    private fun PreferenceGroup.addManaged(provider: ManagedPreferenceProvider, key: String) {
        val row: Preference = provider.managedPreferencesUi.first { it.key == key }.createUi(context)
        addPreference(row)
    }

    override fun onStop() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            lifecycleScope.launch(Dispatchers.IO) { AppPrefs.getInstance().syncToDeviceEncryptedStorage() }
        }
        super.onStop()
    }
}
