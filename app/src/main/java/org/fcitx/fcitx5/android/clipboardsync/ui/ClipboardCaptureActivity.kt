package org.fcitx.fcitx5.android.clipboardsync.ui

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Toast
import org.fcitx.fcitx5.android.clipboardsync.MainService
import org.fcitx.fcitx5.android.data.clipboard.ClipboardSensitivity
import org.fcitx.fcitx5.android.R

class ClipboardCaptureActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        var sensitive = false
        val capturedContent = runCatching {
            val clip = clipboardManager.primaryClip ?: return@runCatching null
            if (clip.itemCount == 0) return@runCatching null
            if (ClipboardSensitivity.isSensitive(clip.description)) {
                sensitive = true
                return@runCatching null
            }
            val item = clip.getItemAt(0)
            item.uri?.toString()
                ?: item.text?.toString()?.takeIf { it.isNotEmpty() }
                ?: item.coerceToText(this)?.toString()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

        val messageRes = when {
            sensitive -> R.string.clipboard_sync_capture_sensitive_skipped
            capturedContent.isNullOrBlank() -> R.string.manual_capture_empty
            !MainService.hasConfiguredServer(this) -> R.string.clipboard_sync_server_address_required
            else -> {
                MainService.submitCapturedClipboard(this, capturedContent, "foreground-capture")
                R.string.manual_capture_success
            }
        }
        Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
        finish()
    }
}
