package com.tvapp.livetv.main

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.text.InputType
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.tvapp.livetv.R
import com.tvapp.livetv.settings.NormalListFilterOptions

/**
 * Faz 5: MainActivity bunyesindeki AlertDialog olusturma ve baglama yardimcilari.
 *
 * Davranis degisikligi yok: diyalog layout'lari, stilleri ve kumanda odak
 * dinleyicileri birebir korunmustur.
 */
object MainDialogs {

    /** Quick Hub 2x4 kisa yol tablosu diyalogu. */
    fun createQuickHubDialog(
        activity: Activity,
        onLiveTv: () -> Unit,
        onVod: () -> Unit,
        onIptv: () -> Unit,
        onXmltv: () -> Unit,
        onBrowser: () -> Unit,
        onGuide: () -> Unit,
        onMultiview: () -> Unit,
        onSettings: () -> Unit,
        onYoutubeLive: () -> Unit = {},
        onWatchStats: () -> Unit = {},
    ): AlertDialog {
        val dialogView = activity.layoutInflater.inflate(R.layout.dialog_quick_hub, null)
        val hintText = dialogView.findViewById<TextView>(R.id.hub_hint_text)

        val itemLiveTv = dialogView.findViewById<View>(R.id.hub_item_live_tv)
        val itemVod = dialogView.findViewById<View>(R.id.hub_item_vod)
        val itemIptv = dialogView.findViewById<View>(R.id.hub_item_iptv)
        val itemXmltv = dialogView.findViewById<View>(R.id.hub_item_xmltv)
        val itemBrowser = dialogView.findViewById<View>(R.id.hub_item_browser)
        val itemGuide = dialogView.findViewById<View>(R.id.hub_item_guide)
        val itemMultiview = dialogView.findViewById<View>(R.id.hub_item_multiview)
        val itemSettings = dialogView.findViewById<View>(R.id.hub_item_settings)
        val itemYoutubeLive = dialogView.findViewById<View>(R.id.hub_item_youtube_live)
        val itemWatchStats = dialogView.findViewById<View>(R.id.hub_item_watch_stats)

        fun bindFocusHint(view: View, hintResId: Int) {
            view.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    hintText.setText(hintResId)
                }
            }
        }

        bindFocusHint(itemLiveTv, R.string.quick_hub_live_tv_hint)
        bindFocusHint(itemVod, R.string.quick_hub_vod_hint)
        bindFocusHint(itemIptv, R.string.quick_hub_iptv_hint)
        bindFocusHint(itemXmltv, R.string.quick_hub_xmltv_hint)
        bindFocusHint(itemBrowser, R.string.quick_hub_browser_hint)
        bindFocusHint(itemGuide, R.string.quick_hub_guide_hint)
        bindFocusHint(itemMultiview, R.string.quick_hub_multiview_hint)
        bindFocusHint(itemSettings, R.string.quick_hub_settings_hint)
        bindFocusHint(itemYoutubeLive, R.string.quick_hub_youtube_live_hint)
        bindFocusHint(itemWatchStats, R.string.quick_hub_watch_stats_hint)

        val dialog = AlertDialog.Builder(activity, R.style.Theme_TVApp_Dialog)
            .setView(dialogView)
            .create()

        itemLiveTv.setOnClickListener {
            dialog.dismiss()
            onLiveTv()
        }
        itemVod.setOnClickListener {
            dialog.dismiss()
            onVod()
        }
        itemIptv.setOnClickListener {
            dialog.dismiss()
            onIptv()
        }
        itemXmltv.setOnClickListener {
            dialog.dismiss()
            onXmltv()
        }
        itemBrowser.setOnClickListener {
            dialog.dismiss()
            onBrowser()
        }
        itemGuide.setOnClickListener {
            dialog.dismiss()
            onGuide()
        }
        itemMultiview.setOnClickListener {
            dialog.dismiss()
            onMultiview()
        }
        itemSettings.setOnClickListener {
            dialog.dismiss()
            onSettings()
        }
        itemYoutubeLive.setOnClickListener {
            dialog.dismiss()
            onYoutubeLive()
        }
        itemWatchStats.setOnClickListener {
            dialog.dismiss()
            onWatchStats()
        }

        return dialog
    }

    /** Oynatma modu ve eylemleri secim diyalogu. */
    fun showPlaybackModeDialog(
        context: Context,
        actions: List<Pair<String, () -> Unit>>,
    ) {
        AlertDialog.Builder(context, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.playback_mode_title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which ->
                actions.getOrNull(which)?.second?.invoke()
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    /** Kanal arama metin giris diyalogu. */
    fun showChannelSearchDialog(
        context: Context,
        currentQuery: String,
        onApply: (String) -> Unit,
        onClear: () -> Unit,
        onOpenFilters: (() -> Unit)? = null,
    ) {
        val themed = ContextThemeWrapper(context, R.style.Theme_TVApp_Dialog)
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val input = EditText(themed).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = context.getString(R.string.channel_search_hint)
            setText(currentQuery)
            selectAll()
        }
        val contentView: View = if (onOpenFilters == null) {
            input
        } else {
            LinearLayout(themed).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            }
        }
        val dialog = AlertDialog.Builder(context, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.search_channels)
            .setView(contentView)
            .setPositiveButton(R.string.apply, null)
            .setNeutralButton(
                if (onOpenFilters != null && currentQuery.isBlank()) R.string.filter_open_button
                else R.string.clear_search,
                null,
            )
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                onApply(input.text.toString())
                dialog.dismiss()
            }
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                if (onOpenFilters != null && currentQuery.isBlank()) {
                    dialog.dismiss()
                    onOpenFilters()
                } else {
                    onClear()
                    dialog.dismiss()
                }
            }
        }
        dialog.show()
    }

    /** Normal kanal listesi (Tumu / Uydu / IPTV / Favoriler) icin coktan secmeli filtre diyalogu. */
    fun showNormalListFilterDialog(
        context: Context,
        currentOptions: NormalListFilterOptions,
        onApply: (NormalListFilterOptions) -> Unit,
    ) {
        val themed = ContextThemeWrapper(context, R.style.Theme_TVApp_Dialog)
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }
        var draft = currentOptions

        val container = LinearLayout(themed).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }

        val checkBoxes = mutableListOf<CheckBox>()
        fun addFilterRow(
            labelRes: Int,
            checked: Boolean,
            onToggle: (Boolean) -> Unit,
        ): CheckBox {
            val row = LinearLayout(themed).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_settings_row)
                isFocusable = true
                isClickable = true
                setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val cb = CheckBox(themed).apply {
                isChecked = checked
                isFocusable = false
                isClickable = false
                buttonTintList = context.getColorStateList(R.color.accent)
            }
            val label = TextView(themed).apply {
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                ).apply { marginStart = dp(10) }
                setText(labelRes)
                setTextColor(context.getColor(R.color.text_primary))
                textSize = 14.5f
            }
            row.addView(cb)
            row.addView(label)
            row.setOnClickListener {
                val next = !cb.isChecked
                cb.isChecked = next
                onToggle(next)
            }
            container.addView(row)
            checkBoxes += cb
            return cb
        }

        addFilterRow(R.string.filter_hide_radio, draft.hideRadio) {
            draft = draft.copy(hideRadio = it)
        }
        lateinit var freeBox: CheckBox
        lateinit var encBox: CheckBox
        freeBox = addFilterRow(R.string.filter_only_free, draft.onlyFree) { checked ->
            draft = draft.copy(onlyFree = checked, onlyEncrypted = if (checked) false else draft.onlyEncrypted)
            if (checked) encBox.isChecked = false
        }
        encBox = addFilterRow(R.string.filter_only_encrypted, draft.onlyEncrypted) { checked ->
            draft = draft.copy(onlyEncrypted = checked, onlyFree = if (checked) false else draft.onlyFree)
            if (checked) freeBox.isChecked = false
        }
        addFilterRow(R.string.filter_hide_broken_iptv, draft.hideBrokenIptv) {
            draft = draft.copy(hideBrokenIptv = it)
        }
        addFilterRow(R.string.filter_hide_locked, draft.hideLocked) {
            draft = draft.copy(hideLocked = it)
        }

        val dialog = AlertDialog.Builder(context, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.channel_list_filters_title)
            .setView(container)
            .setPositiveButton(R.string.apply) { _, _ -> onApply(draft) }
            .setNeutralButton(R.string.clear_search) { _, _ -> onApply(NormalListFilterOptions()) }
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.show()
    }

    /** Genel metin editoru diyalogu. */
    fun showTextEditor(
        context: Context,
        title: String,
        input: EditText,
        onSave: (String) -> Unit,
    ) {
        val dialog = AlertDialog.Builder(context, R.style.Theme_TVApp_Dialog)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                dialog.dismiss()
                onSave(input.text.toString())
            }
        }
        dialog.show()
    }
}
