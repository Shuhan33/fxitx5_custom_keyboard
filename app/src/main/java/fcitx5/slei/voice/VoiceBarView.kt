/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.voice

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp
import kotlin.math.sqrt

/** Shown in place of the candidate bar while voice input is active. Created on first use. */
@SuppressLint("ViewConstructor")
class VoiceBarView(
    context: Context,
    theme: Theme,
    private val onDismiss: () -> Unit,
    private val onOpenSettings: () -> Unit,
) : LinearLayout(context) {

    private val normalColor = theme.keyTextColor
    // Follows the keyboard theme, which can differ from the system light/dark mode.
    private val warningColor = if (theme.isDark) 0xFFFF453A.toInt() else 0xFFFF3B30.toInt()

    private val levelView = VoiceLevelView(context, normalColor)

    private val label = TextView(context).apply {
        textSize = 14f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private val closeButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_baseline_close_24)
        setColorFilter(theme.altKeyTextColor)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = context.getString(R.string.voice_cancel)
        setOnClickListener { onDismiss() }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), 0, 0, 0)
        // Swallow touches so nothing underneath reacts.
        isClickable = true
        addView(levelView, LinearLayout.LayoutParams(dp(36), dp(24)).apply { marginEnd = dp(10) })
        addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(closeButton, LinearLayout.LayoutParams(dp(44), ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun render(state: VoiceBarState) {
        val warning = state is VoiceBarState.ReleaseToCancel || state is VoiceBarState.Error
        label.setTextColor(if (warning) warningColor else normalColor)
        levelView.visibility =
            if (state is VoiceBarState.Listening || state is VoiceBarState.ReleaseToCancel) VISIBLE else GONE
        if (state is VoiceBarState.Preparing) levelView.reset()
        val opensSettings = state is VoiceBarState.Error && state.error.fixableInSettings
        val text = context.getString(textFor(state))
        label.text =
            if (opensSettings) context.getString(R.string.voice_bar_open_settings, text) else text
        label.setOnClickListener(if (opensSettings) View.OnClickListener { onOpenSettings() } else null)
        label.isClickable = opensSettings
    }

    fun setLevel(rms: Int) = levelView.push(rms)

    @StringRes
    private fun textFor(state: VoiceBarState): Int = when (state) {
        VoiceBarState.Hidden -> R.string.voice_bar_cancelled
        VoiceBarState.Preparing -> R.string.voice_bar_preparing
        VoiceBarState.Listening -> R.string.voice_bar_listening
        VoiceBarState.ReleaseToCancel -> R.string.voice_bar_release_to_cancel
        VoiceBarState.Recognizing -> R.string.voice_bar_recognizing
        VoiceBarState.Cancelled -> R.string.voice_bar_cancelled
        is VoiceBarState.Error -> state.error.messageRes
    }
}

/** A few bars that follow the microphone level. */
private class VoiceLevelView(context: Context, lineColor: Int) : View(context) {
    private val levels = FloatArray(BAR_COUNT)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(3).toFloat()
    }

    fun push(rms: Int) {
        levels.copyInto(levels, destinationOffset = 0, startIndex = 1)
        levels[levels.lastIndex] = sqrt((rms / FULL_SCALE_RMS).coerceIn(0f, 1f))
        invalidate()
    }

    fun reset() {
        levels.fill(0f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val step = width.toFloat() / BAR_COUNT
        val usable = height - paint.strokeWidth
        for (i in levels.indices) {
            val x = step * (i + 0.5f)
            val half = usable * levels[i] / 2f
            canvas.drawLine(x, height / 2f - half, x, height / 2f + half + 0.1f, paint)
        }
    }

    companion object {
        private const val BAR_COUNT = 6
        private const val FULL_SCALE_RMS = 3500f
    }
}

@get:StringRes
val VoiceError.messageRes: Int
    get() = when (this) {
        VoiceError.SensitiveField -> R.string.voice_err_sensitive_field
        VoiceError.DeviceLocked -> R.string.voice_err_device_locked
        VoiceError.Composing -> R.string.voice_err_composing
        VoiceError.NotEnabled -> R.string.voice_err_not_enabled
        VoiceError.AllPaused -> R.string.voice_err_all_paused
        VoiceError.InvalidEndpoint -> R.string.voice_err_invalid_endpoint
        VoiceError.MissingModel -> R.string.voice_err_missing_model
        VoiceError.MissingApiKey -> R.string.voice_err_missing_api_key
        VoiceError.InvalidApiKey -> R.string.voice_err_invalid_api_key
        VoiceError.NoMicrophonePermission -> R.string.voice_err_no_microphone_permission
        VoiceError.MicrophoneUnavailable -> R.string.voice_err_microphone_unavailable
        VoiceError.TooShort -> R.string.voice_err_too_short
        VoiceError.NoSound -> R.string.voice_err_no_sound
        VoiceError.NoSpeech -> R.string.voice_err_no_speech
        VoiceError.Network -> R.string.voice_err_network
        VoiceError.Timeout -> R.string.voice_err_timeout
        VoiceError.Tls -> R.string.voice_err_tls
        VoiceError.Unauthorized -> R.string.voice_err_unauthorized
        VoiceError.InsufficientBalance -> R.string.voice_err_insufficient_balance
        VoiceError.Forbidden -> R.string.voice_err_forbidden
        VoiceError.NotFound -> R.string.voice_err_not_found
        VoiceError.TooLarge -> R.string.voice_err_too_large
        VoiceError.RateLimited -> R.string.voice_err_rate_limited
        VoiceError.ContentFiltered -> R.string.voice_err_content_filtered
        VoiceError.BadRequest -> R.string.voice_err_bad_request
        VoiceError.ServerError -> R.string.voice_err_server
        VoiceError.BadResponse -> R.string.voice_err_bad_response
    }
