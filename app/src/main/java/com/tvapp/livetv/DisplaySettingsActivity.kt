package com.tvapp.livetv

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.tvapp.livetv.settings.AppColorPalette
import com.tvapp.livetv.settings.AppLanguage
import com.tvapp.livetv.settings.AppLanguageStore
import com.tvapp.livetv.ui.AppPaletteAppearance
import com.tvapp.livetv.settings.ChannelPanelSide
import com.tvapp.livetv.settings.DebugLogStore
import com.tvapp.livetv.settings.DisplayPreferences
import com.tvapp.livetv.settings.DisplayPreferencesStore
import com.tvapp.livetv.settings.InfoBarPosition
import com.tvapp.livetv.settings.IptvPlaybackPreferences
import com.tvapp.livetv.settings.IptvPlaybackPreferencesStore
import com.tvapp.livetv.settings.NightlyRefreshPreferences
import com.tvapp.livetv.settings.NightlyRefreshPreferencesStore
import com.tvapp.livetv.settings.SleepTimerStore
import com.tvapp.livetv.settings.SpeedDialMap
import com.tvapp.livetv.settings.SpeedDialPreferencesStore
import com.tvapp.livetv.settings.LogoCachePreferences
import com.tvapp.livetv.settings.LogoCachePreferencesStore
import com.tvapp.livetv.settings.ExternalPlayerPreference
import com.tvapp.livetv.settings.ExternalPlayerPreferencesStore
import com.tvapp.livetv.data.XmlTvRepository
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.image.ChannelLogoLoader
import com.tvapp.livetv.platform.DeviceCapabilitiesSession
import com.tvapp.livetv.platform.ExperienceMode
import com.tvapp.livetv.platform.resourcePolicyFor
import com.tvapp.livetv.platform.resolveExperienceMode
import com.tvapp.livetv.settings.ExperienceModeOverride
import com.tvapp.livetv.settings.ExperienceModePreferencesStore
import com.tvapp.livetv.settings.MultiViewPreferencesStore
import com.tvapp.livetv.settings.WebAdminPreferencesStore
import com.tvapp.livetv.settings.ayarAramaEslesirMi
import com.tvapp.livetv.settings.ayarDegerAdimla
import com.tvapp.livetv.web.WebAdminHost
import com.tvapp.livetv.update.AppUpdateManager
import com.tvapp.livetv.tifinput.IptvInputChannelSyncRepository
import com.tvapp.livetv.tifinput.IptvInputResolver
import com.tvapp.livetv.ui.TvUiComponents
import com.tvapp.livetv.ui.TvUiMetrics
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

class DisplaySettingsActivity : TvRemoteActivity() {
    private lateinit var content: LinearLayout
    private lateinit var tabs: LinearLayout
    private lateinit var tabsScroll: View
    private var isMasterDetail = false
    private var currentCard: LinearLayout? = null
    private var bekleyenBolumBasligiRes: Int? = null
    private var aramaSorgusu: String = ""
    private var searchContainer: View? = null
    private var searchInput: EditText? = null
    private var descriptionBar: View? = null
    private var descriptionText: TextView? = null
    private lateinit var displayStore: DisplayPreferencesStore
    private lateinit var sleepTimerStore: SleepTimerStore
    private lateinit var languageStore: AppLanguageStore
    private lateinit var xmlTvRepository: XmlTvRepository
    private lateinit var nightlyRefreshStore: NightlyRefreshPreferencesStore
    private lateinit var logoCacheStore: LogoCachePreferencesStore
    private lateinit var externalPlayerStore: ExternalPlayerPreferencesStore
    private lateinit var iptvPlaybackStore: IptvPlaybackPreferencesStore
    private lateinit var experienceModeStore: ExperienceModePreferencesStore
    private lateinit var multiViewPreferencesStore: MultiViewPreferencesStore
    private lateinit var webAdminStore: WebAdminPreferencesStore
    private val speedDialStore by lazy { SpeedDialPreferencesStore(this) }
    private lateinit var debugLogStore: DebugLogStore
    private var current = DisplayPreferences()
    private var changed = false
    private var pendingApkUri: Uri? = null
    private var logoCachePreferences = LogoCachePreferences()
    private var xmlTvSettingRow: SettingRow? = null
    private var selectedPage = SettingsPage.APPEARANCE
    private var firstContentFocusable: View? = null
    private val tabViews = mutableListOf<TextView>()
    private val manageIptvSources = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) markChanged()
    }
    private val manageXmlTvSources = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        xmlTvSettingRow?.value?.text = xmlTvRepository.sourceLabel()
            ?: getString(R.string.not_configured_short)
        if (result.resultCode == Activity.RESULT_OK) markChanged()
    }
    private val openXmlTvFile = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { importXmlTv { xmlTvRepository.importDocument(it) } } }

    private var isUpdateChecking = false
    private var isSyncingInput = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isMasterDetail = BuildConfig.MOBILE_UI_ENABLED &&
            resources.configuration.smallestScreenWidthDp >= 600
        setContentView(
            if (isMasterDetail) R.layout.activity_display_settings_master
            else R.layout.activity_display_settings,
        )
        configureWindow()
        applyMobileWindowInsets()
        displayStore = DisplayPreferencesStore(this)
        sleepTimerStore = SleepTimerStore(this)
        languageStore = AppLanguageStore(this)
        xmlTvRepository = XmlTvRepository(this)
        nightlyRefreshStore = NightlyRefreshPreferencesStore(this)
        logoCacheStore = LogoCachePreferencesStore(this)
        externalPlayerStore = ExternalPlayerPreferencesStore(this)
        iptvPlaybackStore = IptvPlaybackPreferencesStore(this)
        experienceModeStore = ExperienceModePreferencesStore(this)
        multiViewPreferencesStore = MultiViewPreferencesStore(this)
        webAdminStore = WebAdminPreferencesStore(this)
        debugLogStore = DebugLogStore(this)
        logoCachePreferences = logoCacheStore.load()
        current = displayStore.load()
        content = findViewById(R.id.settings_content)
        tabs = findViewById(R.id.settings_tabs)
        tabsScroll = findViewById(R.id.settings_tabs_scroll)
        searchContainer = findViewById(R.id.settings_search_container)
        searchInput = findViewById(R.id.settings_search_input)
        descriptionBar = findViewById(R.id.settings_description_bar)
        descriptionText = findViewById(R.id.settings_description_text)
        val remoteHint = findViewById<View>(R.id.settings_remote_hint)
        // UI-015: metin yön tuşu/OK talimatı veriyor; D-pad olmayan profilde anlamsız.
        if (!inputProfile.hasDpadInput && !isMasterDetail) {
            remoteHint?.visibility = View.GONE
        }
        setupSearchUi()
        selectedPage = SettingsPage.entries.getOrElse(
            savedInstanceState?.getInt(STATE_PAGE) ?: 0,
        ) { SettingsPage.APPEARANCE }
        buildTabs()
        showPage(selectedPage, moveFocusToTab = !BuildConfig.MOBILE_UI_ENABLED)
        findViewById<View>(R.id.settings_btn_close)?.setOnClickListener { finish() }
    }

    private fun applyMobileWindowInsets() {
        if (!BuildConfig.MOBILE_UI_ENABLED) return
        val root = findViewById<View>(R.id.settings_root) ?: return
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, windowInsets ->
            val insets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun setupSearchUi() {
        val searchBtn = findViewById<View>(R.id.settings_btn_search)
        val clearBtn = findViewById<View>(R.id.settings_search_clear)
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            searchBtn?.visibility = View.GONE
            searchContainer?.visibility = View.GONE
            return
        }
        if (!isMasterDetail) {
            searchBtn?.visibility = View.VISIBLE
        }
        searchBtn?.setOnClickListener {
            val container = searchContainer ?: return@setOnClickListener
            val opening = container.visibility != View.VISIBLE
            container.visibility = if (opening) View.VISIBLE else View.GONE
            if (opening) {
                searchInput?.requestFocus()
            } else {
                searchInput?.setText("")
            }
        }
        clearBtn?.setOnClickListener {
            val input = searchInput
            if (input != null && input.text.isNotEmpty()) {
                input.setText("")
            } else if (!isMasterDetail) {
                searchContainer?.visibility = View.GONE
            }
        }
        searchInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val yeniSorgu = s?.toString().orEmpty()
                if (yeniSorgu == aramaSorgusu) return
                aramaSorgusu = yeniSorgu
                if (aramaSorgusu.isBlank()) {
                    if (!isMasterDetail) tabsScroll.visibility = View.VISIBLE
                    showPage(selectedPage, moveFocusToTab = false)
                } else {
                    if (!isMasterDetail) tabsScroll.visibility = View.GONE
                    buildSearchResults()
                }
            }
        })
    }

    private fun configureWindow() {
        if (BuildConfig.MOBILE_UI_ENABLED) {
            window.setGravity(Gravity.CENTER)
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            return
        }
        val metrics = resources.displayMetrics
        window.setGravity(Gravity.END or Gravity.CENTER_VERTICAL)
        window.setLayout(
            (metrics.widthPixels * TvUiMetrics.SETTINGS_PANEL_WIDTH_FRACTION).toInt(),
            (metrics.heightPixels * TvUiMetrics.SETTINGS_PANEL_HEIGHT_FRACTION).toInt(),
        )
        window.attributes = window.attributes.apply {
            x = (metrics.widthPixels * TvUiMetrics.SAFE_EDGE_FRACTION).toInt()
            dimAmount = 0f
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    }

    private fun scrollTabIntoView(tab: View) {
        val scroll = tabsScroll
        if (scroll is HorizontalScrollView) {
            scroll.smoothScrollTo((tab.left - dp(24)).coerceAtLeast(0), 0)
        } else if (scroll is ScrollView) {
            scroll.smoothScrollTo(0, (tab.top - dp(24)).coerceAtLeast(0))
        }
    }

    private fun buildTabs() {
        tabs.removeAllViews()
        tabViews.clear()
        SettingsPage.entries.forEachIndexed { index, page ->
            val tab = TextView(this).apply {
                id = View.generateViewId()
                if (isMasterDetail) {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(48),
                    ).apply {
                        if (index > 0) topMargin = dp(6)
                    }
                    background = AppPaletteAppearance.ayarSekmeArkaPlani(
                        this@DisplaySettingsActivity,
                        current.colorPalette,
                        isMasterDetail,
                    )
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    setPadding(dp(16), 0, dp(16), 0)
                    textSize = 15f
                } else {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        dp(38),
                    ).apply {
                        if (index > 0) marginStart = dp(8)
                    }
                    background = AppPaletteAppearance.ayarSekmeArkaPlani(
                        this@DisplaySettingsActivity,
                        current.colorPalette,
                        masterDetail = false,
                    )
                    gravity = Gravity.CENTER
                    setPadding(dp(18), 0, dp(18), 0)
                    textSize = 13.5f
                }
                isFocusable = true
                isClickable = true
                setText(page.titleRes)
                val renkListesi = AppPaletteAppearance.ayarSekmeMetinRengi(
                    getColor(R.color.text_primary),
                    getColor(R.color.text_secondary),
                )
                setTextColor(renkListesi)
                AppCompatResources.getDrawable(this@DisplaySettingsActivity, page.iconRes)?.mutate()?.let { ikon ->
                    val boyut = dp(18)
                    ikon.setBounds(0, 0, boyut, boyut)
                    ikon.setTintList(renkListesi)
                    setCompoundDrawablesRelative(ikon, null, null, null)
                    compoundDrawablePadding = dp(8)
                }
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                setOnClickListener { showPage(page, moveFocusToTab = true) }
                setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        scrollTabIntoView(this)
                        if (isMasterDetail && selectedPage != page) {
                            showPage(page, moveFocusToTab = false)
                        }
                    }
                }
                setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    if (isMasterDetail) {
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_UP -> true.also {
                                val prevIndex = (index - 1 + SettingsPage.entries.size) % SettingsPage.entries.size
                                tabViews.getOrNull(prevIndex)?.requestFocus()
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> true.also {
                                val nextIndex = (index + 1) % SettingsPage.entries.size
                                tabViews.getOrNull(nextIndex)?.requestFocus()
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> true.also {
                                firstContentFocusable?.requestFocus()
                            }
                            else -> false
                        }
                    } else {
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> true.also {
                                showPage(page.offset(-1), moveFocusToTab = true)
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT -> true.also {
                                showPage(page.offset(1), moveFocusToTab = true)
                            }
                            KeyEvent.KEYCODE_DPAD_DOWN -> true.also {
                                firstContentFocusable?.requestFocus()
                            }
                            else -> false
                        }
                    }
                }
            }
            tabViews += tab
            tabs.addView(tab)
        }
    }

    private fun showPage(page: SettingsPage, moveFocusToTab: Boolean) {
        selectedPage = page
        tabViews.forEachIndexed { index, tab ->
            tab.isSelected = index == page.ordinal
        }
        if (aramaSorgusu.isNotBlank()) {
            aramaSorgusu = ""
            searchInput?.setText("")
            if (!isMasterDetail) tabsScroll.visibility = View.VISIBLE
        }
        buildSettings(page)
        findViewById<View>(R.id.settings_scroll).scrollTo(0, 0)
        if (moveFocusToTab) {
            tabs.post {
                tabViews.getOrNull(page.ordinal)?.let { selectedTab ->
                    scrollTabIntoView(selectedTab)
                    selectedTab.requestFocus()
                }
            }
        } else {
            tabViews.getOrNull(page.ordinal)?.let { scrollTabIntoView(it) }
        }
    }

    private fun buildSettings(page: SettingsPage) {
        content.removeAllViews()
        currentCard = null
        bekleyenBolumBasligiRes = null
        firstContentFocusable = null
        xmlTvSettingRow = null
        updateDescriptionBar(null)
        when (page) {
            SettingsPage.APPEARANCE -> buildAppearanceSettings()
            SettingsPage.CHANNELS -> buildChannelSettings()
            SettingsPage.IPTV_EPG -> buildIptvEpgSettings()
            SettingsPage.SYSTEM -> buildSystemSettings()
        }
    }

    private fun buildSearchResults() {
        content.removeAllViews()
        currentCard = null
        bekleyenBolumBasligiRes = null
        firstContentFocusable = null
        xmlTvSettingRow = null
        updateDescriptionBar(null)
        SettingsPage.entries.forEach { page ->
            when (page) {
                SettingsPage.APPEARANCE -> buildAppearanceSettings()
                SettingsPage.CHANNELS -> buildChannelSettings()
                SettingsPage.IPTV_EPG -> buildIptvEpgSettings()
                SettingsPage.SYSTEM -> buildSystemSettings()
            }
        }
        bekleyenBolumBasligiRes = null
        if (content.childCount == 0) {
            val emptyView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    setMargins(dp(12), dp(36), dp(12), dp(12))
                }
                gravity = Gravity.CENTER
                setText(R.string.settings_search_empty)
                setTextColor(getColor(R.color.text_secondary))
                textSize = 15f
            }
            content.addView(emptyView)
        }
        findViewById<View>(R.id.settings_scroll).scrollTo(0, 0)
    }

    private fun buildAppearanceSettings() {
        section(R.string.settings_section_theme_and_color)
        renkPaletiSecici()
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            choice(
                R.string.osd_theme,
                listOf(getString(R.string.osd_theme_default), getString(R.string.osd_theme_glass),
                    getString(R.string.osd_theme_high_contrast)),
                current.osdTheme.ordinal,
                R.string.settings_desc_osd_theme,
            ) { index -> update { copy(osdTheme = com.tvapp.livetv.settings.OsdTheme.entries[index]) } }
        }

        section(R.string.info_bar_content)
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            choice(
                R.string.info_bar_position,
                listOf(getString(R.string.top), getString(R.string.bottom)),
                if (current.infoBarPosition == InfoBarPosition.TOP) 0 else 1,
            ) { index -> update { copy(infoBarPosition = InfoBarPosition.entries[index]) } }
        }
        toggle(R.string.show_current_program, current.showCurrentProgram) {
            update { copy(showCurrentProgram = it) }
        }
        toggle(R.string.show_next_program, current.showNextProgram) {
            update { copy(showNextProgram = it) }
        }
        number(R.string.info_bar_opacity, 30, 100, current.infoBarOpacityPercent, 5, ::percentLabel) {
            update { copy(infoBarOpacityPercent = it) }
        }
        number(R.string.info_bar_duration, 0, 15, current.infoBarDurationSeconds, 1, ::durationLabel) {
            update { copy(infoBarDurationSeconds = it) }
        }
        toggle(R.string.playback_diagnostics, current.showDiagnosticsOverlay) {
            update { copy(showDiagnosticsOverlay = it) }
        }

        section(R.string.language_settings)
        val languages = AppLanguage.entries
        choice(
            R.string.app_language,
            languages.map { languageLabel(it) },
            languages.indexOf(languageStore.load()).coerceAtLeast(0),
        ) { index ->
            val language = languages[index]
            languageStore.save(language)
            markChanged()
            AppCompatDelegate.setApplicationLocales(
                LocaleListCompat.forLanguageTags(language.languageTag),
            )
        }
    }

    private fun buildChannelSettings() {
        section(R.string.settings_section_channel_list_appearance)
        choice(
            R.string.channel_panel_position,
            listOf(getString(R.string.left), getString(R.string.right)),
            if (current.channelPanelSide == ChannelPanelSide.LEFT) 0 else 1,
        ) { index -> update { copy(channelPanelSide = ChannelPanelSide.entries[index]) } }
        number(
            R.string.channel_panel_opacity,
            30,
            100,
            current.channelPanelOpacityPercent,
            5,
            ::percentLabel,
        ) { update { copy(channelPanelOpacityPercent = it) } }
        toggle(R.string.show_channel_logo, current.showChannelLogo) {
            update { copy(showChannelLogo = it) }
        }
        toggle(R.string.show_channel_program, current.showChannelProgram) {
            update { copy(showChannelProgram = it) }
        }
        toggle(R.string.show_channel_progress, current.showChannelProgress) {
            update { copy(showChannelProgress = it) }
        }
        toggle(R.string.show_channel_source_badge, current.showChannelSourceBadge) {
            update { copy(showChannelSourceBadge = it) }
        }

        section(R.string.settings_section_navigation_shortcuts)
        toggle(R.string.channel_alphabet_navigation, current.channelAlphabetNavigation) {
            update { copy(channelAlphabetNavigation = it) }
        }
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            toggle(R.string.channel_focus_auto_tune, current.channelFocusAutoTune, R.string.settings_desc_auto_tune) {
                update { copy(channelFocusAutoTune = it) }
            }
            val focusDelays = listOf(500, 1_000, 1_500, 2_000, 3_000, 5_000)
            val focusDelayIndex = focusDelays.indices.minByOrNull {
                abs(focusDelays[it] - current.channelFocusTuneDelayMillis)
            } ?: 2
            choice(
                R.string.channel_focus_tune_delay,
                focusDelays.map(::millisecondsLabel),
                focusDelayIndex,
            ) { index -> update { copy(channelFocusTuneDelayMillis = focusDelays[index]) } }
        }
        action(
            R.string.speed_dial_title,
            "${speedDialStore.allEntries().size}/10",
            R.string.settings_desc_speed_dial,
        ) {
            showSpeedDialOverviewDialog()
        }
        toggle(R.string.black_screen_while_tuning, current.blackScreenWhileTuning, R.string.settings_desc_black_screen) {
            update { copy(blackScreenWhileTuning = it) }
        }

        section(R.string.settings_section_logo_cache)
        toggle(R.string.logo_cache_enabled, logoCachePreferences.enabled, R.string.settings_desc_logo_cache) { enabled ->
            logoCachePreferences = logoCachePreferences.copy(enabled = enabled)
            logoCacheStore.save(logoCachePreferences)
            ChannelLogoLoader.invalidate()
            markChanged()
        }
        val logoCacheSizes = listOf(32, 64, 128, 256)
        choice(
            R.string.logo_cache_size,
            logoCacheSizes.map { getString(R.string.megabytes_value, it) },
            logoCacheSizes.indexOf(logoCachePreferences.maximumMegabytes).coerceAtLeast(0),
        ) { index ->
            logoCachePreferences = logoCachePreferences.copy(
                maximumMegabytes = logoCacheSizes[index],
            )
            logoCacheStore.save(logoCachePreferences)
            ChannelLogoLoader.invalidate()
            markChanged()
        }
        action(
            R.string.clear_logo_cache,
            cacheSizeLabel(ChannelLogoLoader.cacheSizeBytes(this)),
        ) { row ->
            ChannelLogoLoader.clear(this)
            row.value.text = cacheSizeLabel(0)
            Toast.makeText(this, R.string.logo_cache_cleared, Toast.LENGTH_SHORT).show()
        }
    }

    /** XMLTV gece yenileme: hem TV hem mobil paketlerinde aynı ayar satırları.
     *  Saat seçimi kaydırma çarkı değil, mevcut choice satırıdır; kumandadan
     *  sol/sağ ile değiştirilir. Kapatma job'u anında iptal eder. */
    private fun buildNightlyRefreshSettings() {
        section(R.string.nightly_refresh_section)
        val preferences = nightlyRefreshStore.load()
        var enabled = preferences.enabled
        var startHour = preferences.startHour
        toggle(R.string.nightly_refresh_enabled, enabled, R.string.settings_desc_nightly_refresh) { value ->
            enabled = value
            nightlyRefreshStore.save(
                NightlyRefreshPreferences(enabled = enabled, startHour = startHour),
            )
            applyNightlyRefreshJob()
            markChanged()
        }
        choice(
            R.string.nightly_refresh_start_hour,
            (0 until 24).map(::nightlyHourLabel),
            startHour,
        ) { index ->
            startHour = index
            nightlyRefreshStore.save(
                NightlyRefreshPreferences(enabled = enabled, startHour = startHour),
            )
            applyNightlyRefreshJob()
            markChanged()
        }
    }

    private fun applyNightlyRefreshJob() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { xmlTvRepository.ensureNightlyRefresh() }
                .onFailure { error ->
                    XmlTvRepository.recordNightlyRefreshDebug(
                        "NIGHTLY_REFRESH_SETTING_FAILURE | ${error.javaClass.name}: ${error.message}",
                    )
                }
        }
    }

    private fun nightlyHourLabel(hour: Int): String = "%02d:00".format(hour)

    private fun buildIptvEpgSettings() {
        section(R.string.source_management)
        action(R.string.iptv_sources_title, getString(R.string.open_page)) {
            manageIptvSources.launch(Intent(this, IptvSourcesActivity::class.java))
        }
        action(
            R.string.xmltv_sources_title,
            xmlTvRepository.sourceLabel() ?: getString(R.string.not_configured_short),
        ) { row ->
            xmlTvSettingRow = row
            manageXmlTvSources.launch(Intent(this, XmlTvSourcesActivity::class.java))
        }
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            action(
                R.string.iptv_input_name,
                getString(R.string.iptv_input_sync),
                clicked = ::syncIptvInput,
            )
        }

        section(R.string.settings_section_web_admin)
        toggle(
            R.string.web_admin_always_on,
            webAdminStore.alwaysOnEnabled,
            R.string.settings_desc_web_admin_always_on,
        ) { enabled ->
            webAdminStore.alwaysOnEnabled = enabled
            markChanged()
            if (enabled) {
                WebAdminHost.startPersistent(this) {
                    if (!isFinishing && !isDestroyed && selectedPage == SettingsPage.IPTV_EPG) {
                        showPage(SettingsPage.IPTV_EPG, moveFocusToTab = false)
                    }
                }
            } else {
                WebAdminHost.stopPersistent(this)
            }
            showPage(SettingsPage.IPTV_EPG, moveFocusToTab = false)
        }
        val activeWebSession = WebAdminHost.activeSession()
        if (webAdminStore.alwaysOnEnabled || activeWebSession != null) {
            val statusText = if (activeWebSession != null) {
                "${activeWebSession.first.removePrefix("http://")} · ${activeWebSession.second}"
            } else {
                getString(R.string.web_admin_starting)
            }
            val webRow = action(R.string.web_admin_status_label, statusText) {
                val session = WebAdminHost.activeSession() ?: return@action
                val message = getString(
                    R.string.web_session,
                    session.first,
                    session.second,
                    getString(R.string.web_security),
                )
                AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                    .setTitle(R.string.web_manage)
                    .setMessage(message)
                    .setPositiveButton(R.string.web_stop) { _, _ ->
                        webAdminStore.alwaysOnEnabled = false
                        WebAdminHost.stopPersistent(this)
                        markChanged()
                        showPage(SettingsPage.IPTV_EPG, moveFocusToTab = false)
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
            }
            webRow?.value?.maxWidth = dp(320)
        }
        val passwordLabel = if (webAdminStore.hasPermanentPassword) {
            getString(R.string.web_admin_password_set)
        } else {
            getString(R.string.not_configured_short)
        }
        action(
            R.string.web_admin_permanent_password,
            passwordLabel,
            R.string.settings_desc_web_admin_password,
        ) {
            showWebAdminPasswordDialog()
        }

        buildNightlyRefreshSettings()

        section(R.string.settings_section_iptv_vod_playback)
        val iptvPlaybackPreferences = iptvPlaybackStore.load()
        val bufferOptions = IptvPlaybackPreferences.BUFFER_OPTIONS
        choice(
            R.string.iptv_default_buffer,
            bufferOptions.map { seconds ->
                if (seconds == 0) getString(R.string.automatic_abr)
                else getString(R.string.seconds_value, seconds)
            },
            bufferOptions.indexOf(iptvPlaybackPreferences.targetBufferSeconds).coerceAtLeast(0),
            R.string.settings_desc_iptv_buffer,
        ) { index ->
            iptvPlaybackStore.saveTargetBufferSeconds(bufferOptions[index])
            markChanged()
        }
        val speedOptions = IptvPlaybackPreferences.SPEED_OPTIONS
        val qualityHeights = IptvPlaybackPreferences.QUALITY_HEIGHT_OPTIONS
        choice(
            R.string.iptv_maximum_video_height,
            qualityHeights.map { height ->
                if (height == 0) getString(R.string.iptv_quality_auto)
                else getString(R.string.iptv_maximum_video_height_value, height)
            },
            qualityHeights.indexOf(iptvPlaybackPreferences.maximumVideoHeight).coerceAtLeast(0),
        ) { index ->
            iptvPlaybackStore.saveMaximumVideoHeight(qualityHeights[index])
            markChanged()
        }
        toggle(R.string.iptv_automatic_recovery, iptvPlaybackPreferences.automaticRecovery, R.string.settings_desc_iptv_recovery) {
            iptvPlaybackStore.saveAutomaticRecovery(it)
            markChanged()
        }
        val liveConnectionMethods = IptvPlaybackPreferences.LIVE_CONNECTION_OPTIONS
        choice(
            R.string.settings_default_live_connection,
            listOf(
                getString(R.string.iptv_live_connection_standard),
                getString(R.string.iptv_live_connection_overlap),
            ),
            liveConnectionMethods.indexOf(iptvPlaybackPreferences.defaultLiveConnectionMethod).coerceAtLeast(0),
            R.string.settings_desc_live_connection,
        ) { index ->
            iptvPlaybackStore.saveDefaultLiveConnectionMethod(liveConnectionMethods[index])
            markChanged()
        }
        choice(
            R.string.iptv_default_vod_speed,
            speedOptions.map { String.format(java.util.Locale.getDefault(), "%.2gx", it) },
            speedOptions.indexOf(iptvPlaybackPreferences.vodPlaybackSpeed).coerceAtLeast(0),
        ) { index ->
            iptvPlaybackStore.saveVodPlaybackSpeed(speedOptions[index])
            markChanged()
        }
        val externalPlayers = ExternalPlayerPreference.entries
        choice(
            R.string.external_player,
            listOf(
                getString(R.string.external_player_system),
                getString(R.string.external_player_vlc),
                getString(R.string.external_player_mx),
            ),
            externalPlayers.indexOf(externalPlayerStore.load()).coerceAtLeast(0),
        ) { index ->
            externalPlayerStore.save(externalPlayers[index])
            markChanged()
        }
        toggle(R.string.vod_fallback_browser_title, current.vodFallbackToBrowser, R.string.settings_desc_vod_fallback) {
            update { copy(vodFallbackToBrowser = it) }
        }

        section(R.string.settings_section_subtitles)
        toggle(R.string.subtitles_default, current.subtitlesEnabled, R.string.settings_desc_subtitles) {
            update { copy(subtitlesEnabled = it) }
        }
        action(R.string.iptv_subtitle_appearance, getString(R.string.open_page)) {
            com.tvapp.livetv.ui.IptvSubtitleAppearanceDialog.show(this) { markChanged() }
        }
    }

    private fun buildSystemSettings() {
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            section(R.string.device_mode_settings)
            val capabilities = DeviceCapabilitiesSession.get(this)
            val modeOptions = ExperienceModeOverride.entries
            choice(
                R.string.working_mode,
                listOf(
                    getString(R.string.working_mode_automatic),
                    getString(R.string.working_mode_hybrid),
                    getString(R.string.working_mode_iptv_only),
                ),
                modeOptions.indexOf(experienceModeStore.load()).coerceAtLeast(0),
                R.string.settings_desc_working_mode,
            ) { index ->
                experienceModeStore.save(modeOptions[index])
                markChanged()
                showPage(SettingsPage.SYSTEM, moveFocusToTab = false)
                content.post { firstContentFocusable?.requestFocus() }
            }
            val resolvedMode = resolveExperienceMode(
                capabilities,
                mobileUiEnabled = BuildConfig.MOBILE_UI_ENABLED,
                override = experienceModeStore.load(),
            )
            info(R.string.detected_working_mode, experienceModeLabel(resolvedMode))
            val policy = resourcePolicyFor(
                capabilities,
                forceFourGridStreams = multiViewPreferencesStore.forceFourStreams(),
            )
            info(
                R.string.device_resources,
                getString(
                    R.string.device_resource_summary,
                    capabilities.memoryClassMegabytes,
                    capabilities.hardwareVideoDecoderCount,
                    policy.maximumGridStreams,
                ),
            )
            toggle(
                R.string.multiview_force_four_streams,
                multiViewPreferencesStore.forceFourStreams(),
                R.string.settings_desc_force_four_streams,
            ) { enabled ->
                multiViewPreferencesStore.setForceFourStreams(enabled)
                markChanged()
                showPage(SettingsPage.SYSTEM, moveFocusToTab = false)
                content.post { firstContentFocusable?.requestFocus() }
            }
        }

        section(R.string.settings_section_timer_startup)
        val timerValues = listOf(0, 15, 30, 60, 90, 120)
        val remaining = sleepTimerStore.remainingMinutes()
        val timerIndex = if (remaining <= 0) 0 else timerValues.indices.minByOrNull {
            abs(timerValues[it] - remaining)
        } ?: 0
        choice(R.string.sleep_timer, timerValues.map(::timerLabel), timerIndex) { index ->
            sleepTimerStore.schedule(timerValues[index])
            markChanged()
        }
        if (!BuildConfig.MOBILE_UI_ENABLED) {
            toggle(R.string.launch_tvapp_on_boot, current.launchOnBoot, R.string.settings_desc_launch_boot) {
                update { copy(launchOnBoot = it) }
            }
        }

        // DEBUGLOG-001: ayiklama gunlugü kullanici tercihidir. Istisna ve cokme raporlari bu
        // tercihten bagimsiz kaydedilmeye devam eder (karar: DebugLogPolicy).
        section(R.string.debug_log_settings)
        toggle(R.string.debug_log_capture, debugLogStore.enabled, R.string.settings_desc_debug_log) { enabled ->
            debugLogStore.enabled = enabled
            markChanged()
            // Acilirken ilk satir hemen yazilir; kapatilirken kural geregi yazilmaz.
            CrashReportStore(this@DisplaySettingsActivity)
                .recordDebug("DEBUG_LOG_SETTING | enabled=$enabled")
        }
        info(
            R.string.debug_log_exception_capture,
            getString(R.string.debug_log_exception_always),
        )

        if (BuildConfig.DIAGNOSTICS_ENABLED || BuildConfig.DEBUG) {
            section(R.string.debug_tools)
            horizontalActionRow(
                buildList {
                    if (BuildConfig.DIAGNOSTICS_ENABLED) {
                        add(R.string.epg_diagnostics to {
                            startActivity(EpgDiagnosticsActivity.intent(this@DisplaySettingsActivity))
                        })
                    }
                    if (BuildConfig.DEBUG) {
                        add(R.string.performance_test_data to {
                            startActivity(
                                Intent("com.tvapp.livetv.DEBUG_PERFORMANCE_DATA")
                                    .setPackage(packageName),
                            )
                        })
                        add(R.string.billing_test_scenarios to {
                            startActivity(
                                Intent("com.tvapp.livetv.DEBUG_ENTITLEMENT").setPackage(packageName),
                            )
                        })
                    }
                },
            )
            if (BuildConfig.DEBUG) {
                toggle(R.string.verbose_remote_key_logging, current.verboseRemoteKeyLogging) {
                    update { copy(verboseRemoteKeyLogging = it) }
                }
            }
        }

        section(R.string.application_settings)
        action(R.string.youtube_live_title, getString(R.string.open_page)) {
            startActivity(Intent(this, YoutubeCanliActivity::class.java))
        }
        action(R.string.watch_stats_title, getString(R.string.open_page)) {
            startActivity(Intent(this, IzlemeIstatistikActivity::class.java))
        }
        action(R.string.user_guide, getString(R.string.open_page)) {
            startActivity(
                Intent(this, InformationActivity::class.java)
                    .putExtra(InformationActivity.EXTRA_PAGE, InformationActivity.PAGE_GUIDE),
            )
        }
        action(R.string.about, getString(R.string.version_and_statistics)) {
            startActivity(
                Intent(this, InformationActivity::class.java)
                    .putExtra(InformationActivity.EXTRA_PAGE, InformationActivity.PAGE_ABOUT),
            )
        }
        val currentVersion = getString(
            R.string.current_version,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE,
        )
        if (BuildConfig.SELF_UPDATE_ENABLED) {
            action(R.string.check_for_updates, currentVersion, clicked = ::checkForUpdates)
        } else {
            info(R.string.version_label, currentVersion)
        }
    }

    private fun section(titleRes: Int) {
        bekleyenBolumBasligiRes = titleRes
        currentCard = null
        if (aramaSorgusu.isBlank()) {
            bekleyenBolumuOlustur()
        }
    }

    private fun bekleyenBolumuOlustur() {
        val titleRes = bekleyenBolumBasligiRes ?: return
        bekleyenBolumBasligiRes = null
        val titleView = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(dp(6), if (content.childCount == 0) dp(4) else dp(16), dp(6), dp(6))
            }
            text = getString(titleRes)
            setTextColor(current.colorPalette.anaVurgu)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.04f
        }
        content.addView(titleView)

        val card = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(0, 0, 0, dp(6))
            }
            background = AppCompatResources.getDrawable(this@DisplaySettingsActivity, R.drawable.bg_settings_card)
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        content.addView(card)
        currentCard = card
    }

    private fun dokunmatikArayuzMu(): Boolean =
        BuildConfig.MOBILE_UI_ENABLED || !inputProfile.hasDpadInput

    private fun satirAramayaUyuyorMu(titleRes: Int, descriptionRes: Int?): Boolean {
        if (aramaSorgusu.isBlank()) return true
        return ayarAramaEslesirMi(
            aramaSorgusu,
            getString(titleRes),
            descriptionRes?.let(::getString),
        )
    }

    private fun updateDescriptionBar(descriptionTextValue: String?) {
        val bar = descriptionBar ?: return
        val label = descriptionText ?: return
        if (BuildConfig.MOBILE_UI_ENABLED || descriptionTextValue.isNullOrBlank()) {
            bar.visibility = View.GONE
        } else {
            label.text = descriptionTextValue
            bar.visibility = View.VISIBLE
        }
    }

    private fun horizontalActionRow(actions: List<Pair<Int, () -> Unit>>) {
        val filtrelenmis = if (aramaSorgusu.isBlank()) {
            actions
        } else {
            actions.filter { (titleRes, _) -> satirAramayaUyuyorMu(titleRes, null) }
        }
        if (filtrelenmis.isEmpty()) return
        bekleyenBolumuOlustur()
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(4))
        }
        filtrelenmis.forEach { (titleRes, clicked) ->
            val actionView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(170), dp(52)).apply {
                    marginEnd = dp(8)
                }
                background = AppPaletteAppearance.ayarSekmeArkaPlani(
                    this@DisplaySettingsActivity,
                    current.colorPalette,
                    masterDetail = false,
                )
                gravity = Gravity.CENTER
                isFocusable = true
                isClickable = true
                setText(titleRes)
                setTextColor(
                    AppPaletteAppearance.ayarSekmeMetinRengi(
                        getColor(R.color.text_primary),
                        getColor(R.color.text_secondary),
                    ),
                )
                textSize = 13.5f
                maxLines = 2
                setPadding(dp(12), dp(4), dp(12), dp(4))
                setOnClickListener { clicked() }
                setOnFocusChangeListener { target, focused ->
                    if (focused) updateDescriptionBar(null)
                    target.animate()
                        .scaleX(if (focused) 1.02f else 1f)
                        .scaleY(if (focused) 1.02f else 1f)
                        .setDuration(80L)
                        .start()
                }
            }
            if (firstContentFocusable == null) firstContentFocusable = actionView
            strip.addView(actionView)
        }
        val scrollStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            addView(strip)
        }
        val parent = currentCard ?: content
        parent.addView(scrollStrip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply {
            setMargins(dp(4), dp(4), dp(4), dp(4))
        })
    }

    private fun toggle(
        titleRes: Int,
        initial: Boolean,
        descriptionRes: Int? = null,
        changed: (Boolean) -> Unit,
    ) {
        if (!satirAramayaUyuyorMu(titleRes, descriptionRes)) return
        var enabled = initial
        val row = settingRow(titleRes, descriptionRes, showValueView = false)
        row.root.tag = "TOGGLE_ROW"

        val track = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(24))
            background = AppPaletteAppearance.ayarAnahtarTrackArkaPlani(
                this@DisplaySettingsActivity,
                current.colorPalette,
            )
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val thumb = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18), Gravity.START or Gravity.CENTER_VERTICAL)
            background = AppCompatResources.getDrawable(this@DisplaySettingsActivity, R.drawable.bg_settings_switch_thumb)
        }
        track.addView(thumb)
        row.root.addView(track)

        fun render(animate: Boolean) {
            track.isSelected = enabled
            track.isActivated = enabled
            val hedefX = if (enabled) dp(20).toFloat() else 0f
            if (animate) {
                thumb.animate().translationX(hedefX).setDuration(130L).start()
            } else {
                thumb.translationX = hedefX
            }
            row.root.contentDescription = "${getString(titleRes)}: ${getString(if (enabled) R.string.on else R.string.off)}"
        }
        row.root.setOnClickListener {
            enabled = !enabled
            render(animate = true)
            changed(enabled)
        }
        row.root.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                row.root.performClick()
                true
            } else false
        }
        render(animate = false)
    }

    private fun choice(
        titleRes: Int,
        labels: List<String>,
        initialIndex: Int,
        descriptionRes: Int? = null,
        changed: (Int) -> Unit,
    ) {
        if (!satirAramayaUyuyorMu(titleRes, descriptionRes)) return
        var index = initialIndex.coerceIn(labels.indices)
        val dokunmatik = dokunmatikArayuzMu()
        val row = settingRow(titleRes, descriptionRes)
        row.root.tag = "CHOICE_ROW"
        row.value.background = AppCompatResources.getDrawable(this, R.drawable.bg_settings_pill_neutral)
        row.value.setPadding(dp(12), dp(5), dp(12), dp(5))
        fun renderValue() {
            row.value.text = if (dokunmatik) labels[index] else "<  ${labels[index]}  >"
        }
        fun select(direction: Int) {
            index = (index + direction + labels.size) % labels.size
            renderValue()
            changed(index)
        }
        row.root.setOnClickListener {
            if (dokunmatik && labels.size >= 3) {
                AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
                    .setTitle(titleRes)
                    .setSingleChoiceItems(labels.toTypedArray(), index) { dialog, chosenIndex ->
                        index = chosenIndex
                        renderValue()
                        changed(index)
                        dialog.dismiss()
                    }
                    .setNegativeButton(R.string.close, null)
                    .show()
            } else {
                select(1)
            }
        }
        row.root.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> true.also { select(-1) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true.also { select(1) }
                else -> false
            }
        }
        renderValue()
    }

    private fun number(
        titleRes: Int,
        minimum: Int,
        maximum: Int,
        initial: Int,
        step: Int,
        label: (Int) -> String,
        descriptionRes: Int? = null,
        changed: (Int) -> Unit,
    ) {
        if (!satirAramayaUyuyorMu(titleRes, descriptionRes)) return
        var number = initial.coerceIn(minimum, maximum)
        val dokunmatik = dokunmatikArayuzMu()
        if (dokunmatik) {
            val row = settingRow(titleRes, descriptionRes, showValueView = false)
            row.root.tag = "NUMBER_ROW"
            row.root.isClickable = false
            val stepper = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun stepperButton(symbol: String, descRes: Int): TextView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(34))
                background = AppPaletteAppearance.ayarStepperButonArkaPlani(
                    this@DisplaySettingsActivity,
                    current.colorPalette,
                )
                gravity = Gravity.CENTER
                text = symbol
                contentDescription = getString(descRes)
                setTextColor(getColor(R.color.text_primary))
                textSize = 17f
                typeface = Typeface.DEFAULT_BOLD
                isFocusable = true
                isClickable = true
            }
            val minusBtn = stepperButton("−", R.string.settings_decrease)
            val valueLabel = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(8)
                    marginEnd = dp(8)
                }
                minWidth = dp(56)
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.text_primary))
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            val plusBtn = stepperButton("+", R.string.settings_increase)
            fun renderStepper() {
                valueLabel.text = label(number)
                minusBtn.isEnabled = number > minimum
                minusBtn.alpha = if (number > minimum) 1f else 0.35f
                plusBtn.isEnabled = number < maximum
                plusBtn.alpha = if (number < maximum) 1f else 0.35f
            }
            fun adjust(direction: Int) {
                val next = ayarDegerAdimla(number, direction, step, minimum, maximum)
                if (next == number) return
                number = next
                renderStepper()
                changed(number)
            }
            minusBtn.setOnClickListener { adjust(-1) }
            plusBtn.setOnClickListener { adjust(1) }
            stepper.addView(minusBtn)
            stepper.addView(valueLabel)
            stepper.addView(plusBtn)
            row.root.addView(stepper)
            renderStepper()
            return
        }

        val row = settingRow(titleRes, descriptionRes)
        row.root.tag = "NUMBER_ROW"
        row.value.background = AppCompatResources.getDrawable(this, R.drawable.bg_settings_pill_neutral)
        row.value.setPadding(dp(12), dp(5), dp(12), dp(5))
        fun adjust(direction: Int) {
            number = ayarDegerAdimla(number, direction, step, minimum, maximum)
            row.value.text = "<  ${label(number)}  >"
            changed(number)
        }
        row.root.setOnClickListener { adjust(1) }
        row.root.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> true.also { adjust(-1) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> true.also { adjust(1) }
                else -> false
            }
        }
        row.value.text = "<  ${label(number)}  >"
    }

    private fun millisecondsLabel(value: Int): String = if (value % 1_000 == 0) {
        getString(R.string.seconds_value, value / 1_000)
    } else {
        getString(R.string.milliseconds_value, value)
    }

    private fun experienceModeLabel(mode: ExperienceMode): String = getString(
        when (mode) {
            ExperienceMode.HYBRID_TV -> R.string.working_mode_hybrid
            ExperienceMode.IPTV_ONLY_TV -> R.string.working_mode_iptv_only
            ExperienceMode.MOBILE_TEST -> R.string.mobile_test_mode
        },
    )

    private fun settingRow(
        titleRes: Int,
        descriptionRes: Int? = null,
        showValueView: Boolean = true,
    ): SettingRow {
        bekleyenBolumuOlustur()
        val parent = currentCard ?: LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                setMargins(0, 0, 0, dp(6))
            }
            background = AppCompatResources.getDrawable(this@DisplaySettingsActivity, R.drawable.bg_settings_card)
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            content.addView(this)
            currentCard = this
        }

        if (parent.childCount > 0) {
            val divider = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(1),
                ).apply {
                    setMargins(dp(14), 0, dp(14), 0)
                }
                setBackgroundColor(Color.parseColor("#155D7180"))
            }
            parent.addView(divider)
        }

        val dokunmatik = dokunmatikArayuzMu()
        val description = descriptionRes?.let(::getString)
        val hasInlineDescription = dokunmatik && !description.isNullOrBlank()
        val row = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                if (hasInlineDescription) ViewGroup.LayoutParams.WRAP_CONTENT else dp(54),
            ).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            minimumHeight = dp(54)
            background = AppPaletteAppearance.ayarSatirArkaPlani(
                this@DisplaySettingsActivity,
                current.colorPalette,
            )
            gravity = Gravity.CENTER_VERTICAL
            orientation = LinearLayout.HORIZONTAL
            isFocusable = true
            isClickable = true
            setPadding(dp(14), dp(10), dp(12), dp(10))
            setOnFocusChangeListener { target, focused ->
                if (focused) updateDescriptionBar(description)
                target.animate()
                    .scaleX(if (focused) 1.012f else 1f)
                    .scaleY(if (focused) 1.012f else 1f)
                    .setDuration(80L)
                    .start()
            }
        }
        val titleColumn = LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
            orientation = LinearLayout.VERTICAL
            isDuplicateParentStateEnabled = true
        }
        val title = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            text = getString(titleRes)
            setTextColor(getColorStateList(R.color.settings_title_text))
            textSize = 15f
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            isDuplicateParentStateEnabled = true
        }
        titleColumn.addView(title)
        if (hasInlineDescription) {
            val descView = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(2)
                }
                text = description
                setTextColor(getColor(R.color.text_secondary))
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                isDuplicateParentStateEnabled = true
            }
            titleColumn.addView(descView)
        }
        val value = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            maxWidth = dp(240)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER
            setTextColor(getColorStateList(R.color.settings_value_text))
            textSize = 13.5f
            isDuplicateParentStateEnabled = true
            visibility = if (showValueView) View.VISIBLE else View.GONE
        }
        row.addView(titleColumn)
        if (showValueView) row.addView(value)
        parent.addView(row)
        if (firstContentFocusable == null) firstContentFocusable = row
        return SettingRow(row, value)
    }

    private fun action(
        titleRes: Int,
        initialValue: String,
        descriptionRes: Int? = null,
        clicked: (SettingRow) -> Unit,
    ): SettingRow? {
        if (!satirAramayaUyuyorMu(titleRes, descriptionRes)) return null
        val row = settingRow(titleRes, descriptionRes)
        row.root.tag = "ACTION_ROW"
        row.value.background = AppCompatResources.getDrawable(this, R.drawable.bg_settings_pill_neutral)
        row.value.setPadding(dp(12), dp(5), dp(12), dp(5))
        row.value.text = initialValue
        val chevron = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18)).apply {
                marginStart = dp(6)
            }
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = getColorStateList(R.color.text_secondary)
            contentDescription = null
        }
        row.root.addView(chevron)
        row.root.setOnClickListener { clicked(row) }
        return row
    }

    private fun info(titleRes: Int, value: String) {
        if (!satirAramayaUyuyorMu(titleRes, null)) return
        val row = settingRow(titleRes)
        row.value.text = value
        row.value.background = null
        row.value.setPadding(dp(4), dp(4), dp(4), dp(4))
        row.root.isFocusable = false
        row.root.isClickable = false
    }

    private fun checkForUpdates(row: SettingRow) {
        if (isUpdateChecking) return
        isUpdateChecking = true
        row.value.text = getString(R.string.update_checking)
        lifecycleScope.launch {
            try {
                runCatching {
                    val manager = AppUpdateManager(this@DisplaySettingsActivity)
                    val update = manager.check() ?: return@runCatching null
                    row.value.text = getString(R.string.update_downloading, update.versionName)
                    update to manager.download(update)
                }.onSuccess { result ->
                    if (result == null) {
                        row.value.text = getString(R.string.update_not_available)
                    } else {
                        row.value.text = getString(R.string.update_installing, result.first.versionName)
                        installUpdate(result.second)
                    }
                }.onFailure { error ->
                    row.value.text = getString(
                        R.string.update_failed,
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            } finally {
                isUpdateChecking = false
            }
        }
    }

    private fun syncIptvInput(row: SettingRow) {
        if (isSyncingInput) return
        val inputId = IptvInputResolver.findInputId(this)
        if (inputId == null) {
            row.value.setText(R.string.iptv_input_not_found)
            return
        }
        isSyncingInput = true
        row.value.setText(R.string.iptv_input_syncing)
        lifecycleScope.launch {
            try {
                runCatching {
                    withContext(Dispatchers.IO) {
                        IptvInputChannelSyncRepository(this@DisplaySettingsActivity).sync(inputId)
                    }
                }.onSuccess { result ->
                    row.value.text = getString(
                        R.string.iptv_input_sync_complete,
                        result.synced,
                        result.removed,
                    )
                }.onFailure { error ->
                    row.value.text = getString(
                        R.string.iptv_input_sync_failed,
                        error.message ?: error.javaClass.simpleName,
                    )
                }
            } finally {
                isSyncingInput = false
            }
        }
    }

    private fun showXmlTvManagement() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.xmltv_url_hint)
            setSingleLine()
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        fun action(text: Int) = TextView(this).apply {
            setText(text)
            setTextColor(getColor(R.color.text_primary))
            textSize = 16f
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val fileAction = action(R.string.xmltv_from_file)
        val savedAction = action(R.string.xmltv_saved_sources)
        val matchAction = action(R.string.xmltv_match_editor)
        val clearAction = action(R.string.xmltv_clear)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(TextView(this@DisplaySettingsActivity).apply {
                text = xmlTvRepository.sourceLabel() ?: getString(R.string.xmltv_not_configured)
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, 0, 0, dp(12))
            })
            addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            listOf(fileAction, savedAction, matchAction, clearAction).forEach { view ->
                addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply {
                    topMargin = dp(8)
                })
            }
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.xmltv_alternative_epg)
            .setView(container)
            .setPositiveButton(R.string.xmltv_add_url, null)
            .setNegativeButton(R.string.close, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                val scheme = runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull()
                if (scheme == "http" || scheme == "https") {
                    dialog.dismiss()
                    importXmlTv { xmlTvRepository.importUrl(url) }
                } else {
                    input.error = getString(R.string.xmltv_url_invalid)
                    input.requestFocus()
                }
            }
            fileAction.setOnClickListener {
                dialog.dismiss()
                openXmlTvFile.launch(arrayOf("application/xml", "text/xml", "*/*"))
            }
            savedAction.setOnClickListener {
                dialog.dismiss()
                showXmlTvSavedSources()
            }
            matchAction.setOnClickListener {
                dialog.dismiss()
                startActivity(Intent(this, XmlTvEpgEditorActivity::class.java))
            }
            clearAction.setOnClickListener {
                dialog.dismiss()
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { xmlTvRepository.clear() }
                    xmlTvSettingRow?.value?.setText(R.string.not_configured_short)
                    Toast.makeText(this@DisplaySettingsActivity, R.string.xmltv_cleared, Toast.LENGTH_SHORT).show()
                }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    private fun showXmlTvUrlEditor() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.xmltv_url_hint)
            setSingleLine()
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setBackgroundResource(R.drawable.bg_focusable)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(
                input,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        val dialog = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.xmltv_from_url)
            .setView(container)
            .setPositiveButton(R.string.update, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val url = input.text.toString().trim()
                val scheme = runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull()
                if (scheme == "http" || scheme == "https") {
                    dialog.dismiss()
                    importXmlTv { xmlTvRepository.importUrl(url) }
                } else {
                    input.error = getString(R.string.xmltv_url_invalid)
                    input.requestFocus()
                }
            }
            input.requestFocus()
        }
        dialog.show()
    }

    private fun showXmlTvSavedSources() {
        lifecycleScope.launch {
            val summaries = withContext(Dispatchers.IO) { xmlTvRepository.sourceSummaries() }
            if (summaries.isEmpty()) {
                Toast.makeText(this@DisplaySettingsActivity, R.string.xmltv_not_configured, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val labels = summaries.map { summary ->
                val source = summary.source
                getString(
                    R.string.xmltv_source_row_detailed,
                    source.name,
                    if (source.kind == XmlTvRepository.KIND_URL) getString(R.string.xmltv_source_url)
                    else getString(R.string.xmltv_source_file),
                    summary.channelCount,
                    summary.programCount,
                )
            }.toTypedArray()
            AlertDialog.Builder(this@DisplaySettingsActivity, R.style.Theme_TVApp_Dialog)
                .setTitle(R.string.xmltv_saved_sources)
                .setItems(labels) { _, index -> showXmlTvSourceActions(summaries[index].source) }
                .setNegativeButton(R.string.close, null)
                .show()
        }
    }

    private fun showXmlTvSourceActions(source: com.tvapp.livetv.data.local.XmlTvSourceEntity) {
        val actions = if (source.kind == XmlTvRepository.KIND_URL) {
            arrayOf(getString(R.string.update), getString(R.string.delete))
        } else {
            arrayOf(getString(R.string.delete))
        }
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(source.name)
            .setMessage(source.location)
            .setItems(actions) { _, index ->
                if (source.kind == XmlTvRepository.KIND_URL && index == 0) {
                    importXmlTv { xmlTvRepository.refreshSource(source) }
                } else {
                    lifecycleScope.launch {
                        withContext(Dispatchers.IO) { xmlTvRepository.deleteSource(source.id) }
                        xmlTvSettingRow?.value?.text = xmlTvRepository.sourceLabel()
                            ?: getString(R.string.not_configured_short)
                        Toast.makeText(this@DisplaySettingsActivity, R.string.xmltv_source_deleted, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun importXmlTv(action: () -> Int) {
        val row = xmlTvSettingRow
        row?.root?.isEnabled = false
        row?.value?.setText(R.string.xmltv_importing)
        lifecycleScope.launch {
            runCatching { withContext(Dispatchers.IO) { action() } }
                .onSuccess { count ->
                    row?.value?.text = xmlTvRepository.sourceLabel().orEmpty()
                    Toast.makeText(
                        this@DisplaySettingsActivity,
                        getString(R.string.xmltv_import_complete, count),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                .onFailure { error ->
                    row?.value?.text = xmlTvRepository.sourceLabel()
                        ?: getString(R.string.not_configured_short)
                    Toast.makeText(
                        this@DisplaySettingsActivity,
                        getString(R.string.xmltv_import_failed, error.message ?: error.javaClass.simpleName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            row?.root?.isEnabled = true
        }
    }

    private fun installUpdate(apkUri: Uri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingApkUri = apkUri
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName"),
                ),
            )
            return
        }
        startActivity(AppUpdateManager(this).installerIntent(apkUri))
    }

    override fun onResume() {
        super.onResume()
        xmlTvSettingRow?.value?.text = xmlTvRepository.sourceLabel()
            ?: getString(R.string.not_configured_short)
        val uri = pendingApkUri ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
            pendingApkUri = null
            startActivity(AppUpdateManager(this).installerIntent(uri))
        }
    }

    private fun renkPaletiSecici() {
        if (!satirAramayaUyuyorMu(R.string.color_palette, R.string.settings_desc_color_palette)) return
        bekleyenBolumuOlustur()
        val serit = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
        }
        val kartlar = mutableMapOf<AppColorPalette, LinearLayout>()
        val aciklama = getString(R.string.settings_desc_color_palette)
        AppColorPalette.entries.forEach { palet ->
            val secili = current.colorPalette == palet
            val kart = LinearLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(82), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                background = AppPaletteAppearance.paletKartArkaPlani(
                    this@DisplaySettingsActivity,
                    palet,
                    secili,
                )
                isFocusable = true
                isClickable = true
                contentDescription = "${getString(R.string.color_palette)}: ${getString(palet.adRes)}"
                setOnFocusChangeListener { target, focused ->
                    if (focused) updateDescriptionBar(aciklama)
                    target.animate()
                        .scaleX(if (focused) 1.03f else 1f)
                        .scaleY(if (focused) 1.03f else 1f)
                        .setDuration(80L)
                        .start()
                }
                setOnClickListener {
                    if (current.colorPalette == palet) return@setOnClickListener
                    update { copy(colorPalette = palet) }
                    canliPaletYenile(palet)
                }
            }
            val daire = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
                background = AppPaletteAppearance.paletDaireArkaPlani(
                    this@DisplaySettingsActivity,
                    palet.anaVurgu,
                    secili,
                )
                gravity = Gravity.CENTER
                text = if (secili) "✓" else ""
                setTextColor(Color.WHITE)
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
            }
            val ad = TextView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
                text = getString(palet.adRes)
                setTextColor(getColor(if (secili) R.color.text_primary else R.color.text_secondary))
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                if (secili) typeface = Typeface.DEFAULT_BOLD
            }
            kart.addView(daire)
            kart.addView(ad)
            kartlar[palet] = kart
            if (firstContentFocusable == null) firstContentFocusable = kart
            serit.addView(kart)
        }
        val kaydirma = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            addView(serit)
        }
        val parent = currentCard ?: content
        parent.addView(
            kaydirma,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        paletKartlari = kartlar
    }

    private var paletKartlari: Map<AppColorPalette, LinearLayout> = emptyMap()

    private fun canliPaletYenile(secilenPalet: AppColorPalette) {
        buildTabs()
        tabViews.forEachIndexed { index, tab ->
            tab.isSelected = index == selectedPage.ordinal
        }
        if (aramaSorgusu.isNotBlank()) {
            buildSearchResults()
        } else {
            buildSettings(selectedPage)
        }
        content.post {
            paletKartlari[secilenPalet]?.requestFocus()
        }
    }

    private fun showSpeedDialOverviewDialog() {
        val digits = SpeedDialMap.SLOT_ORDER
        val labels = digits.map { digit ->
            val entry = speedDialStore.entryFor(digit)
            val name = entry?.displayName ?: getString(R.string.speed_dial_slot_empty)
            "[$digit] · $name"
        }.toTypedArray()
        AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.speed_dial_title)
            .setItems(labels) { _, index ->
                val digit = digits[index]
                if (speedDialStore.entryFor(digit) != null) {
                    speedDialStore.clear(digit)
                    Toast.makeText(
                        this,
                        getString(R.string.speed_dial_removed, digit),
                        Toast.LENGTH_SHORT,
                    ).show()
                    showPage(SettingsPage.CHANNELS, moveFocusToTab = false)
                    showSpeedDialOverviewDialog()
                }
            }
            .setNegativeButton(R.string.close, null)
            .show()
    }

    private fun showWebAdminPasswordDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.web_admin_password_hint)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val builder = AlertDialog.Builder(this, R.style.Theme_TVApp_Dialog)
            .setTitle(R.string.web_admin_permanent_password)
            .setView(input)
            .setPositiveButton(R.string.save) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.length < 4) {
                    Toast.makeText(this, R.string.web_admin_password_too_short, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                webAdminStore.setPermanentPassword(raw)
                markChanged()
                Toast.makeText(this, R.string.web_admin_password_saved, Toast.LENGTH_SHORT).show()
                showPage(SettingsPage.IPTV_EPG, moveFocusToTab = false)
            }
            .setNegativeButton(R.string.close, null)
        if (webAdminStore.hasPermanentPassword) {
            builder.setNeutralButton(R.string.web_admin_password_clear) { _, _ ->
                webAdminStore.setPermanentPassword(null)
                markChanged()
                Toast.makeText(this, R.string.web_admin_password_cleared, Toast.LENGTH_SHORT).show()
                showPage(SettingsPage.IPTV_EPG, moveFocusToTab = false)
            }
        }
        builder.show()
    }

    private fun update(transform: DisplayPreferences.() -> DisplayPreferences) {
        current = current.transform()
        displayStore.save(current)
        markChanged()
    }

    private fun markChanged() {
        changed = true
        setResult(Activity.RESULT_OK)
    }

    override fun dispatchKeyEvent(rawEvent: KeyEvent): Boolean {
        val event = rawEvent.asTvRemoteEvent()
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (isMasterDetail) {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    val focused = currentFocus
                    if (focused != null && isDescendantOf(focused, findViewById(R.id.settings_scroll))) {
                        tabViews.getOrNull(selectedPage.ordinal)?.requestFocus()
                        return true
                    }
                } else if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    val focused = currentFocus
                    if (focused != null && isDescendantOf(focused, findViewById(R.id.settings_scroll))) {
                        val isAdjuster = focused.tag == "CHOICE_ROW" || focused.tag == "NUMBER_ROW"
                        if (!isAdjuster) {
                            tabViews.getOrNull(selectedPage.ordinal)?.requestFocus()
                            return true
                        }
                    }
                }
            } else {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && firstContentFocusable?.hasFocus() == true) {
                    tabViews.getOrNull(selectedPage.ordinal)?.requestFocus()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(child: View, parent: View?): Boolean {
        if (parent == null) return false
        var current: View? = child
        while (current != null) {
            if (current == parent) return true
            val p = current.parent
            current = if (p is View) p else null
        }
        return false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(STATE_PAGE, selectedPage.ordinal)
        super.onSaveInstanceState(outState)
    }

    private fun languageLabel(language: AppLanguage): String = when (language) {
        AppLanguage.SYSTEM -> getString(R.string.system_language)
        AppLanguage.TURKISH -> getString(R.string.turkish)
        AppLanguage.ENGLISH -> getString(R.string.english)
    }

    private fun percentLabel(value: Int) = getString(R.string.percent_value, value)

    private fun durationLabel(value: Int) = if (value == 0) {
        getString(R.string.always_visible)
    } else getString(R.string.seconds_value, value)

    private fun timerLabel(value: Int) = if (value == 0) {
        getString(R.string.off)
    } else getString(R.string.minutes_value, value)

    private fun cacheSizeLabel(bytes: Long): String = getString(
        R.string.logo_cache_usage,
        bytes / (1_024L * 1_024L),
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun finish() {
        if (changed) setResult(Activity.RESULT_OK)
        super.finish()
    }

    private data class SettingRow(val root: LinearLayout, val value: TextView)

    private enum class SettingsPage(
        @StringRes val titleRes: Int,
        @DrawableRes val iconRes: Int,
    ) {
        APPEARANCE(R.string.settings_tab_appearance, R.drawable.ic_tv),
        CHANNELS(R.string.settings_tab_channels, R.drawable.ic_list),
        IPTV_EPG(R.string.settings_tab_iptv_epg, R.drawable.ic_iptv_library),
        SYSTEM(R.string.settings_tab_system, R.drawable.ic_settings),
        ;

        fun offset(direction: Int): SettingsPage {
            val pages = entries
            return pages[(ordinal + direction + pages.size) % pages.size]
        }
    }

    private companion object {
        const val STATE_PAGE = "settings_page"
    }
}
