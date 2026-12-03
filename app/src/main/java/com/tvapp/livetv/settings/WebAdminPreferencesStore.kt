package com.tvapp.livetv.settings

import android.content.Context

class WebAdminPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    var alwaysOnEnabled: Boolean
        get() = preferences.getBoolean(KEY_ALWAYS_ON, false)
        set(value) {
            preferences.edit().putBoolean(KEY_ALWAYS_ON, value).apply()
        }

    private companion object {
        const val PREFERENCES_NAME = "web-admin-preferences"
        const val KEY_ALWAYS_ON = "always-on-enabled"
    }
}
