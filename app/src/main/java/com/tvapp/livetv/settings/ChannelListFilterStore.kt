package com.tvapp.livetv.settings

import android.content.Context

enum class ChannelSourceFilter { ALL, SATELLITE, RADIO, IPTV, FAVORITES }

data class NormalListFilterOptions(
    val hideRadio: Boolean = false,
    val onlyFree: Boolean = false,
    val onlyEncrypted: Boolean = false,
    val hideBrokenIptv: Boolean = false,
    val hideLocked: Boolean = false,
) {
    val activeCount: Int
        get() = listOf(
            hideRadio,
            onlyFree,
            onlyEncrypted,
            hideBrokenIptv,
            hideLocked,
        ).count { it }

    val hasAnyActive: Boolean
        get() = activeCount > 0
}

data class ChannelListFilterPreferences(
    val source: ChannelSourceFilter = ChannelSourceFilter.ALL,
    val favoritesOnly: Boolean = false,
    val options: NormalListFilterOptions = NormalListFilterOptions(),
)

class ChannelListFilterStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun load(): ChannelListFilterPreferences = ChannelListFilterPreferences(
        source = runCatching {
            ChannelSourceFilter.valueOf(
                preferences.getString(KEY_SOURCE, ChannelSourceFilter.ALL.name).orEmpty(),
            )
        }.getOrDefault(ChannelSourceFilter.ALL),
        favoritesOnly = preferences.getBoolean(KEY_FAVORITES, false),
        options = NormalListFilterOptions(
            hideRadio = preferences.getBoolean(KEY_HIDE_RADIO, false),
            onlyFree = preferences.getBoolean(KEY_ONLY_FREE, false),
            onlyEncrypted = preferences.getBoolean(KEY_ONLY_ENCRYPTED, false),
            hideBrokenIptv = preferences.getBoolean(KEY_HIDE_BROKEN_IPTV, false),
            hideLocked = preferences.getBoolean(KEY_HIDE_LOCKED, false),
        ),
    )

    fun save(source: ChannelSourceFilter, favoritesOnly: Boolean) {
        preferences.edit()
            .putString(KEY_SOURCE, source.name)
            .putBoolean(KEY_FAVORITES, favoritesOnly)
            .apply()
    }

    fun saveOptions(options: NormalListFilterOptions) {
        preferences.edit()
            .putBoolean(KEY_HIDE_RADIO, options.hideRadio)
            .putBoolean(KEY_ONLY_FREE, options.onlyFree)
            .putBoolean(KEY_ONLY_ENCRYPTED, options.onlyEncrypted)
            .putBoolean(KEY_HIDE_BROKEN_IPTV, options.hideBrokenIptv)
            .putBoolean(KEY_HIDE_LOCKED, options.hideLocked)
            .apply()
    }

    companion object {
        private const val PREFERENCES_NAME = "channel_list_filter"
        private const val KEY_SOURCE = "source"
        private const val KEY_FAVORITES = "favorites_only"
        private const val KEY_HIDE_RADIO = "hide_radio"
        private const val KEY_ONLY_FREE = "only_free"
        private const val KEY_ONLY_ENCRYPTED = "only_encrypted"
        private const val KEY_HIDE_BROKEN_IPTV = "hide_broken_iptv"
        private const val KEY_HIDE_LOCKED = "hide_locked"
    }
}
