package com.tvapp.livetv.settings

import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom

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

    val hasPermanentPassword: Boolean
        get() = !preferences.getString(KEY_PASSWORD_HASH, null).isNullOrBlank()

    fun setPermanentPassword(rawPassword: String?) {
        val cleaned = rawPassword?.trim().orEmpty()
        if (cleaned.isEmpty()) {
            preferences.edit()
                .remove(KEY_PASSWORD_HASH)
                .remove(KEY_PASSWORD_SALT)
                .apply()
            return
        }
        val saltBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltHex = saltBytes.joinToString("") { "%02x".format(it) }
        val hashHex = hashPassword(saltHex, cleaned)
        preferences.edit()
            .putString(KEY_PASSWORD_SALT, saltHex)
            .putString(KEY_PASSWORD_HASH, hashHex)
            .apply()
    }

    fun verifyPermanentPassword(candidate: String): Boolean {
        val savedHash = preferences.getString(KEY_PASSWORD_HASH, null)?.takeIf { it.isNotBlank() }
            ?: return false
        val savedSalt = preferences.getString(KEY_PASSWORD_SALT, null)?.takeIf { it.isNotBlank() }
            ?: return false
        val candidateHash = hashPassword(savedSalt, candidate.trim())
        return MessageDigest.isEqual(
            candidateHash.toByteArray(Charsets.UTF_8),
            savedHash.toByteArray(Charsets.UTF_8),
        )
    }

    internal companion object {
        const val PREFERENCES_NAME = "web-admin-preferences"
        const val KEY_ALWAYS_ON = "always-on-enabled"
        const val KEY_PASSWORD_HASH = "permanent-password-hash"
        const val KEY_PASSWORD_SALT = "permanent-password-salt"

        fun hashPassword(saltHex: String, rawPassword: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = digest.digest("$saltHex:$rawPassword".toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
