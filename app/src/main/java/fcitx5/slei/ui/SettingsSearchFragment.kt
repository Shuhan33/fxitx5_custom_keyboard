/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Shuhan Lei
 */
package fcitx5.slei.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import fcitx5.slei.ui.charts.dp
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceProvider
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardGroupFragment
import org.fcitx.fcitx5.android.utils.applyNavBarInsetsBottomPadding
import org.fcitx.fcitx5.android.utils.navigateWithAnim

/** Finds pages and single options by name, then opens the page at that option. */
class SettingsSearchFragment : Fragment() {

    private class Entry(val title: String, val place: String, val route: SettingsRoute, val key: String?) {
        fun matches(words: List<String>) =
            words.all { title.contains(it, ignoreCase = true) || place.contains(it, ignoreCase = true) }
    }

    private var index: List<Entry> = emptyList()
    private lateinit var field: EditText

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
        val ctx = requireContext()
        index = buildIndex(ctx)
        val results = ResultAdapter()
        val empty = TextView(ctx).apply {
            textSize = 15f
            setTextColor(ctx.getColor(R.color.apple_secondary_label))
            setPadding(ctx.dp(20), ctx.dp(20), ctx.dp(20), 0)
            isVisible = false
        }
        field = EditText(ctx).apply {
            setHint(R.string.settings_search)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextColor(ctx.getColor(R.color.apple_label))
            setHintTextColor(ctx.getColor(R.color.apple_secondary_label))
            setBackgroundResource(R.drawable.settings_field_background)
            setPadding(ctx.dp(20), 0, ctx.dp(20), 0)
            doAfterTextChanged { text ->
                val query = text.toString().trim()
                val words = query.split(' ', '　').filter { it.isNotEmpty() }
                // Names that contain the words come before places that do.
                val found = if (words.isEmpty()) index.filter { it.key == null } else {
                    index.filter { it.matches(words) }.sortedByDescending { entry ->
                        words.count { entry.title.contains(it, ignoreCase = true) }
                    }
                }
                results.show(found)
                empty.isVisible = found.isEmpty()
                empty.text = getString(R.string.settings_search_empty, query)
            }
        }
        results.show(index.filter { it.key == null })
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ctx.getColor(R.color.apple_grouped_bg))
            addView(field, LinearLayout.LayoutParams(MATCH_PARENT, ctx.dp(52)).apply {
                setMargins(ctx.dp(16), ctx.dp(4), ctx.dp(16), ctx.dp(8))
            })
            addView(empty)
            addView(RecyclerView(ctx).apply {
                layoutManager = LinearLayoutManager(ctx)
                adapter = results
                applyNavBarInsetsBottomPadding()
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        field.requestFocus()
        field.post {
            context?.getSystemService<InputMethodManager>()
                ?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    override fun onStop() {
        context?.getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(field.windowToken, 0)
        super.onStop()
    }

    private fun open(entry: Entry) {
        SettingsHighlight.pendingKey = entry.key
        navigateWithAnim(entry.route)
    }

    private fun buildIndex(ctx: Context): List<Entry> {
        val entries = mutableListOf<Entry>()
        fun page(@StringRes title: Int, @StringRes summary: Int, route: SettingsRoute) {
            entries += Entry(ctx.getString(title), ctx.getString(summary), route, null)
        }
        fun options(provider: ManagedPreferenceProvider, place: (String) -> Pair<Int, SettingsRoute>?) {
            provider.managedPreferencesUi.forEach { ui ->
                val (title, route) = place(ui.key) ?: return@forEach
                val name = ui.createUi(ctx).title?.toString() ?: return@forEach
                entries += Entry(name, ctx.getString(title), route, ui.key)
            }
        }
        page(R.string.settings_ime, R.string.settings_ime_summary, SettingsRoute.InputMethodList)
        page(R.string.settings_words, R.string.settings_words_summary, SettingsRoute.SleiWords)
        page(R.string.voice_title, R.string.settings_voice_summary, SettingsRoute.SleiVoice)
        page(R.string.settings_theme, R.string.settings_theme_summary, SettingsRoute.Theme)
        page(
            R.string.keyboard_category_layout, R.string.settings_layout_summary,
            SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_LAYOUT)
        )
        page(
            R.string.settings_behavior, R.string.settings_behavior_summary,
            SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR)
        )
        page(
            R.string.settings_feedback, R.string.settings_feedback_summary,
            SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_FEEDBACK)
        )
        page(
            R.string.keyboard_category_toolbar, R.string.settings_toolbar_summary,
            SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR)
        )
        page(R.string.clipboard, R.string.settings_clipboard_summary, SettingsRoute.Clipboard)
        page(R.string.emoji_and_symbols, R.string.settings_symbol_summary, SettingsRoute.Symbol)
        page(R.string.settings_stats, R.string.settings_stats_summary, SettingsRoute.SleiData)
        page(R.string.slei_weekly_report, R.string.slei_weekly_report_summary, SettingsRoute.SleiWeeklyReport)
        page(R.string.voice_usage_title, R.string.settings_stats, SettingsRoute.SleiVoiceUsage)
        page(R.string.slei_privacy_title, R.string.settings_privacy_summary, SettingsRoute.SleiPrivacy)
        page(R.string.settings_backup, R.string.settings_backup_summary, SettingsRoute.SleiBackup)
        page(R.string.slei_dictionary_manager, R.string.slei_dictionary_manager_summary, SettingsRoute.PinyinDict(""))
        page(R.string.slei_personal_phrases, R.string.slei_personal_phrases_summary, SettingsRoute.PinyinCustomPhrase)
        page(R.string.settings_quickphrase, R.string.settings_quickphrase_summary, SettingsRoute.QuickPhraseList)
        page(R.string.advanced, R.string.settings_advanced_summary, SettingsRoute.Advanced)
        page(R.string.global_options, R.string.settings_global_summary, SettingsRoute.GlobalConfig)
        page(R.string.addons, R.string.settings_addons_summary, SettingsRoute.AddonList)
        page(R.string.plugins, R.string.settings_section_engine, SettingsRoute.Plugin)
        page(
            R.string.settings_candidates_window, R.string.settings_candidates_window_summary,
            SettingsRoute.CandidatesWindow
        )
        page(
            R.string.settings_editors, R.string.settings_editors_summary,
            SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_EDITORS)
        )
        page(R.string.settings_diagnostics, R.string.slei_performance_detail_summary, SettingsRoute.SleiDiagnostics)
        page(R.string.developer, R.string.settings_developer_summary, SettingsRoute.Developer)
        page(R.string.about, R.string.settings_about_summary, SettingsRoute.About)

        val prefs = AppPrefs.getInstance()
        options(prefs.keyboard) { key ->
            if (key == prefs.keyboard.englishSpellCandidates.key) {
                R.string.settings_words to SettingsRoute.SleiWords
            } else {
                KeyboardGroupFragment.KEYS_BY_GROUP.entries.firstOrNull { key in it.value }?.let {
                    KeyboardGroupFragment.groupTitleRes(it.key) to SettingsRoute.KeyboardGroup(it.key)
                }
            }
        }
        options(ThemeManager.prefs) { R.string.settings_theme to SettingsRoute.Theme }
        options(prefs.clipboard) { R.string.clipboard to SettingsRoute.Clipboard }
        options(prefs.symbols) { R.string.emoji_and_symbols to SettingsRoute.Symbol }
        options(prefs.candidates) { R.string.settings_candidates_window to SettingsRoute.CandidatesWindow }
        options(prefs.advanced) { key ->
            if (key == prefs.advanced.userHistoryWeightPercent.key) {
                R.string.settings_words to SettingsRoute.SleiWords
            } else {
                R.string.advanced to SettingsRoute.Advanced
            }
        }
        return entries
    }

    private inner class ResultAdapter : RecyclerView.Adapter<ResultHolder>() {
        private var entries: List<Entry> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun show(value: List<Entry>) {
            entries = value
            notifyDataSetChanged()
        }

        override fun getItemCount() = entries.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ResultHolder(parent.context)
        override fun onBindViewHolder(holder: ResultHolder, position: Int) = holder.bind(entries[position])
    }

    private inner class ResultHolder(ctx: Context) : RecyclerView.ViewHolder(LinearLayout(ctx)) {
        private val title = TextView(ctx).apply {
            textSize = 16f
            setTextColor(ctx.getColor(R.color.apple_label))
        }
        private val place = TextView(ctx).apply {
            textSize = 13f
            setTextColor(ctx.getColor(R.color.apple_secondary_label))
        }

        init {
            (itemView as LinearLayout).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                setPadding(ctx.dp(24), ctx.dp(12), ctx.dp(24), ctx.dp(12))
                val ripple = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = ripple.getDrawable(0)
                ripple.recycle()
                addView(title)
                addView(place)
            }
        }

        fun bind(entry: Entry) {
            title.text = entry.title
            place.text = entry.place
            itemView.setOnClickListener { open(entry) }
        }
    }
}
