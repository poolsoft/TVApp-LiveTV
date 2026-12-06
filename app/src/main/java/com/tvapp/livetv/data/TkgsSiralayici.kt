package com.tvapp.livetv.data

import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.ui.isRadioChannel
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

enum class TkgsKategori(val sira: Int, val grupAdi: String) {
    ULUSAL(1, "Ulusal"),
    HABER(2, "Haber"),
    SPOR(3, "Spor"),
    BELGESEL(4, "Belgesel"),
    COCUK(5, "Çocuk"),
    SINEMA(6, "Sinema & Dizi"),
    MUZIK(7, "Müzik"),
    YEREL(8, "Yerel & Diğer"),
    RADYO(9, "Radyo"),
}

data class TkgsSablonOgeleri(
    val sourceKey: String,
    val name: String,
    val order: Int,
    val hidden: Boolean,
    val favorite: Boolean,
    val category: String?,
)

data class TkgsIceAktarmaSonucu(
    val yeniSira: List<String>,
    val eslesenSayisi: Int,
    val gizliHaritasi: Map<String, Boolean>,
    val favoriHaritasi: Map<String, Boolean>,
    val kategoriHaritasi: Map<String, String>,
)

/**
 * Turksat 42E / TKGS tarzi kategori esleme, istege bagli ilk kurulum siralamasi ve
 * ONID:TSID:SID tabanli JSON sablon ice/disa aktarma mantigi.
 */
object TkgsSiralayici {
    private val ISARET_TEMIZLE = Regex("\\p{M}+")
    private val ONEK_TEMIZLE = Regex("^(?:tr|tur|turkiye|hd|uhd|4k)\\s*[:|\\-/]\\s*", RegexOption.IGNORE_CASE)
    private val SONEK_TEMIZLE = Regex("\\b(?:uhd|fhd|full\\s*hd|hd|sd|4k|hevc|h265|50fps|60fps)\\b", RegexOption.IGNORE_CASE)
    private val PARANTEZ_TEMIZLE = Regex("[\\[\\](){}|•·]+")
    private val BOSLUK_BIRLESTIR = Regex("\\s+")

    private val ULUSAL_ONCELIK = listOf(
        "trt 1", "atv", "kanal d", "show", "star", "now", "fox", "tv8",
        "kanal 7", "beyaz", "teve2", "360", "tv4", "trt 2", "trt turk", "trt avaz",
    )

    private val HABER_ANAHTAR = listOf(
        "trt haber", "ntv", "cnn turk", "haberturk", "a haber", "halk tv", "sozcu",
        "tele1", "tgrt haber", "ulke tv", "24 tv", "kanal 24", "tvnet", "krt",
        "flash haber", "bloomberg ht", "ekoturk", "a para", "haber global", "benguturk",
    )

    private val SPOR_ANAHTAR = listOf(
        "trt spor", "trt spor yildiz", "a spor", "bein", "s sport", "tivibu spor",
        "sports tv", "fb tv", "gs tv", "bjk tv", "ht spor", "tjk", "eurosport", "nba tv",
    )

    private val BELGESEL_ANAHTAR = listOf(
        "trt belgesel", "national geographic", "nat geo", "discovery", "dmax", "tlc",
        "yaban", "tarih tv", "viasat", "love nature", "animal planet", "science",
    )

    private val COCUK_ANAHTAR = listOf(
        "trt cocuk", "minika", "cartoon network", "disney", "nickelodeon",
        "nick jr", "spacetoon", "baby tv", "boomerang", "cartoonito",
    )

    private val SINEMA_ANAHTAR = listOf(
        "sinema", "movie", "film", "dizi", "fx", "star movies", "turkmax", "yesilcam",
    )

    private val MUZIK_ANAHTAR = listOf(
        "kral", "power", "dream", "nr1", "number 1", "number one", "trt muzik", "tmb", "muzık", "muzik",
    )

    fun normalizeKanalAdi(ad: String): String {
        val turkceDuzeltilmis = ad
            .replace('ı', 'i')
            .replace('İ', 'I')
            .replace('ğ', 'g')
            .replace('Ğ', 'G')
            .replace('ü', 'u')
            .replace('Ü', 'U')
            .replace('ş', 's')
            .replace('Ş', 'S')
            .replace('ö', 'o')
            .replace('Ö', 'O')
            .replace('ç', 'c')
            .replace('Ç', 'C')
        val aksansiz = Normalizer.normalize(turkceDuzeltilmis, Normalizer.Form.NFD)
            .replace(ISARET_TEMIZLE, "")
            .lowercase(Locale.ROOT)
        return aksansiz
            .replace(ONEK_TEMIZLE, " ")
            .replace(PARANTEZ_TEMIZLE, " ")
            .replace(SONEK_TEMIZLE, " ")
            .replace(BOSLUK_BIRLESTIR, " ")
            .trim()
    }

    fun hdMi(kanal: LiveChannel): Boolean {
        val ad = kanal.displayName.lowercase(Locale.ROOT)
        if (Regex("\\b(?:uhd|fhd|hd|4k)\\b").containsMatchIn(ad)) return true
        val format = kanal.videoFormat.orEmpty().lowercase(Locale.ROOT)
        return "720" in format || "1080" in format || "2160" in format || "4k" in format
    }

    fun kategoriBelirle(kanal: LiveChannel): TkgsKategori {
        if (kanal.isRadioChannel()) return TkgsKategori.RADYO
        val norm = normalizeKanalAdi(kanal.displayName)
        if (norm.isBlank()) return TkgsKategori.YEREL

        if (HABER_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.HABER
        if (SPOR_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.SPOR
        if (BELGESEL_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.BELGESEL
        if (COCUK_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.COCUK
        if (SINEMA_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.SINEMA
        if (MUZIK_ANAHTAR.any { norm == it || norm.contains(it) }) return TkgsKategori.MUZIK
        if (ULUSAL_ONCELIK.any { norm == it || norm.startsWith("$it ") || norm == "${it}tv" }) {
            return TkgsKategori.ULUSAL
        }
        return TkgsKategori.YEREL
    }

    /**
     * Yalnizca TIF (uydu) kanallarini TKGS kategorisi ve HD onceligine gore siralar;
     * IPTV kanallarini mevcut goreceli sirasiyla korur.
     */
    fun ilkKurulumSirasiOlustur(kanallar: List<LiveChannel>): List<String> {
        val uydu = kanallar.filter { it.source == LiveChannel.Source.TIF }
        val iptv = kanallar.filter { it.source != LiveChannel.Source.TIF }

        val siraliUydu = uydu.sortedWith(
            compareBy<LiveChannel> { kategoriBelirle(it).sira }
                .thenBy { ulusalOncelikIndeksi(normalizeKanalAdi(it.displayName)) }
                .thenBy { normalizeKanalAdi(it.displayName) }
                .thenByDescending { hdMi(it) }
                .thenBy { it.displayName.lowercase(Locale.ROOT) },
        )

        return (siraliUydu + iptv).map { it.sourceKey }
    }

    private fun ulusalOncelikIndeksi(normAd: String): Int {
        val idx = ULUSAL_ONCELIK.indexOfFirst { normAd == it || normAd.startsWith("$it ") }
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    fun sablonJsonUret(kanallar: List<LiveChannel>): String {
        val uydu = kanallar.filter { it.source == LiveChannel.Source.TIF }
        val dizi = JSONArray()
        uydu.forEachIndexed { indeks, kanal ->
            dizi.put(
                JSONObject()
                    .put("sourceKey", kanal.sourceKey)
                    .put("name", kanal.displayName)
                    .put("order", indeks + 1)
                    .put("hidden", kanal.hidden)
                    .put("favorite", kanal.favorite)
                    .put("category", kanal.groupTitle.orEmpty()),
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("type", "tkgs-template")
            .put("channels", dizi)
            .toString(2)
    }

    fun sablonJsonUygula(mevcutKanallar: List<LiveChannel>, jsonMetni: String): TkgsIceAktarmaSonucu {
        val kok = JSONObject(jsonMetni)
        val dizi = kok.optJSONArray("channels") ?: JSONArray()
        val sablonOgeleri = buildList {
            for (i in 0 until dizi.length()) {
                val obj = dizi.optJSONObject(i) ?: continue
                val key = obj.optString("sourceKey").trim()
                val name = obj.optString("name").trim()
                if (key.isEmpty() && name.isEmpty()) continue
                add(
                    TkgsSablonOgeleri(
                        sourceKey = key,
                        name = name,
                        order = obj.optInt("order", i + 1),
                        hidden = obj.optBoolean("hidden", false),
                        favorite = obj.optBoolean("favorite", false),
                        category = obj.optString("category").trim().takeIf(String::isNotBlank),
                    ),
                )
            }
        }.sortedBy { it.order }

        val uyduByKey = mevcutKanallar
            .filter { it.source == LiveChannel.Source.TIF }
            .associateBy { it.sourceKey }
        val uyduByNorm = mevcutKanallar
            .filter { it.source == LiveChannel.Source.TIF }
            .groupBy { normalizeKanalAdi(it.displayName) }

        val kullanilanAnahtarlar = linkedSetOf<String>()
        val siraliEslesenler = mutableListOf<String>()
        val gizliHaritasi = mutableMapOf<String, Boolean>()
        val favoriHaritasi = mutableMapOf<String, Boolean>()
        val kategoriHaritasi = mutableMapOf<String, String>()

        for (oge in sablonOgeleri) {
            val eslesen = uyduByKey[oge.sourceKey]?.takeIf { it.sourceKey !in kullanilanAnahtarlar }
                ?: run {
                    val norm = normalizeKanalAdi(oge.name)
                    if (norm.isBlank()) null
                    else uyduByNorm[norm]?.firstOrNull { it.sourceKey !in kullanilanAnahtarlar }
                }
            if (eslesen != null) {
                kullanilanAnahtarlar.add(eslesen.sourceKey)
                siraliEslesenler.add(eslesen.sourceKey)
                gizliHaritasi[eslesen.sourceKey] = oge.hidden
                favoriHaritasi[eslesen.sourceKey] = oge.favorite
                oge.category?.let { kategoriHaritasi[eslesen.sourceKey] = it }
            }
        }

        val eslesmeyenUydu = mevcutKanallar
            .filter { it.source == LiveChannel.Source.TIF && it.sourceKey !in kullanilanAnahtarlar }
            .map { it.sourceKey }
        val iptvKanallari = mevcutKanallar
            .filter { it.source != LiveChannel.Source.TIF }
            .map { it.sourceKey }

        return TkgsIceAktarmaSonucu(
            yeniSira = siraliEslesenler + eslesmeyenUydu + iptvKanallari,
            eslesenSayisi = siraliEslesenler.size,
            gizliHaritasi = gizliHaritasi,
            favoriHaritasi = favoriHaritasi,
            kategoriHaritasi = kategoriHaritasi,
        )
    }
}
