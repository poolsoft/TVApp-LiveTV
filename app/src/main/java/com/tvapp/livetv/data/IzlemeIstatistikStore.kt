package com.tvapp.livetv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

data class KanalIzlemeKaydi(
    val sourceKey: String,
    val kanalAdi: String,
    val kaynakTuru: String,
    val kategori: String,
    val toplamSaniye: Long,
    val izlenmeSayisi: Int,
    val sonIzlenmeMs: Long,
)

data class KategoriIzlemeKaydi(
    val kategori: String,
    val toplamSaniye: Long,
)

data class IzlemeIstatistikOzeti(
    val toplamSaniye: Long,
    val bugunSaniye: Long,
    val son7GunSaniye: Long,
    val toplamGecis: Int,
    val uyduSaniye: Long,
    val iptvSaniye: Long,
    val enCokIzlenenKanallar: List<KanalIzlemeKaydi>,
    val enCokIzlenenKategoriler: List<KategoriIzlemeKaydi>,
)

class IzlemeIstatistikStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    @Synchronized
    fun oturumKaydet(
        sourceKey: String,
        kanalAdi: String,
        kaynakTuru: String,
        kategori: String?,
        sureSaniye: Long,
        zamanMs: Long = System.currentTimeMillis(),
    ) {
        if (sourceKey.isBlank() || sureSaniye < MIN_KAYIT_SURE_SN) return
        val guvenliSure = sureSaniye.coerceAtMost(MAX_OTURUM_SURE_SN)
        val mevcutKanallar = kanallariOku().associateBy { it.sourceKey }.toMutableMap()
        val onceki = mevcutKanallar[sourceKey]
        val temizKategori = kategori?.trim().orEmpty()
        mevcutKanallar[sourceKey] = KanalIzlemeKaydi(
            sourceKey = sourceKey,
            kanalAdi = kanalAdi.ifBlank { onceki?.kanalAdi.orEmpty() },
            kaynakTuru = kaynakTuru.ifBlank { onceki?.kaynakTuru ?: "TIF" },
            kategori = temizKategori.ifBlank { onceki?.kategori.orEmpty() },
            toplamSaniye = (onceki?.toplamSaniye ?: 0L) + guvenliSure,
            izlenmeSayisi = (onceki?.izlenmeSayisi ?: 0) + 1,
            sonIzlenmeMs = zamanMs,
        )

        val sinirliKanallar = mevcutKanallar.values
            .sortedByDescending { it.toplamSaniye }
            .take(MAX_KANAL_KAYDI)

        val gunlukHarita = gunlukleriOku().toMutableMap()
        val bugunAnahtar = gunAnahtari(zamanMs)
        gunlukHarita[bugunAnahtar] = (gunlukHarita[bugunAnahtar] ?: 0L) + guvenliSure
        val son30Gun = gunlukHarita.entries
            .sortedByDescending { it.key }
            .take(MAX_GUN_KAYDI)
            .associate { it.key to it.value }

        kaydet(sinirliKanallar, son30Gun)
    }

    @Synchronized
    fun ozetOlustur(simdiMs: Long = System.currentTimeMillis()): IzlemeIstatistikOzeti {
        val kanallar = kanallariOku()
        val gunluk = gunlukleriOku()
        val bugunAnahtar = gunAnahtari(simdiMs)
        val yediGunAnahtarlar = sonGunAnahtarlari(simdiMs, 7)

        val toplamSaniye = kanallar.sumOf { it.toplamSaniye }
        val toplamGecis = kanallar.sumOf { it.izlenmeSayisi }
        val uyduSaniye = kanallar.filter { it.kaynakTuru != "IPTV" }.sumOf { it.toplamSaniye }
        val iptvSaniye = kanallar.filter { it.kaynakTuru == "IPTV" }.sumOf { it.toplamSaniye }
        val bugunSaniye = gunluk[bugunAnahtar] ?: 0L
        val son7GunSaniye = yediGunAnahtarlar.sumOf { gunluk[it] ?: 0L }

        val kategoriler = kanallar
            .filter { it.kategori.isNotBlank() }
            .groupBy { it.kategori }
            .map { (kat, liste) -> KategoriIzlemeKaydi(kat, liste.sumOf { it.toplamSaniye }) }
            .sortedByDescending { it.toplamSaniye }
            .take(8)

        return IzlemeIstatistikOzeti(
            toplamSaniye = toplamSaniye,
            bugunSaniye = bugunSaniye,
            son7GunSaniye = son7GunSaniye,
            toplamGecis = toplamGecis,
            uyduSaniye = uyduSaniye,
            iptvSaniye = iptvSaniye,
            enCokIzlenenKanallar = kanallar.sortedByDescending { it.toplamSaniye }.take(10),
            enCokIzlenenKategoriler = kategoriler,
        )
    }

    @Synchronized
    fun temizle() {
        preferences.edit().clear().apply()
    }

    private fun kanallariOku(): List<KanalIzlemeKaydi> {
        val raw = preferences.getString(KEY_KANALLAR, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList(arr.length()) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val key = obj.optString("k")
                    if (key.isBlank()) continue
                    add(
                        KanalIzlemeKaydi(
                            sourceKey = key,
                            kanalAdi = obj.optString("n"),
                            kaynakTuru = obj.optString("s", "TIF"),
                            kategori = obj.optString("c"),
                            toplamSaniye = obj.optLong("d", 0L).coerceAtLeast(0L),
                            izlenmeSayisi = obj.optInt("t", 0).coerceAtLeast(0),
                            sonIzlenmeMs = obj.optLong("l", 0L),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun gunlukleriOku(): Map<String, Long> {
        val raw = preferences.getString(KEY_GUNLUK, null) ?: return emptyMap()
        return runCatching {
            val obj = JSONObject(raw)
            buildMap {
                obj.keys().forEach { k ->
                    put(k, obj.optLong(k, 0L).coerceAtLeast(0L))
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun kaydet(kanallar: List<KanalIzlemeKaydi>, gunluk: Map<String, Long>) {
        val arr = JSONArray()
        kanallar.forEach { ch ->
            arr.put(
                JSONObject()
                    .put("k", ch.sourceKey)
                    .put("n", ch.kanalAdi)
                    .put("s", ch.kaynakTuru)
                    .put("c", ch.kategori)
                    .put("d", ch.toplamSaniye)
                    .put("t", ch.izlenmeSayisi)
                    .put("l", ch.sonIzlenmeMs),
            )
        }
        val gunObj = JSONObject()
        gunluk.forEach { (k, v) -> gunObj.put(k, v) }
        preferences.edit()
            .putString(KEY_KANALLAR, arr.toString())
            .putString(KEY_GUNLUK, gunObj.toString())
            .apply()
    }

    private fun gunAnahtari(zamanMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(zamanMs))

    private fun sonGunAnahtarlari(simdiMs: Long, gunSayisi: Int): List<String> {
        val cal = Calendar.getInstance().apply { timeInMillis = simdiMs }
        return buildList(gunSayisi) {
            repeat(gunSayisi) {
                add(gunAnahtari(cal.timeInMillis))
                cal.add(Calendar.DAY_OF_YEAR, -1)
            }
        }
    }

    companion object {
        private const val PREFERENCES_NAME = "watch-stats"
        private const val KEY_KANALLAR = "kanallar"
        private const val KEY_GUNLUK = "gunluk"
        const val MIN_KAYIT_SURE_SN = 10L
        private const val MAX_OTURUM_SURE_SN = 12 * 3_600L
        private const val MAX_KANAL_KAYDI = 300
        private const val MAX_GUN_KAYDI = 30

        fun sureBicimle(toplamSaniye: Long): String {
            val s = toplamSaniye.coerceAtLeast(0L)
            val saat = s / 3600
            val dakika = (s % 3600) / 60
            val saniye = s % 60
            return when {
                saat > 0 && dakika > 0 -> "$saat sa $dakika dk"
                saat > 0 -> "$saat sa"
                dakika > 0 -> "$dakika dk"
                else -> "$saniye sn"
            }
        }
    }
}
