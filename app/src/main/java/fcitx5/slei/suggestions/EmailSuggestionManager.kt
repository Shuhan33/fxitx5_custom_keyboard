/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.suggestions

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.utils.isUserLocked

data class EmailSuggestion(val label: String, val commitSuffix: String)

object EmailSuggestionManager {
    const val PREF_DOMAINS = "slei_email_suggestion_domains"
    const val DEFAULT_DOMAINS = "hotmail.com, qq.com, 163.com, gmail.com, outlook.com"

    /** Learned addresses and the learning switch live in their own file, which backups exclude. */
    const val LEARNED_PREFS_FILE = "slei_learned_emails"
    const val PREF_LEARNING_ENABLED = "slei_email_learning_enabled"

    private const val KEY_EMAILS = "emails"
    private const val KEY_MIGRATED = "migrated_from_default_prefs"
    private const val LEGACY_KEY = "slei_learned_email_addresses"

    private val completeEmail = Regex(
        "[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\\.[A-Za-z]{2,}"
    )
    private val emailPrefix = Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9.-]*$")

    fun suggestions(context: Context, textBeforeCursor: String): List<EmailSuggestion> {
        // Locked (before first unlock): no learning, no reading of credential-encrypted prefs.
        if (context.isUserLocked) return emptyList()
        rememberCompletedEmails(context, textBeforeCursor)
        val token = emailPrefix.find(textBeforeCursor.takeLast(160))?.value ?: return emptyList()
        val at = token.lastIndexOf('@')
        if (at <= 0) return emptyList()
        val typedDomain = token.substring(at + 1)
        val learned = learnedEmails(context)
            .asSequence()
            .filter { it.startsWith(token, ignoreCase = true) && it.length > token.length }
            .map { EmailSuggestion(it, it.substring(token.length)) }
        val domains = configuredDomains(context)
            .asSequence()
            .filter { it.startsWith(typedDomain, ignoreCase = true) && it.length > typedDomain.length }
            .map { EmailSuggestion(it, it.substring(typedDomain.length)) }
        return (learned + domains)
            .distinctBy { it.label.lowercase() }
            .take(MAX_SUGGESTIONS)
            .toList()
    }

    fun hasActivePrefix(textBeforeCursor: String): Boolean =
        emailPrefix.containsMatchIn(textBeforeCursor.takeLast(160))

    fun configuredDomains(context: Context): List<String> {
        if (context.isUserLocked) return emptyList()
        val raw = PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_DOMAINS, DEFAULT_DOMAINS)
            .orEmpty()
        return raw.split(',', '，', '\n', ';', '；')
            .map { it.trim().removePrefix("@") }
            .filter { DOMAIN.matches(it) }
            .distinctBy { it.lowercase() }
            .take(MAX_DOMAINS)
    }

    /** Learned addresses, newest first. Empty while learning is off or the device is locked. */
    fun learnedEmails(context: Context): List<String> {
        if (!isLearningEnabled(context)) return emptyList()
        val prefs = learnedPrefs(context) ?: return emptyList()
        return readList(prefs).asReversed()
    }

    /**
     * Every stored learned address, newest first, whether or not learning is switched on. Used by the
     * privacy page so stored data stays visible and deletable after learning is turned off.
     */
    fun storedEmails(context: Context): List<String> {
        val prefs = learnedPrefs(context) ?: return emptyList()
        return readList(prefs).asReversed()
    }

    /** Whether typed complete addresses are remembered. Defaults to on. */
    fun isLearningEnabled(context: Context): Boolean =
        learnedPrefs(context)?.getBoolean(PREF_LEARNING_ENABLED, true) ?: false

    fun setLearningEnabled(context: Context, enabled: Boolean) {
        learnedPrefs(context)?.edit()?.putBoolean(PREF_LEARNING_ENABLED, enabled)?.apply()
    }

    /** Remove one learned address. Other learned addresses and the learning switch are kept. */
    fun forgetEmail(context: Context, email: String) {
        val prefs = learnedPrefs(context) ?: return
        writeList(prefs, readList(prefs).filterNot { it == email })
    }

    /** Remove every learned address. The learning switch is kept. */
    fun clearLearned(context: Context) {
        learnedPrefs(context)?.edit()?.remove(KEY_EMAILS)?.apply()
    }

    private fun rememberCompletedEmails(context: Context, text: String) {
        if (!isLearningEnabled(context)) return
        val found = completeEmail.findAll(text.takeLast(320)).map { it.value }.distinct().toList()
        if (found.isEmpty()) return
        val prefs = learnedPrefs(context) ?: return
        val existing = readList(prefs)
        // Newest last: a re-typed address moves to the end, so the oldest entries are evicted first.
        val merged = (existing.filterNot { it in found } + found).takeLast(MAX_LEARNED_EMAILS)
        if (merged == existing) return
        writeList(prefs, merged)
    }

    /**
     * The dedicated prefs file, or null while the user is locked (credential-encrypted storage is
     * unavailable). The first access migrates the old default-prefs set once.
     */
    private fun learnedPrefs(context: Context): SharedPreferences? {
        if (context.isUserLocked) return null
        val prefs = context.applicationContext
            .getSharedPreferences(LEARNED_PREFS_FILE, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_MIGRATED, false)) migrateLegacy(context, prefs)
        return prefs
    }

    private fun migrateLegacy(context: Context, prefs: SharedPreferences) {
        val legacy = PreferenceManager.getDefaultSharedPreferences(context)
        val oldSet = legacy.getStringSet(LEGACY_KEY, null)
        if (!oldSet.isNullOrEmpty()) {
            // The legacy set has no order. Its entries are adopted as the oldest, sorted.
            writeList(prefs, (oldSet.sorted() + readList(prefs)).distinct().takeLast(MAX_LEARNED_EMAILS))
        }
        legacy.edit().remove(LEGACY_KEY).apply()
        prefs.edit().putBoolean(KEY_MIGRATED, true).apply()
    }

    /** Stored oldest first, newline-separated. */
    private fun readList(prefs: SharedPreferences): List<String> =
        prefs.getString(KEY_EMAILS, null).orEmpty().split('\n').filter { it.isNotBlank() }

    private fun writeList(prefs: SharedPreferences, emails: List<String>) {
        prefs.edit().putString(KEY_EMAILS, emails.joinToString("\n")).apply()
    }

    private const val MAX_DOMAINS = 30
    private const val MAX_LEARNED_EMAILS = 50
    private const val MAX_SUGGESTIONS = 8
    private val DOMAIN = Regex("(?i)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,}")
}
