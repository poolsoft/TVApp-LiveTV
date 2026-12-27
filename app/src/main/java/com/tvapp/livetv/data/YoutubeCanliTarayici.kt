package com.tvapp.livetv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

data class YoutubeCanliYayin(
    val kanalId: String,
    val kanalAdi: String,
    val videoId: String,
    val yayinBasligi: String,
    val kucukResimUrl: String,
)

/**
 * YouTube API kotasi harcamadan kanallarin /live sayfalarini tarayarak aktif canli yayinlari tespit eder.
 */
object YoutubeCanliTarayici {

    private const val BAGLANTI_ZAMAN_ASIMI_MS = 6_000
    private const val OKUMA_ZAMAN_ASIMI_MS = 7_000
    private const val ONBELLEK_SURESI_MS = 5 * 60 * 1000L
    private const val MASAUSTU_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

    @Volatile
    private var onbellekYayinlar: LinkedHashMap<String, YoutubeCanliYayin> = LinkedHashMap()

    @Volatile
    private var sonTaramaMs: Long = 0L

    fun onbellekGecerliMi(simdiMs: Long = System.currentTimeMillis()): Boolean =
        sonTaramaMs > 0L && (simdiMs - sonTaramaMs) < ONBELLEK_SURESI_MS

    fun onbellekYayinlariOku(): List<YoutubeCanliYayin> = synchronized(this) {
        onbellekYayinlar.values.toList()
    }

    fun onbellekGuncelle(
        yayinlar: List<YoutubeCanliYayin>,
        tamDegistir: Boolean = false,
        simdiMs: Long = System.currentTimeMillis(),
    ) = synchronized(this) {
        if (tamDegistir) {
            onbellekYayinlar.clear()
        }
        yayinlar.forEach { onbellekYayinlar[it.kanalId] = it }
        sonTaramaMs = simdiMs
    }

    fun onbellekTekKanalGuncelle(
        kanalId: String,
        yayin: YoutubeCanliYayin?,
        simdiMs: Long = System.currentTimeMillis(),
    ) = synchronized(this) {
        if (yayin != null) {
            onbellekYayinlar[kanalId] = yayin
        } else {
            onbellekYayinlar.remove(kanalId)
        }
        if (sonTaramaMs == 0L) sonTaramaMs = simdiMs
    }

    fun onbellekTemizle() = synchronized(this) {
        onbellekYayinlar.clear()
        sonTaramaMs = 0L
    }

    /**
     * Favori kanallar varsa yalnizca onlari, yoksa ilk maksOtomatik kanali secer.
     */
    fun akilliTaramaListesiSec(
        kanallar: List<YoutubeTakipKanali>,
        maksOtomatik: Int = 25,
    ): List<YoutubeTakipKanali> {
        val favoriler = kanallar.filter { it.favori }
        return if (favoriler.isNotEmpty()) favoriler else kanallar.take(maksOtomatik.coerceAtLeast(1))
    }

    private val KANAL_ID_DESENI = Regex("^UC[A-Za-z0-9_-]{22}$")
    private val KANAL_ID_HTML_DESENI = Regex("\"channelId\"\\s*:\\s*\"(UC[A-Za-z0-9_-]{22})\"")
    private val KANAL_CANONICAL_DESENI = Regex("https://www\\.youtube\\.com/channel/(UC[A-Za-z0-9_-]{22})")
    private val CANONICAL_VIDEO_DESENI =
        Regex("<link[^>]+rel=[\"']canonical[\"'][^>]+href=[\"']https://www\\.youtube\\.com/watch\\?v=([A-Za-z0-9_-]{11})[\"']")
    private val CANONICAL_VIDEO_TERS_DESENI =
        Regex("<link[^>]+href=[\"']https://www\\.youtube\\.com/watch\\?v=([A-Za-z0-9_-]{11})[\"'][^>]+rel=[\"']canonical[\"']")
    private val JSON_VIDEO_ID_DESENI = Regex("\"videoId\"\\s*:\\s*\"([A-Za-z0-9_-]{11})\"")
    private val META_TITLE_DESENI = Regex("<meta[^>]+name=[\"']title[\"'][^>]+content=[\"']([^\"']+)[\"']")
    private val OG_TITLE_DESENI = Regex("<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']")
    private val HTML_TITLE_DESENI = Regex("<title>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /**
     * Kullanici girdisinden (UC..., @handle, youtube.com/@..., youtube.com/channel/UC...) kanal kimligi veya handle ayiklar.
     */
    fun kanalGirdisiNormalle(girdi: String): Pair<String?, String?> {
        val temiz = girdi.trim()
        if (temiz.isEmpty()) return null to null
        if (KANAL_ID_DESENI.matches(temiz)) return temiz to null
        if (temiz.startsWith("@") && temiz.length > 1) {
            return null to "@${temiz.substring(1).substringBefore('/').substringBefore('?')}"
        }
        val uri = runCatching {
            URI(if (temiz.startsWith("http", ignoreCase = true)) temiz else "https://$temiz")
        }.getOrNull() ?: return null to null
        val host = uri.host?.lowercase().orEmpty()
        if (!host.contains("youtube.com")) return null to null
        val parcalar = uri.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()
        if (parcalar.isEmpty()) return null to null
        val ilk = parcalar[0]
        if (ilk.startsWith("@") && ilk.length > 1) {
            return null to ilk
        }
        if (ilk == "channel" && parcalar.size >= 2 && KANAL_ID_DESENI.matches(parcalar[1])) {
            return parcalar[1] to null
        }
        return null to null
    }

    /**
     * /channel/<ID>/live HTML iceriginden aktif canli yayin bilgisini cikarir.
     */
    fun canliHtmlAyristir(html: String, kanal: YoutubeTakipKanali): YoutubeCanliYayin? {
        if (html.isBlank()) return null
        val isLiveNow = html.contains("\"isLiveNow\":true")
        val isLive = html.contains("\"isLive\":true") || html.contains("\"isLiveBroadcast\":true")
        val isUpcoming = html.contains("\"isUpcoming\":true")
        if (!isLiveNow && (!isLive || isUpcoming)) return null

        val videoId = CANONICAL_VIDEO_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: CANONICAL_VIDEO_TERS_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: JSON_VIDEO_ID_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: return null

        val hamBaslik = META_TITLE_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: OG_TITLE_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_DESENI.find(html)?.groupValues?.getOrNull(1)?.removeSuffix(" - YouTube")
            ?: kanal.ad

        val baslik = htmlEntityCoz(hamBaslik).trim().ifBlank { kanal.ad }
        return YoutubeCanliYayin(
            kanalId = kanal.kanalId,
            kanalAdi = kanal.ad.ifBlank { kanal.kanalId },
            videoId = videoId,
            yayinBasligi = baslik,
            kucukResimUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg",
        )
    }

    /**
     * Kanal sayfasinin HTML iceriginden UC... kanal ID ve kanal adini ayiklar.
     */
    fun kanalHtmlAyristir(html: String, varsayilanGirdi: String): YoutubeTakipKanali? {
        if (html.isBlank()) return null
        val kanalId = KANAL_ID_HTML_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: KANAL_CANONICAL_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: return null
        val hamAd = OG_TITLE_DESENI.find(html)?.groupValues?.getOrNull(1)
            ?: HTML_TITLE_DESENI.find(html)?.groupValues?.getOrNull(1)?.removeSuffix(" - YouTube")
            ?: varsayilanGirdi
        val ad = htmlEntityCoz(hamAd).trim().ifBlank { kanalId }
        val handle = if (varsayilanGirdi.startsWith("@")) varsayilanGirdi else ""
        return YoutubeTakipKanali(
            kanalId = kanalId,
            ad = ad,
            handle = handle,
        )
    }

    suspend fun kanalBilgisiCoz(girdi: String): YoutubeTakipKanali? = withContext(Dispatchers.IO) {
        val (kanalId, handle) = kanalGirdisiNormalle(girdi)
        if (kanalId != null) {
            val html = runCatching { sayfaCek("https://www.youtube.com/channel/$kanalId") }.getOrNull()
            return@withContext if (!html.isNullOrBlank()) {
                kanalHtmlAyristir(html, kanalId) ?: YoutubeTakipKanali(kanalId = kanalId, ad = kanalId)
            } else {
                YoutubeTakipKanali(kanalId = kanalId, ad = kanalId)
            }
        }
        if (handle != null) {
            val html = runCatching { sayfaCek("https://www.youtube.com/$handle") }.getOrNull() ?: return@withContext null
            return@withContext kanalHtmlAyristir(html, handle)
        }
        null
    }

    suspend fun canliYayinKontrolEt(kanal: YoutubeTakipKanali): YoutubeCanliYayin? = withContext(Dispatchers.IO) {
        val hedefUrl = "https://www.youtube.com/channel/${kanal.kanalId}/live"
        val html = runCatching { sayfaCek(hedefUrl) }.getOrNull() ?: return@withContext null
        canliHtmlAyristir(html, kanal)
    }

    suspend fun topluCanliTara(
        kanallar: List<YoutubeTakipKanali>,
        paralelSinir: Int = 6,
    ): List<YoutubeCanliYayin> = coroutineScope {
        if (kanallar.isEmpty()) return@coroutineScope emptyList()
        val sinir = Semaphore(paralelSinir.coerceIn(1, 10))
        kanallar.map { kanal ->
            async(Dispatchers.IO) {
                sinir.withPermit {
                    runCatching { canliYayinKontrolEt(kanal) }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
    }

    private fun sayfaCek(urlStr: String): String? {
        val baglanti = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = BAGLANTI_ZAMAN_ASIMI_MS
            readTimeout = OKUMA_ZAMAN_ASIMI_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", MASAUSTU_UA)
            setRequestProperty("Accept-Language", "tr-TR,tr;q=0.9,en;q=0.8")
            setRequestProperty("Cookie", "CONSENT=YES+cb.20210328-17-p0.en+FX+667")
        }
        return try {
            val kod = baglanti.responseCode
            if (kod !in 200..299) return null
            baglanti.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            baglanti.disconnect()
        }
    }

    private fun htmlEntityCoz(metin: String): String = metin
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}
