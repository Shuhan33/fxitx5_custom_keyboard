/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R

/** Sliders inside a settings row, so that a value changes without opening a dialog. */
object SettingsSlider {
    class Bar(
        val label: String,
        val maxProgress: Int,
        val progress: Int,
        val textFor: (Int) -> String,
        /** Called when the finger is lifted, because each change can rebuild the keyboard. */
        val onCommit: (Int) -> Unit,
    )

    fun prepare(holder: PreferenceViewHolder, count: Int) {
        val rows = holder.findViewById(R.id.slider_rows) as ViewGroup
        while (rows.childCount < count) {
            LayoutInflater.from(rows.context).inflate(R.layout.preference_slider_row, rows, true)
        }
        // Rows share the preference title, so clicking the card itself does nothing.
        holder.itemView.isClickable = false
    }

    fun bind(
        holder: PreferenceViewHolder, enabled: Boolean, isDefault: Boolean, onReset: () -> Unit, bars: List<Bar>
    ) {
        holder.findViewById(R.id.slider_reset).apply {
            isVisible = enabled && !isDefault
            setOnClickListener { onReset() }
        }
        val rows = holder.findViewById(R.id.slider_rows) as ViewGroup
        bars.forEachIndexed { index, bar ->
            val row = rows.getChildAt(index)
            row.alpha = if (enabled) 1f else 0.4f
            row.findViewById<TextView>(R.id.slider_label).apply {
                text = bar.label
                isVisible = bar.label.isNotEmpty()
            }
            val value = row.findViewById<TextView>(R.id.slider_value)
            value.text = bar.textFor(bar.progress)
            row.findViewById<SeekBar>(R.id.slider_bar).apply {
                setOnSeekBarChangeListener(null)
                max = bar.maxProgress
                progress = bar.progress
                isEnabled = enabled
                contentDescription = bar.label.ifEmpty { null }
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    private var tracking = false

                    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                        value.text = bar.textFor(progress)
                        // Screen readers and hardware keys change the value without a touch.
                        if (fromUser && !tracking) bar.onCommit(progress)
                    }

                    override fun onStartTrackingTouch(seekBar: SeekBar) {
                        tracking = true
                    }

                    override fun onStopTrackingTouch(seekBar: SeekBar) {
                        tracking = false
                        bar.onCommit(seekBar.progress)
                    }
                })
            }
        }
    }
}
