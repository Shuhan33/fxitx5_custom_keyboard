/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import splitties.dimensions.dp

/** A preference that draws its own background. */
interface UncardedPreference

/**
 * Draws settings rows as cards like current Android settings: large corners at both ends of a
 * group, small ones and a narrow gap between its rows.
 */
@SuppressLint("RestrictedApi")
class SettingsCardDecoration(context: Context) : RecyclerView.ItemDecoration() {
    private val gap = context.dp(2)
    private val outer = context.dp(20).toFloat()
    private val inner = context.dp(4).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.apple_card) }
    private val rect = RectF()
    private val path = Path()
    private val radii = FloatArray(8)

    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.settings_icon_container)
    }
    private var flashed: Preference? = null
    private var animator: ValueAnimator? = null

    /** Marks the row a search result pointed to, then lets it fade back to a normal card. */
    fun flash(list: RecyclerView, preference: Preference) {
        stop()
        flashed = preference
        flashPaint.alpha = 255
        animator = ValueAnimator.ofInt(255, 0).apply {
            startDelay = 900
            duration = 900
            addUpdateListener {
                flashPaint.alpha = it.animatedValue as Int
                list.invalidate()
            }
            start()
        }
    }

    fun stop() {
        animator?.cancel()
        animator = null
        flashed = null
    }

    override fun getItemOffsets(
        outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State
    ) {
        outRect.set(0, 0, 0, gap)
    }

    override fun onDraw(canvas: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(child)
            if (position == RecyclerView.NO_POSITION || !adapter.isCard(position)) continue
            val top = if (adapter.isCard(position - 1)) inner else outer
            val bottom = if (adapter.isCard(position + 1)) inner else outer
            radii.fill(top, 0, 4)
            radii.fill(bottom, 4, 8)
            rect.set(
                child.left.toFloat(),
                child.top + child.translationY,
                child.right.toFloat(),
                child.bottom + child.translationY
            )
            path.rewind()
            path.addRoundRect(rect, radii, Path.Direction.CW)
            canvas.drawPath(path, paint)
            if (flashed != null && adapter.getItem(position) === flashed) canvas.drawPath(path, flashPaint)
        }
    }

    private fun PreferenceGroupAdapter.isCard(position: Int): Boolean {
        if (position !in 0 until itemCount) return false
        val preference = getItem(position) ?: return false
        return preference !is PreferenceCategory && preference !is UncardedPreference
    }

    companion object {
        /** For preference pages that do not extend PaddingPreferenceFragment. */
        fun install(fragment: PreferenceFragmentCompat) {
            val list = fragment.listView
            val margin = list.context.dp(16)
            list.setPadding(margin, 0, margin, margin)
            list.clipToPadding = false
            list.addItemDecoration(SettingsCardDecoration(list.context))
            fragment.setDivider(null)
            fragment.preferenceScreen?.let(::alignTitles)
        }

        /** Lines up titles: space for an icon is only kept in groups that have icons. */
        fun alignTitles(group: PreferenceGroup) {
            val children = (0 until group.preferenceCount).map(group::getPreference)
            val hasIcons = children.any { it !is PreferenceGroup && it.icon != null }
            children.forEach { child ->
                if (child is PreferenceGroup || !hasIcons) child.dropIconSpace()
                if (child is PreferenceGroup) alignTitles(child)
            }
        }

        private fun Preference.dropIconSpace() {
            if (isIconSpaceReserved) isIconSpaceReserved = false
        }
    }
}
