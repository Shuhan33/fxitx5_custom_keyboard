/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.suggestions

import android.content.Context
import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.utils.isUserLocked

data class EmailSuggestion(
    val label: String,
    val commitSuffix: String,
    /** Number of ASCII characters before the cursor to replace when a full address is selected. */
    val replaceLength: Int = 0,
)

object EmailSuggestionManager {
    const val PREF_DOMAINS = "slei_email_suggestion_domains"
    const val DEFAULT_DOMAINS = "hotmail.com, qq.com, 163.com, gmail.com, outlook.com"

    /** Learned addresses and the learning switch live in their own file, which backups exclude. */
    const val LEARNED_PREFS_FILE = "slei_learned_emails"
    const val PREF_LEARNING_ENABLED = "slei_email_learning_enabled"

    private const val KEY_EMAILS = "emails"
    private const val KEY_MIGRATED = "migrated_from_default_prefs"
    private const val KEY_CLEANUP_MIGRATED = "email_list_cleanup_v1"
    private const val LEGACY_KEY = "slei_learned_email_addresses"

    private val completeEmail = Regex(
        "[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?\\.[A-Za-z]{2,}"
    )
    private val finishedEmail = Regex("""${completeEmail.pattern}(?=\s|[,;，；。)>"'])""")
    private val emailPrefix = Regex("[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9.-]*$")
    private val localPart = Regex("[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*")
    private val emailDomainLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private val commonGenericTlds = setOf(
        "com", "net", "org", "edu", "gov", "mil", "int", "info", "biz", "io", "ai", "app",
        "dev", "me", "co", "cn", "uk", "ca", "us", "jp", "de", "fr", "au", "nz", "kr",
        "tw", "hk", "sg", "in", "ru", "br", "es", "it", "nl", "se", "ch", "eu", "xyz",
        "online", "site", "top", "tech", "store", "cloud", "email", "mail", "live",
    )

    fun suggestions(
        context: Context,
        textBeforeCursor: String,
        committedTextForLearning: String = textBeforeCursor,
        minimumLocalPartLength: Int = 3,
        allowLocalPartSuggestions: Boolean = true,
    ): List<EmailSuggestion> {
        // Locked (before first unlock): no learning, no reading of credential-encrypted prefs.
        if (context.isUserLocked) return emptyList()
        rememberCompletedEmails(context, committedTextForLearning)
        val tail = textBeforeCursor.takeLast(160)
        val token = emailPrefix.find(tail)?.value
        if (token != null) {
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

        if (!allowLocalPartSuggestions) return emptyList()
        val localPartToken = EmailSuggestionRules.localPartTokenBeforeCursor(tail) ?: return emptyList()
        return EmailSuggestionRules.localPartSuggestions(
            learnedEmailsNewestFirst = learnedEmails(context),
            typedToken = localPartToken,
            minimumLength = minimumLocalPartLength,
        )
    }

    /** True when learned address suggestions can be shown under the current learning preference. */
    fun hasLearnedAddresses(context: Context): Boolean = learnedEmails(context).isNotEmpty()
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
        rememberEmails(context, extractFinishedAddresses(text))
    }

    /** Learn terminated addresses plus one valid address ending at the cursor when the session ends. */
    fun learnOnFinish(context: Context, textBeforeCursor: String) {
        if (!isLearningEnabled(context)) return
        val text = textBeforeCursor.takeLast(MAX_EMAIL_CONTEXT_CHARS)
        val found = (extractFinishedAddresses(text) + listOfNotNull(extractTrailingAddress(text))).distinct()
        rememberEmails(context, found)
    }

    private fun rememberEmails(context: Context, found: List<String>) {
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
        if (!prefs.getBoolean(KEY_CLEANUP_MIGRATED, false)) cleanupStoredEmails(prefs)
        return prefs
    }

    private fun cleanupStoredEmails(prefs: SharedPreferences) {
        val existing = readList(prefs)
        val cleaned = cleanupEmails(existing)
        if (cleaned != existing) writeList(prefs, cleaned)
        prefs.edit().putBoolean(KEY_CLEANUP_MIGRATED, true).apply()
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

    internal fun extractFinishedAddresses(text: String): List<String> =
        finishedEmail.findAll(text.takeLast(MAX_EMAIL_CONTEXT_CHARS))
            .map { it.value }
            .filter(::isValidEmail)
            .distinct()
            .toList()

    internal fun extractTrailingAddress(text: String): String? {
        val tail = text.takeLast(MAX_EMAIL_CONTEXT_CHARS)
        return completeEmail.findAll(tail)
            .lastOrNull { it.range.last == tail.lastIndex }
            ?.value
            ?.takeIf(::isValidEmail)
    }

    internal fun isValidEmail(email: String): Boolean {
        val at = email.indexOf('@')
        if (at <= 0 || at != email.lastIndexOf('@')) return false
        val local = email.substring(0, at)
        val domain = email.substring(at + 1)
        if (local.length > 64 || !localPart.matches(local) || local.startsWith('.') || local.endsWith('.') || ".." in local) {
            return false
        }
        if (domain.length > 253) return false
        val labels = domain.split('.')
        if (labels.size < 2 || labels.any { it.length > 63 || !emailDomainLabel.matches(it) }) return false
        val tld = labels.last()
        val validTld = (tld.length == 2 && tld.all { it.isLetter() }) ||
            tld.lowercase() in commonGenericTlds
        if (!validTld) return false
        return labels.none(::hasImmediatelyRepeatedSegment)
    }

    /** Preserve original order while dropping invalid, doubled, and strict same-local domain prefixes. */
    internal fun cleanupEmails(emails: List<String>): List<String> {
        val valid = emails.mapIndexedNotNull { index, email ->
            if (isValidEmail(email)) {
                val at = email.indexOf('@')
                index to (email.substring(0, at) to email.substring(at + 1))
            } else {
                null
            }
        }
        return valid.filter { (index, parts) ->
            valid.none { (otherIndex, otherParts) ->
                index != otherIndex &&
                    parts.first.equals(otherParts.first, ignoreCase = true) &&
                    otherParts.second.length > parts.second.length &&
                    otherParts.second.startsWith(parts.second, ignoreCase = true)
            }
        }.map { (index, _) -> emails[index] }
    }

    private fun hasImmediatelyRepeatedSegment(value: String): Boolean {
        for (segmentLength in 3..(value.length / 2)) {
            for (start in 0..(value.length - 2 * segmentLength)) {
                if (value.regionMatches(start, value, start + segmentLength, segmentLength, ignoreCase = true)) return true
            }
        }
        return false
    }

    private const val MAX_DOMAINS = 30
    private const val MAX_LEARNED_EMAILS = 50
    private const val MAX_SUGGESTIONS = 8
    private const val MAX_EMAIL_CONTEXT_CHARS = 320
    private val DOMAIN = Regex("(?i)[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?\\.[a-z]{2,}")
}
