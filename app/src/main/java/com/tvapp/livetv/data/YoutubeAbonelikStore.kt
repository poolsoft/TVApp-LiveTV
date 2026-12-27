package com.tvapp.livetv.data

import android.content.Context
import com.tvapp.livetv.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

data class YoutubeTakipKanali(
    val kanalId: String,
    val ad: String,
    val handle: String = "",
    val logoUrl: String = "",
    val favori: Boolean = false,
)

/**
 * Takip edilen YouTube kanallarini ve opsiyonel Google OAuth TV oturum bilgilerini yerel olarak saklar.
 * Token ve gizli anahtarlar hicbir zaman loglanmaz veya disa aktarilmaz.
 */
class YoutubeAbonelikStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_ADI, Context.MODE_PRIVATE)

    fun kanallariOku(): List<YoutubeTakipKanali> {
        val ham = prefs.getString(KEY_KANALLAR, null).orEmpty()
        if (ham.isBlank()) return emptyList()
        return runCatching {
            val dizi = JSONArray(ham)
            buildList {
                for (i in 0 until dizi.length()) {
                    val obj = dizi.optJSONObject(i) ?: continue
                    val id = obj.optString("kanalId").trim()
                    if (id.isBlank()) continue
                    add(
                        YoutubeTakipKanali(
                            kanalId = id,
                            ad = obj.optString("ad").ifBlank { id },
                            handle = obj.optString("handle"),
                            logoUrl = obj.optString("logoUrl"),
                            favori = obj.optBoolean("favori", false),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun kanalEkle(kanal: YoutubeTakipKanali): Boolean {
        val id = kanal.kanalId.trim()
        if (id.isBlank()) return false
        val mevcut = kanallariOku().toMutableList()
        val index = mevcut.indexOfFirst { it.kanalId == id }
        val temiz = kanal.copy(
            kanalId = id,
            ad = kanal.ad.trim().ifBlank { id },
            handle = kanal.handle.trim(),
            logoUrl = kanal.logoUrl.trim(),
        )
        if (index >= 0) {
            val eski = mevcut[index]
            mevcut[index] = eski.copy(
                ad = if (temiz.ad != id) temiz.ad else eski.ad,
                handle = temiz.handle.ifBlank { eski.handle },
                logoUrl = temiz.logoUrl.ifBlank { eski.logoUrl },
            )
            kanallariKaydet(mevcut)
            return false
        }
        if (mevcut.size >= MAX_KANAL) return false
        mevcut.add(0, temiz)
        kanallariKaydet(mevcut)
        return true
    }

    fun kanallariBirlestir(yeniler: List<YoutubeTakipKanali>): Int {
        if (yeniler.isEmpty()) return 0
        val mevcut = kanallariOku().associateBy { it.kanalId }.toMutableMap()
        var eklenen = 0
        for (yeni in yeniler) {
            val id = yeni.kanalId.trim()
            if (id.isBlank()) continue
            val eski = mevcut[id]
            if (eski == null) {
                if (mevcut.size >= MAX_KANAL) break
                mevcut[id] = yeni.copy(
                    kanalId = id,
                    ad = yeni.ad.trim().ifBlank { id },
                )
                eklenen++
            } else {
                mevcut[id] = eski.copy(
                    ad = yeni.ad.trim().takeIf { it.isNotBlank() && it != id } ?: eski.ad,
                    handle = yeni.handle.trim().ifBlank { eski.handle },
                    logoUrl = yeni.logoUrl.trim().ifBlank { eski.logoUrl },
                )
            }
        }
        kanallariKaydet(mevcut.values.sortedBy { it.ad.lowercase() })
        return eklenen
    }

    fun kanalSil(kanalId: String): Boolean {
        val mevcut = kanallariOku()
        val kalan = mevcut.filterNot { it.kanalId == kanalId.trim() }
        if (kalan.size == mevcut.size) return false
        kanallariKaydet(kalan)
        return true
    }

    fun favoriDegistir(kanalId: String): Boolean {
        val id = kanalId.trim()
        val mevcut = kanallariOku().toMutableList()
        val index = mevcut.indexOfFirst { it.kanalId == id }
        if (index < 0) return false
        val yeniDurum = !mevcut[index].favori
        mevcut[index] = mevcut[index].copy(favori = yeniDurum)
        kanallariKaydet(mevcut)
        return yeniDurum
    }

    fun kanallariTemizle() {
        prefs.edit().remove(KEY_KANALLAR).apply()
    }

    fun oauthAyarKaydet(clientId: String, clientSecret: String) {
        val editor = prefs.edit().putString(KEY_OAUTH_CLIENT_ID, clientId.trim())
        if (clientSecret.isNotBlank()) {
            editor.putString(KEY_OAUTH_CLIENT_SECRET, clientSecret.trim())
        }
        editor.apply()
    }

    fun oauthClientIdOku(): String =
        prefs.getString(KEY_OAUTH_CLIENT_ID, "").orEmpty().trim()
            .ifBlank { BuildConfig.YOUTUBE_OAUTH_CLIENT_ID.trim() }

    fun oauthClientSecretOku(): String =
        prefs.getString(KEY_OAUTH_CLIENT_SECRET, "").orEmpty().trim()
            .ifBlank { BuildConfig.YOUTUBE_OAUTH_CLIENT_SECRET.trim() }

    fun oauthGomuluAnahtarVarMi(): Boolean =
        BuildConfig.YOUTUBE_OAUTH_CLIENT_ID.isNotBlank()

    fun oauthClientIdOzet(): String {
        val id = oauthClientIdOku()
        if (id.isBlank()) return ""
        return if (id.length <= 16) id else "...${id.takeLast(16)}"
    }

    fun oauthTokenKaydet(accessToken: String, refreshToken: String?, expiresInSec: Long) {
        val bitisMs = System.currentTimeMillis() + (expiresInSec.coerceAtLeast(60L) - 60L) * 1000L
        val editor = prefs.edit()
            .putString(KEY_OAUTH_ACCESS_TOKEN, accessToken.trim())
            .putLong(KEY_OAUTH_EXPIRES_AT, bitisMs)
        if (!refreshToken.isNullOrBlank()) {
            editor.putString(KEY_OAUTH_REFRESH_TOKEN, refreshToken.trim())
        }
        editor.apply()
    }

    fun oauthAccessTokenOku(): String = prefs.getString(KEY_OAUTH_ACCESS_TOKEN, "").orEmpty()

    fun oauthRefreshTokenOku(): String = prefs.getString(KEY_OAUTH_REFRESH_TOKEN, "").orEmpty()

    fun oauthTokenSuresiDolduMu(simdiMs: Long = System.currentTimeMillis()): Boolean {
        val token = oauthAccessTokenOku()
        if (token.isBlank()) return true
        val bitisMs = prefs.getLong(KEY_OAUTH_EXPIRES_AT, 0L)
        return simdiMs >= bitisMs
    }

    fun oauthYapilandirildiMi(): Boolean = oauthClientIdOku().isNotBlank()

    fun oauthBagliMi(): Boolean =
        oauthAccessTokenOku().isNotBlank() || oauthRefreshTokenOku().isNotBlank()

    fun oauthBaglantiKes() {
        prefs.edit()
            .remove(KEY_OAUTH_ACCESS_TOKEN)
            .remove(KEY_OAUTH_REFRESH_TOKEN)
            .remove(KEY_OAUTH_EXPIRES_AT)
            .apply()
    }

    fun oauthTemizle() {
        prefs.edit()
            .remove(KEY_OAUTH_CLIENT_ID)
            .remove(KEY_OAUTH_CLIENT_SECRET)
            .remove(KEY_OAUTH_ACCESS_TOKEN)
            .remove(KEY_OAUTH_REFRESH_TOKEN)
            .remove(KEY_OAUTH_EXPIRES_AT)
            .apply()
    }

    private fun kanallariKaydet(kanallar: List<YoutubeTakipKanali>) {
        val dizi = JSONArray()
        kanallar.take(MAX_KANAL).forEach { kanal ->
            dizi.put(
                JSONObject()
                    .put("kanalId", kanal.kanalId)
                    .put("ad", kanal.ad)
                    .put("handle", kanal.handle)
                    .put("logoUrl", kanal.logoUrl)
                    .put("favori", kanal.favori),
            )
        }
        prefs.edit().putString(KEY_KANALLAR, dizi.toString()).apply()
    }

    companion object {
        private const val PREFS_ADI = "youtube-live-client"
        private const val KEY_KANALLAR = "takip_kanallari_json"
        private const val KEY_OAUTH_CLIENT_ID = "oauth_client_id"
        private const val KEY_OAUTH_CLIENT_SECRET = "oauth_client_secret"
        private const val KEY_OAUTH_ACCESS_TOKEN = "oauth_access_token"
        private const val KEY_OAUTH_REFRESH_TOKEN = "oauth_refresh_token"
        private const val KEY_OAUTH_EXPIRES_AT = "oauth_expires_at_ms"
        private const val MAX_KANAL = 500
        private val KANAL_ID_DESENI = Regex("UC[A-Za-z0-9_-]{22}")

        /**
         * Google Takeout abonelikler.csv / subscriptions.csv icerigini ayristirir.
         */
        fun takeoutCsvAyristir(csvMetin: String): List<YoutubeTakipKanali> {
            if (csvMetin.isBlank()) return emptyList()
            val sonuc = LinkedHashMap<String, YoutubeTakipKanali>()
            val satirlar = csvMetin.lineSequence()
                .map { it.trim('\uFEFF', ' ', '\r') }
                .filter { it.isNotBlank() }
                .toList()

            satirlar.forEachIndexed { index, satir ->
                val sutunlar = csvSatirAyristir(satir)
                if (sutunlar.isEmpty()) return@forEachIndexed
                val eslesenId = sutunlar.asSequence()
                    .mapNotNull { KANAL_ID_DESENI.find(it)?.value }
                    .firstOrNull()
                if (eslesenId == null) {
                    // Baslik veya gecersiz satir
                    if (index == 0) return@forEachIndexed
                    return@forEachIndexed
                }
                val baslik = sutunlar.lastOrNull {
                    it.isNotBlank() &&
                        !it.startsWith("http", ignoreCase = true) &&
                        !KANAL_ID_DESENI.matches(it.trim())
                }?.trim().orEmpty()
                if (!sonuc.containsKey(eslesenId)) {
                    sonuc[eslesenId] = YoutubeTakipKanali(
                        kanalId = eslesenId,
                        ad = baslik.ifBlank { eslesenId },
                    )
                }
            }
            return sonuc.values.toList()
        }

        private fun csvSatirAyristir(satir: String): List<String> {
            val alanlar = ArrayList<String>(4)
            val tampon = StringBuilder()
            var tirnakIcinde = false
            var i = 0
            while (i < satir.length) {
                val ch = satir[i]
                when {
                    ch == '"' -> {
                        if (tirnakIcinde && i + 1 < satir.length && satir[i + 1] == '"') {
                            tampon.append('"')
                            i++
                        } else {
                            tirnakIcinde = !tirnakIcinde
                        }
                    }
                    ch == ',' && !tirnakIcinde -> {
                        alanlar.add(tampon.toString().trim())
                        tampon.setLength(0)
                    }
                    else -> tampon.append(ch)
                }
                i++
            }
            alanlar.add(tampon.toString().trim())
            return alanlar
        }
    }
}
