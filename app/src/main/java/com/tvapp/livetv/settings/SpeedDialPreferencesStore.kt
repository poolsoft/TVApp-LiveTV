package com.tvapp.livetv.settings

import android.content.Context

data class SpeedDialEntry(
    val digit: Int,
    val sourceKey: String,
    val displayName: String,
)

internal class SpeedDialMap {
    private val entries = mutableMapOf<Int, SpeedDialEntry>()

    fun entryFor(digit: Int): SpeedDialEntry? = entries[digit]

    fun digitFor(sourceKey: String): Int? =
        entries.values.firstOrNull { it.sourceKey == sourceKey }?.digit

    fun allEntries(): List<SpeedDialEntry> =
        SLOT_ORDER.mapNotNull { entries[it] }

    fun assign(digit: Int, sourceKey: String, displayName: String): List<Int> {
        if (digit !in 0..9 || sourceKey.isBlank()) return emptyList()
        val cleared = entries.values
            .filter { it.sourceKey == sourceKey && it.digit != digit }
            .map { it.digit }
        cleared.forEach { entries.remove(it) }
        entries[digit] = SpeedDialEntry(digit, sourceKey, displayName)
        return cleared
    }

    fun clear(digit: Int): Boolean = entries.remove(digit) != null

    companion object {
        val SLOT_ORDER = listOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0)
    }
}

class SpeedDialPreferencesStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    private fun loadMap(): SpeedDialMap = SpeedDialMap().apply {
        for (digit in 0..9) {
            val key = preferences.getString("$KEY_PREFIX$digit", null) ?: continue
            val name = preferences.getString("$NAME_PREFIX$digit", null).orEmpty()
            if (key.isNotBlank()) assign(digit, key, name)
        }
    }

    fun entryFor(digit: Int): SpeedDialEntry? {
        if (digit !in 0..9) return null
        val key = preferences.getString("$KEY_PREFIX$digit", null)?.takeIf { it.isNotBlank() }
            ?: return null
        val name = preferences.getString("$NAME_PREFIX$digit", null).orEmpty()
        return SpeedDialEntry(digit, key, name)
    }

    fun digitFor(sourceKey: String): Int? = loadMap().digitFor(sourceKey)

    fun allEntries(): List<SpeedDialEntry> = loadMap().allEntries()

    fun assign(digit: Int, sourceKey: String, displayName: String) {
        if (digit !in 0..9 || sourceKey.isBlank()) return
        val map = loadMap()
        val cleared = map.assign(digit, sourceKey, displayName)
        preferences.edit().apply {
            cleared.forEach { oldDigit ->
                remove("$KEY_PREFIX$oldDigit")
                remove("$NAME_PREFIX$oldDigit")
            }
            putString("$KEY_PREFIX$digit", sourceKey)
            putString("$NAME_PREFIX$digit", displayName)
        }.apply()
    }

    fun clear(digit: Int) {
        if (digit !in 0..9) return
        preferences.edit()
            .remove("$KEY_PREFIX$digit")
            .remove("$NAME_PREFIX$digit")
            .apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "speed-dial-preferences"
        const val KEY_PREFIX = "key_"
        const val NAME_PREFIX = "name_"
    }
}
