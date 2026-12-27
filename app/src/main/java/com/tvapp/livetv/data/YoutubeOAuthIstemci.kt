package com.tvapp.livetv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class CihazKoduYaniti(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int,
)

sealed class TokenSorguSonucu {
    data class Basarili(
        val accessToken: String,
        val refreshToken: String?,
        val expiresInSec: Long,
    ) : TokenSorguSonucu()

    data object Bekliyor : TokenSorguSonucu()
    data object Yavasla : TokenSorguSonucu()
    data class Hata(val kod: String) : TokenSorguSonucu()
}

/**
 * Opsiyonel Google OAuth 2.0 TV (Limited Input) Device Flow ve YouTube Data API v3 abonelik istemcisi.
 * Hicbir token veya gizli anahtar loglanmaz.
 */
object YoutubeOAuthIstemci {

    private const val DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val SUBSCRIPTIONS_URL = "https://www.googleapis.com/youtube/v3/subscriptions"
    private const val YOUTUBE_READONLY_SCOPE = "https://www.googleapis.com/auth/youtube.readonly"
    private const val DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"
    private const val ZAMAN_ASIMI_MS = 10_000

    suspend fun cihazKoduIste(clientId: String): CihazKoduYaniti = withContext(Dispatchers.IO) {
        val govde = formGovdesi(
            "client_id" to clientId.trim(),
            "scope" to YOUTUBE_READONLY_SCOPE,
        )
        val (kod, yanit) = postForm(DEVICE_CODE_URL, govde)
        val json = JSONObject(yanit)
        if (kod !in 200..299) {
            val hata = json.optString("error_description").ifBlank { json.optString("error", "HTTP $kod") }
            throw IllegalStateException(hata)
        }
        CihazKoduYaniti(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            verificationUrl = json.optString("verification_url").ifBlank { "https://www.google.com/device" },
            expiresInSec = json.optInt("expires_in", 600),
            intervalSec = json.optInt("interval", 5).coerceAtLeast(3),
        )
    }

    suspend fun tokenSorgula(
        clientId: String,
        clientSecret: String,
        deviceCode: String,
    ): TokenSorguSonucu = withContext(Dispatchers.IO) {
        val parametreler = mutableListOf(
            "client_id" to clientId.trim(),
            "device_code" to deviceCode,
            "grant_type" to DEVICE_GRANT_TYPE,
        )
        if (clientSecret.isNotBlank()) {
            parametreler.add("client_secret" to clientSecret.trim())
        }
        val (kod, yanit) = postForm(TOKEN_URL, formGovdesi(*parametreler.toTypedArray()))
        val json = runCatching { JSONObject(yanit) }.getOrNull() ?: return@withContext TokenSorguSonucu.Hata("http_$kod")
        if (kod in 200..299 && json.has("access_token")) {
            return@withContext TokenSorguSonucu.Basarili(
                accessToken = json.getString("access_token"),
                refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() },
                expiresInSec = json.optLong("expires_in", 3600L),
            )
        }
        when (val err = json.optString("error")) {
            "authorization_pending" -> TokenSorguSonucu.Bekliyor
            "slow_down" -> TokenSorguSonucu.Yavasla
            else -> TokenSorguSonucu.Hata(err.ifBlank { "http_$kod" })
        }
    }

    suspend fun tokenYenile(
        clientId: String,
        clientSecret: String,
        refreshToken: String,
    ): TokenSorguSonucu.Basarili? = withContext(Dispatchers.IO) {
        val parametreler = mutableListOf(
            "client_id" to clientId.trim(),
            "refresh_token" to refreshToken.trim(),
            "grant_type" to "refresh_token",
        )
        if (clientSecret.isNotBlank()) {
            parametreler.add("client_secret" to clientSecret.trim())
        }
        val (kod, yanit) = postForm(TOKEN_URL, formGovdesi(*parametreler.toTypedArray()))
        if (kod !in 200..299) return@withContext null
        val json = runCatching { JSONObject(yanit) }.getOrNull() ?: return@withContext null
        val access = json.optString("access_token").takeIf { it.isNotBlank() } ?: return@withContext null
        TokenSorguSonucu.Basarili(
            accessToken = access,
            refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() },
            expiresInSec = json.optLong("expires_in", 3600L),
        )
    }

    suspend fun abonelikleriCek(
        accessToken: String,
        maxSayfa: Int = 10,
    ): List<YoutubeTakipKanali> = withContext(Dispatchers.IO) {
        val sonuc = ArrayList<YoutubeTakipKanali>()
        var pageToken: String? = null
        var sayfa = 0
        while (sayfa < maxSayfa) {
            sayfa++
            val urlBuilder = StringBuilder("$SUBSCRIPTIONS_URL?part=snippet&mine=true&maxResults=50")
            if (!pageToken.isNullOrBlank()) {
                urlBuilder.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
            }
            val baglanti = (URL(urlBuilder.toString()).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = ZAMAN_ASIMI_MS
                readTimeout = ZAMAN_ASIMI_MS
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Accept", "application/json")
            }
            val (kod, govde) = try {
                val rCode = baglanti.responseCode
                val stream = if (rCode in 200..299) baglanti.inputStream else baglanti.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                rCode to text
            } finally {
                baglanti.disconnect()
            }
            if (kod !in 200..299) {
                val errMsg = runCatching {
                    JSONObject(govde).optJSONObject("error")?.optString("message")
                }.getOrNull().orEmpty().ifBlank { "HTTP $kod" }
                throw IllegalStateException(errMsg)
            }
            val json = JSONObject(govde)
            val items = json.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    val snippet = items.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                    val channelId = snippet.optJSONObject("resourceId")?.optString("channelId")?.trim().orEmpty()
                    if (channelId.isBlank()) continue
                    val title = snippet.optString("title").trim().ifBlank { channelId }
                    val thumb = snippet.optJSONObject("thumbnails")
                        ?.optJSONObject("default")
                        ?.optString("url")
                        .orEmpty()
                    sonuc.add(
                        YoutubeTakipKanali(
                            kanalId = channelId,
                            ad = title,
                            logoUrl = thumb,
                        ),
                    )
                }
            }
            pageToken = json.optString("nextPageToken").takeIf { it.isNotBlank() }
            if (pageToken == null) break
        }
        sonuc.distinctBy { it.kanalId }
    }

    suspend fun gecerliTokenIleAbonelikCek(store: YoutubeAbonelikStore): List<YoutubeTakipKanali> {
        var accessToken = store.oauthAccessTokenOku()
        if (accessToken.isBlank() || store.oauthTokenSuresiDolduMu()) {
            val refreshToken = store.oauthRefreshTokenOku()
            val clientId = store.oauthClientIdOku()
            if (refreshToken.isBlank() || clientId.isBlank()) {
                throw IllegalStateException("OAuth oturumu suresi doldu, tekrar giris yapin.")
            }
            val yenilenen = tokenYenile(
                clientId = clientId,
                clientSecret = store.oauthClientSecretOku(),
                refreshToken = refreshToken,
            ) ?: throw IllegalStateException("OAuth token yenilenemedi, tekrar giris yapin.")
            store.oauthTokenKaydet(
                accessToken = yenilenen.accessToken,
                refreshToken = yenilenen.refreshToken,
                expiresInSec = yenilenen.expiresInSec,
            )
            accessToken = yenilenen.accessToken
        }
        return abonelikleriCek(accessToken)
    }

    private fun formGovdesi(vararg ciftler: Pair<String, String>): String =
        ciftler.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    private fun postForm(urlStr: String, govde: String): Pair<Int, String> {
        val baglanti = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = ZAMAN_ASIMI_MS
            readTimeout = ZAMAN_ASIMI_MS
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            baglanti.outputStream.bufferedWriter(Charsets.UTF_8).use { it.write(govde) }
            val kod = baglanti.responseCode
            val stream = if (kod in 200..299) baglanti.inputStream else baglanti.errorStream
            val yanit = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            kod to yanit
        } finally {
            baglanti.disconnect()
        }
    }
}
