/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.isVisible
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import splitties.dimensions.dp

/** What one API card shows. */
data class VoiceServiceCard(
    val id: String,
    val title: String,
    /** The API the next recording goes to first. */
    val current: Boolean,
    val details: String,
    /** Coloured lines below the details, may be empty. */
    val status: CharSequence,
    val enabled: Boolean,
    val testing: Boolean,
)

/** The configured APIs as cards that are dragged into calling order. */
class VoiceServicesPreference(context: Context, private val listener: Listener) :
    Preference(context), UncardedPreference {

    interface Listener {
        fun onOpen(id: String)
        fun onEnabledChanged(id: String, enabled: Boolean)
        fun onTest(id: String)

        /** Called once per drag, when the card is dropped. */
        fun onReordered(ids: List<String>)
    }

    private val adapter = CardAdapter()

    private val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
        ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
    ) {
        override fun onMove(
            recyclerView: RecyclerView,
            viewHolder: RecyclerView.ViewHolder,
            target: RecyclerView.ViewHolder,
        ): Boolean {
            adapter.move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            return true
        }

        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

        override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
            super.onSelectedChanged(viewHolder, actionState)
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                adapter.dragging = true
                viewHolder?.itemView?.alpha = 0.85f
            }
        }

        override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
            super.clearView(recyclerView, viewHolder)
            viewHolder.itemView.alpha = 1f
            adapter.dragging = false
            // The list may still be laying out, and the listener shows the cards again.
            recyclerView.post { listener.onReordered(adapter.cards.map { it.id }) }
        }
    })

    init {
        layoutResource = R.layout.preference_voice_services
        isSelectable = false
        isPersistent = false
    }

    fun show(cards: List<VoiceServiceCard>) = adapter.show(cards)

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val list = holder.findViewById(R.id.voice_services) as RecyclerView
        if (list.adapter === adapter) return
        list.layoutManager = LinearLayoutManager(context)
        list.adapter = adapter
        touchHelper.attachToRecyclerView(list)
    }

    private inner class CardAdapter : RecyclerView.Adapter<CardHolder>() {
        val cards = mutableListOf<VoiceServiceCard>()
        var dragging = false

        @SuppressLint("NotifyDataSetChanged")
        fun show(value: List<VoiceServiceCard>) {
            // The order under the finger wins; dropping the card shows the stored state again.
            if (dragging || cards == value) return
            cards.clear()
            cards.addAll(value)
            notifyDataSetChanged()
        }

        fun move(from: Int, to: Int) {
            if (from !in cards.indices || to !in cards.indices) return
            cards.add(to, cards.removeAt(from))
            notifyItemMoved(from, to)
        }

        override fun getItemCount() = cards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = CardHolder(parent.context)

        override fun onBindViewHolder(holder: CardHolder, position: Int) = holder.bind(cards[position])
    }

    @SuppressLint("ClickableViewAccessibility")
    private inner class CardHolder(ctx: Context) : RecyclerView.ViewHolder(LinearLayout(ctx)) {
        private val blue = ctx.getColor(R.color.apple_blue)
        private val secondary = ctx.getColor(R.color.apple_secondary_label)

        private val title = TextView(ctx).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ctx.getColor(R.color.apple_label))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val badge = TextView(ctx).apply {
            setText(R.string.voice_service_current)
            textSize = 11f
            setTextColor(blue)
            background = rounded(ctx, (blue and 0xFFFFFF) or 0x26000000, 10)
            setPadding(ctx.dp(8), ctx.dp(2), ctx.dp(8), ctx.dp(2))
        }
        private val details = TextView(ctx).apply {
            textSize = 13f
            setTextColor(secondary)
        }
        private val status = TextView(ctx).apply {
            textSize = 13f
            setTextColor(secondary)
        }
        private val switch = SwitchCompat(ctx).apply {
            contentDescription = ctx.getString(R.string.voice_service_enabled)
            minimumHeight = ctx.dp(44)
        }
        private val test = TextView(ctx).apply {
            setText(R.string.voice_service_verify)
            textSize = 14f
            setTextColor(blue)
            gravity = Gravity.CENTER
            minimumHeight = ctx.dp(44)
            minimumWidth = ctx.dp(52)
        }
        private val handle = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_baseline_drag_handle_24)
            imageTintList = ColorStateList.valueOf(secondary)
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = ctx.getString(R.string.voice_service_drag)
        }

        init {
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    setMargins(0, ctx.dp(2), 0, ctx.dp(6))
                }
                background = RippleDrawable(
                    ColorStateList.valueOf(0x22888888),
                    rounded(ctx, ctx.getColor(R.color.apple_card), 20),
                    null
                )
                clipToOutline = true
                addView(handle, LinearLayout.LayoutParams(ctx.dp(44), MATCH_PARENT))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, ctx.dp(12), ctx.dp(8), ctx.dp(12))
                    addView(LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        // The title gives way so that the badge is never cut off.
                        addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                            marginStart = ctx.dp(8)
                        })
                    })
                    addView(details, spaced(ctx))
                    addView(status, spaced(ctx))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, ctx.dp(4), ctx.dp(12), ctx.dp(4))
                    addView(switch, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                    addView(test, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
                })
                setOnClickListener { id()?.let(listener::onOpen) }
            }
            handle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) touchHelper.startDrag(this)
                false
            }
            test.setOnClickListener { id()?.let(listener::onTest) }
        }

        private fun id(): String? = adapter.cards.getOrNull(bindingAdapterPosition)?.id

        fun bind(card: VoiceServiceCard) {
            title.text = card.title
            badge.isVisible = card.current
            details.text = card.details
            details.isVisible = card.details.isNotEmpty()
            status.text = card.status
            status.isVisible = card.status.isNotEmpty()
            switch.setOnCheckedChangeListener(null)
            switch.isChecked = card.enabled
            switch.setOnCheckedChangeListener { _, checked ->
                id()?.let { listener.onEnabledChanged(it, checked) }
            }
            test.isEnabled = !card.testing
            test.alpha = if (card.testing) 0.4f else 1f
            title.alpha = if (card.enabled) 1f else 0.5f
        }
    }

    private fun spaced(ctx: Context) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        topMargin = ctx.dp(3)
    }

    private fun rounded(ctx: Context, color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = ctx.dp(radiusDp).toFloat()
    }
}
