package com.tvapp.livetv.settings

import android.content.Context

enum class InfoBarPosition { TOP, BOTTOM }
enum class ChannelPanelSide { LEFT, RIGHT }

data class DisplayPreferences(
    val osdTheme: OsdTheme = OsdTheme.DEFAULT,
    val colorPalette: AppColorPalette = AppColorPalette.OCEAN_BLUE,
    val infoBarPosition: InfoBarPosition = InfoBarPosition.TOP,
    val showCurrentProgram: Boolean = true,
    val showNextProgram: Boolean = true,
    val showChannelLogo: Boolean = true,
    val showChannelProgram: Boolean = true,
    val showChannelProgress: Boolean = true,
    val showChannelSourceBadge: Boolean = false,
    val channelPanelSide: ChannelPanelSide = ChannelPanelSide.LEFT,
    val infoBarOpacityPercent: Int = 90,
    val channelPanelOpacityPercent: Int = 90,
    val infoBarDurationSeconds: Int = 6,
    val channelFocusAutoTune: Boolean = true,
    val channelAlphabetNavigation: Boolean = false,
    val channelFocusTuneDelayMillis: Int = 1_500,
    val subtitlesEnabled: Boolean = false,
    val launchOnBoot: Boolean = false,
    val verboseRemoteKeyLogging: Boolean = false,
    val preferredAudioLanguage: String? = null,
    val preferredSubtitleLanguage: String? = null,
    val showDiagnosticsOverlay: Boolean = false,
    /** While tuning a new channel, keep the screen black and the infobar up
     *  until the new channel really renders; hides the previous channel's
     *  video freezing under the OSD. */
    val blackScreenWhileTuning: Boolean = false,
    val vodFallbackToBrowser: Boolean = true,
)

class DisplayPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        "display-preferences",
        Context.MODE_PRIVATE,
    )

    fun load(): DisplayPreferences = DisplayPreferences(
        osdTheme = OsdTheme.fromName(preferences.getString(KEY_OSD_THEME, null)),
        colorPalette = AppColorPalette.fromName(preferences.getString(KEY_COLOR_PALETTE, null)),
        infoBarPosition = enumValueOrDefault(
            preferences.getString(KEY_INFO_POSITION, null),
            InfoBarPosition.TOP,
        ),
        showCurrentProgram = preferences.getBoolean(KEY_SHOW_CURRENT, true),
        showNextProgram = preferences.getBoolean(KEY_SHOW_NEXT, true),
        showChannelLogo = preferences.getBoolean(KEY_SHOW_CHANNEL_LOGO, true),
        showChannelProgram = preferences.getBoolean(KEY_SHOW_CHANNEL_PROGRAM, true),
        showChannelProgress = preferences.getBoolean(KEY_SHOW_CHANNEL_PROGRESS, true),
        showChannelSourceBadge = preferences.getBoolean(KEY_SHOW_SOURCE_BADGE, false),
        channelPanelSide = enumValueOrDefault(
            preferences.getString(KEY_PANEL_SIDE, null),
            ChannelPanelSide.LEFT,
        ),
        infoBarOpacityPercent = preferences.getInt(
            KEY_INFO_OPACITY,
            preferences.getInt(KEY_LEGACY_OPACITY, 90),
        ).coerceIn(30, 100),
        channelPanelOpacityPercent = preferences.getInt(
            KEY_PANEL_OPACITY,
            preferences.getInt(KEY_LEGACY_OPACITY, 90),
        ).coerceIn(30, 100),
        infoBarDurationSeconds = preferences.getInt(KEY_DURATION, 6).coerceIn(0, 15),
        channelFocusAutoTune = preferences.getBoolean(KEY_CHANNEL_FOCUS_AUTO_TUNE, true),
        channelAlphabetNavigation = preferences.getBoolean(KEY_CHANNEL_ALPHABET_NAVIGATION, false),
        channelFocusTuneDelayMillis = preferences.getInt(
            KEY_CHANNEL_FOCUS_TUNE_DELAY,
            1_500,
        ).coerceIn(500, 5_000),
        subtitlesEnabled = preferences.getBoolean(KEY_SUBTITLES_ENABLED, false),
        launchOnBoot = preferences.getBoolean(KEY_LAUNCH_ON_BOOT, false),
        verboseRemoteKeyLogging = preferences.getBoolean(KEY_VERBOSE_REMOTE_KEY_LOGGING, false),
        preferredAudioLanguage = preferences.getString(KEY_AUDIO_LANGUAGE, null),
        preferredSubtitleLanguage = preferences.getString(KEY_SUBTITLE_LANGUAGE, null),
        showDiagnosticsOverlay = preferences.getBoolean(KEY_SHOW_DIAGNOSTICS_OVERLAY, false),
        blackScreenWhileTuning = preferences.getBoolean(KEY_BLACK_SCREEN_WHILE_TUNING, false),
        vodFallbackToBrowser = preferences.getBoolean(KEY_VOD_FALLBACK_TO_BROWSER, true),
    )

    fun save(displayPreferences: DisplayPreferences) {
        preferences.edit()
            .putString(KEY_OSD_THEME, displayPreferences.osdTheme.name)
            .putString(KEY_COLOR_PALETTE, displayPreferences.colorPalette.name)
            .putString(KEY_INFO_POSITION, displayPreferences.infoBarPosition.name)
            .putBoolean(KEY_SHOW_CURRENT, displayPreferences.showCurrentProgram)
            .putBoolean(KEY_SHOW_NEXT, displayPreferences.showNextProgram)
            .putBoolean(KEY_SHOW_CHANNEL_LOGO, displayPreferences.showChannelLogo)
            .putBoolean(KEY_SHOW_CHANNEL_PROGRAM, displayPreferences.showChannelProgram)
            .putBoolean(KEY_SHOW_CHANNEL_PROGRESS, displayPreferences.showChannelProgress)
            .putBoolean(KEY_SHOW_SOURCE_BADGE, displayPreferences.showChannelSourceBadge)
            .putString(KEY_PANEL_SIDE, displayPreferences.channelPanelSide.name)
            .putInt(KEY_INFO_OPACITY, displayPreferences.infoBarOpacityPercent.coerceIn(30, 100))
            .putInt(
                KEY_PANEL_OPACITY,
                displayPreferences.channelPanelOpacityPercent.coerceIn(30, 100),
            )
            .putInt(KEY_DURATION, displayPreferences.infoBarDurationSeconds.coerceIn(0, 15))
            .putBoolean(KEY_CHANNEL_FOCUS_AUTO_TUNE, displayPreferences.channelFocusAutoTune)
            .putBoolean(KEY_CHANNEL_ALPHABET_NAVIGATION, displayPreferences.channelAlphabetNavigation)
            .putInt(
                KEY_CHANNEL_FOCUS_TUNE_DELAY,
                displayPreferences.channelFocusTuneDelayMillis.coerceIn(500, 5_000),
            )
            .putBoolean(KEY_SUBTITLES_ENABLED, displayPreferences.subtitlesEnabled)
            .putBoolean(KEY_LAUNCH_ON_BOOT, displayPreferences.launchOnBoot)
            .putBoolean(
                KEY_VERBOSE_REMOTE_KEY_LOGGING,
                displayPreferences.verboseRemoteKeyLogging,
            )
            .putString(KEY_AUDIO_LANGUAGE, displayPreferences.preferredAudioLanguage)
            .putString(KEY_SUBTITLE_LANGUAGE, displayPreferences.preferredSubtitleLanguage)
            .putBoolean(KEY_SHOW_DIAGNOSTICS_OVERLAY, displayPreferences.showDiagnosticsOverlay)
            .putBoolean(KEY_BLACK_SCREEN_WHILE_TUNING, displayPreferences.blackScreenWhileTuning)
            .putBoolean(KEY_VOD_FALLBACK_TO_BROWSER, displayPreferences.vodFallbackToBrowser)
            .apply()
    }

    fun updateTrackPreferences(
        subtitlesEnabled: Boolean? = null,
        audioLanguage: String? = null,
        subtitleLanguage: String? = null,
    ) {
        preferences.edit().apply {
            subtitlesEnabled?.let { putBoolean(KEY_SUBTITLES_ENABLED, it) }
            audioLanguage?.let { putString(KEY_AUDIO_LANGUAGE, it) }
            subtitleLanguage?.let { putString(KEY_SUBTITLE_LANGUAGE, it) }
        }.apply()
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(value: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == value } ?: fallback

    private companion object {
        const val KEY_OSD_THEME = "osd-theme"
        const val KEY_COLOR_PALETTE = "color-palette"
        const val KEY_INFO_POSITION = "info-position"
        const val KEY_SHOW_CURRENT = "show-current-program"
        const val KEY_SHOW_NEXT = "show-next-program"
        const val KEY_SHOW_CHANNEL_LOGO = "show-channel-logo"
        const val KEY_SHOW_CHANNEL_PROGRAM = "show-channel-program"
        const val KEY_SHOW_CHANNEL_PROGRESS = "show-channel-progress"
        const val KEY_SHOW_SOURCE_BADGE = "show-channel-source-badge"
        const val KEY_PANEL_SIDE = "channel-panel-side"
        const val KEY_INFO_OPACITY = "info-opacity"
        const val KEY_PANEL_OPACITY = "panel-opacity"
        const val KEY_LEGACY_OPACITY = "overlay-opacity"
        const val KEY_DURATION = "info-duration"
        const val KEY_CHANNEL_FOCUS_AUTO_TUNE = "channel-focus-auto-tune"
        const val KEY_CHANNEL_ALPHABET_NAVIGATION = "channel-alphabet-navigation"
        const val KEY_CHANNEL_FOCUS_TUNE_DELAY = "channel-focus-tune-delay"
        const val KEY_SUBTITLES_ENABLED = "subtitles-enabled"
        const val KEY_LAUNCH_ON_BOOT = "launch-on-boot"
        const val KEY_VERBOSE_REMOTE_KEY_LOGGING = "verbose-remote-key-logging"
        const val KEY_AUDIO_LANGUAGE = "audio-language"
        const val KEY_SUBTITLE_LANGUAGE = "subtitle-language"
        const val KEY_SHOW_DIAGNOSTICS_OVERLAY = "show-diagnostics-overlay"
        const val KEY_BLACK_SCREEN_WHILE_TUNING = "black-screen-while-tuning"
        const val KEY_VOD_FALLBACK_TO_BROWSER = "vod-fallback-to-browser"
    }
}
