package org.fcitx.fcitx5.android.clipboardsync

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.utils.userManager

/**
 * Storage for clipboard-sync credentials and clipboard-derived sync state.
 *
 * These keys used to live in the default SharedPreferences, which cloud backup and device transfer include.
 * They now live in [FILE_NAME], which the backup rules exclude. [get] migrates legacy values out of the
 * default file once, then always returns the private file. It returns null while credential storage is locked.
 */
object ClipboardSyncPrivatePrefs {
    private const val TAG = "FcitxClipboardSyncPrefs"
    const val FILE_NAME = "clipboard_sync_private"
    private const val MIGRATED_MARKER = "private_store_migrated_v1"

    /** Keys that must not be stored in the default (backed-up) SharedPreferences. */
    val MOVED_KEYS: Set<String> = setOf(
        // Active-profile mirror read by MainService
        "username",
        "password",
        // Per-profile credentials
        "username_syncclipboard",
        "username_oneclip",
        "username_clipcascade",
        "username_custom",
        "password_syncclipboard",
        "password_oneclip",
        "password_clipcascade",
        "password_custom",
        // Marker for the legacy credential migration in the settings screen
        "credential_migration_version",
        // Clipboard content and sync state
        "pending_uploads",
        "remote_revisions",
        "last_synced_content",
        "suppressed_remote_items",
        "recent_uploaded_files",
        "screenshot_sync_handled_items"
    )

    private val lock = Any()

    @Volatile
    private var migrated = false

    /** Returns the private store, or null while credential storage is locked (before first unlock). */
    fun get(context: Context): SharedPreferences? {
        if (!isCredentialStorageUnlocked(context)) return null
        val target = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        if (!migrated) {
            synchronized(lock) {
                if (!migrated) {
                    runCatching { migrateFromDefault(context, target) }
                        .onSuccess { migrated = true }
                        .onFailure { Log.w(TAG, "Clipboard sync private prefs migration failed; will retry", it) }
                }
            }
        }
        return target
    }

    private fun isCredentialStorageUnlocked(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
        return context.userManager.isUserUnlocked
    }

    /**
     * Copies moved keys into [target], commits, then removes them from the default file.
     * Idempotent: a partial earlier run is completed because keys already in [target] are not overwritten.
     */
    private fun migrateFromDefault(context: Context, target: SharedPreferences) {
        if (target.getBoolean(MIGRATED_MARKER, false)) return
        val source = PreferenceManager.getDefaultSharedPreferences(context)
        val legacy = source.all.filterKeys { it in MOVED_KEYS }
        if (legacy.isNotEmpty()) {
            val copy = target.edit()
            legacy.forEach { (key, value) ->
                // Not carried over: queued uploads from before this build may contain sensitive text. Still removed below.
                if (key == "pending_uploads") return@forEach
                if (target.contains(key)) return@forEach
                when (value) {
                    is String -> copy.putString(key, value)
                    is Boolean -> copy.putBoolean(key, value)
                    is Int -> copy.putInt(key, value)
                    is Long -> copy.putLong(key, value)
                    is Float -> copy.putFloat(key, value)
                    is Set<*> -> copy.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                }
            }
            check(copy.commit()) { "copying clipboard sync keys to private prefs failed" }
            // Remove legacy copies only after the private copy is committed.
            val removal = source.edit()
            legacy.keys.forEach { removal.remove(it) }
            check(removal.commit()) { "removing legacy clipboard sync keys failed" }
            Log.i(TAG, "Moved ${legacy.size} clipboard sync keys out of default preferences")
        }
        check(target.edit().putBoolean(MIGRATED_MARKER, true).commit()) { "marking migration done failed" }
    }
}
