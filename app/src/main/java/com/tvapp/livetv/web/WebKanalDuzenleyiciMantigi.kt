package com.tvapp.livetv.web

import com.tvapp.livetv.data.ChannelOrderer
import com.tvapp.livetv.model.LiveChannel
import java.text.Collator
import java.util.Locale

internal enum class BirakmaKonumu {
    UST,
    ALT,
}

internal enum class WebSiralamaKriteri(val wireDeger: String) {
    AD_ARTAN("name_asc"),
    AD_AZALAN("name_desc"),
    KATEGORI_ARTAN("category_asc"),
    KAYNAK_UYDU_ONCE("source_tif_first"),
    SAGLIK_CALISAN_ONCE("health_working_first"),
    FAVORI_ONCE("favorite_first"),
    ;

    companion object {
        fun fromWire(deger: String): WebSiralamaKriteri? = entries.firstOrNull { it.wireDeger == deger }
    }
}

internal data class WebSiralamaSonucu(
    val yeniSira: List<String>,
    val degisenAnahtarlar: Set<String>,
)

internal object WebKanalDuzenleyiciMantigi {
    /**
     * Tekli veya çoklu seçili kanalları mevcut göreceli sırasını koruyarak hedef kanalın
     * üstüne veya altına yerleştirir. Uygulamadaki ChannelEditorActivity + ChannelOrderer
     * blok taşıma kuralıyla aynı davranışı verir.
     */
    fun blokTasiHedefKanala(
        mevcutSira: List<String>,
        tasinacakAnahtarlar: Set<String>,
        hedefAnahtar: String,
        konum: BirakmaKonumu,
    ): List<String> {
        if (mevcutSira.isEmpty() || tasinacakAnahtarlar.isEmpty()) return mevcutSira
        if (hedefAnahtar in tasinacakAnahtarlar) return mevcutSira

        val tasinan = mevcutSira.filter { it in tasinacakAnahtarlar }
        if (tasinan.isEmpty()) return mevcutSira

        val kalan = mevcutSira.filterNot { it in tasinacakAnahtarlar }.toMutableList()
        val hedefIndeks = kalan.indexOf(hedefAnahtar)
        if (hedefIndeks < 0) return mevcutSira

        val yerlesimIndeksi = when (konum) {
            BirakmaKonumu.UST -> hedefIndeks
            BirakmaKonumu.ALT -> hedefIndeks + 1
        }.coerceIn(0, kalan.size)

        kalan.addAll(yerlesimIndeksi, tasinan)
        return kalan
    }

    /**
     * Uygulamadaki ChannelEditorActivity.moveBlock ile aynı mantık: seçili kanalı veya
     * çoklu seçili bloğu verilen adım kadar (-1 yukarı, +1 aşağı) kaydırır.
     */
    fun blokAdimTasi(
        mevcutSira: List<String>,
        tasinacakAnahtarlar: Set<String>,
        adim: Int,
    ): List<String> {
        if (mevcutSira.isEmpty() || tasinacakAnahtarlar.isEmpty() || adim == 0) return mevcutSira
        if (tasinacakAnahtarlar.size == 1) {
            val tekAnahtar = tasinacakAnahtarlar.first()
            val mevcutIndeks = mevcutSira.indexOf(tekAnahtar)
            if (mevcutIndeks < 0) return mevcutSira
            val hedefIndeks = (mevcutIndeks + adim).coerceIn(0, mevcutSira.lastIndex)
            if (hedefIndeks == mevcutIndeks) return mevcutSira
            val sonuc = mevcutSira.toMutableList()
            val oge = sonuc.removeAt(mevcutIndeks)
            sonuc.add(hedefIndeks, oge)
            return sonuc
        }

        val tasinan = mevcutSira.filter { it in tasinacakAnahtarlar }
        if (tasinan.isEmpty()) return mevcutSira
        val ilkIndeks = mevcutSira.indexOfFirst { it in tasinacakAnahtarlar }
        val kalan = mevcutSira.filterNot { it in tasinacakAnahtarlar }.toMutableList()
        val yerlesimIndeksi = (ilkIndeks + adim).coerceIn(0, kalan.size)
        kalan.addAll(yerlesimIndeksi, tasinan)
        return kalan
    }

    /**
     * Seçili tek veya birden fazla kanalı 1 tabanlı hedef sıra numarasına taşır.
     */
    fun blokTasiNumaraya(
        mevcutSira: List<String>,
        tasinacakAnahtarlar: Set<String>,
        hedefNumara: Int,
    ): List<String> {
        if (mevcutSira.isEmpty() || tasinacakAnahtarlar.isEmpty()) return mevcutSira
        val guvenliNumara = hedefNumara.coerceIn(1, mevcutSira.size)
        return ChannelOrderer.moveToPosition(mevcutSira, tasinacakAnahtarlar, guvenliNumara)
    }

    fun saglikDurumuEslesiyorMu(filtre: String, durum: StreamHealthStatus?): Boolean =
        when (filtre.lowercase()) {
            "working" -> durum == StreamHealthStatus.WORKING
            "broken" -> durum == StreamHealthStatus.BROKEN || durum == StreamHealthStatus.TIMEOUT
            "timeout" -> durum == StreamHealthStatus.TIMEOUT
            "unchecked" -> durum == null
            else -> true
        }

    fun kaynakTuruEslesiyorMu(kaynakFiltresi: String, kanalKaynagi: LiveChannel.Source): Boolean =
        when (kaynakFiltresi.lowercase()) {
            "iptv" -> kanalKaynagi == LiveChannel.Source.IPTV
            "tif" -> kanalKaynagi != LiveChannel.Source.IPTV
            else -> true
        }

    /**
     * Kanallari verilen kritere gore siralar. [seciliAnahtarlar] bos ise tum liste siralanir;
     * dolu ise yalnizca secili kanallarin kendi indeks slotlari icinde siralama yapilir,
     * diger kanallar yerlerinden kipirdamaz.
     */
    fun kanallariKriterleSirala(
        kanallar: List<LiveChannel>,
        seciliAnahtarlar: Set<String>,
        kriter: WebSiralamaKriteri,
        saglikDurumu: (String) -> StreamHealthStatus?,
    ): WebSiralamaSonucu {
        if (kanallar.isEmpty()) return WebSiralamaSonucu(emptyList(), emptySet())

        val eskiSira = kanallar.map { it.sourceKey }
        val trCollator = Collator.getInstance(Locale("tr", "TR")).apply {
            strength = Collator.SECONDARY
        }

        val siralanacakIndeksler = if (seciliAnahtarlar.isEmpty()) {
            kanallar.indices.toList()
        } else {
            kanallar.indices.filter { kanallar[it].sourceKey in seciliAnahtarlar }
        }

        if (siralanacakIndeksler.size < 2) {
            return WebSiralamaSonucu(eskiSira, emptySet())
        }

        val karsilastirici = Comparator<Int> { i1, i2 ->
            val k1 = kanallar[i1]
            val k2 = kanallar[i2]
            val fark = when (kriter) {
                WebSiralamaKriteri.AD_ARTAN -> trCollator.compare(k1.displayName, k2.displayName)
                WebSiralamaKriteri.AD_AZALAN -> trCollator.compare(k2.displayName, k1.displayName)
                WebSiralamaKriteri.KATEGORI_ARTAN -> {
                    val g1 = k1.groupTitle?.trim().orEmpty()
                    val g2 = k2.groupTitle?.trim().orEmpty()
                    val bos1 = g1.isEmpty()
                    val bos2 = g2.isEmpty()
                    when {
                        bos1 != bos2 -> if (bos1) 1 else -1
                        else -> {
                            val gFark = trCollator.compare(g1, g2)
                            if (gFark != 0) gFark else trCollator.compare(k1.displayName, k2.displayName)
                        }
                    }
                }
                WebSiralamaKriteri.KAYNAK_UYDU_ONCE -> {
                    val s1 = if (k1.source != LiveChannel.Source.IPTV) 0 else 1
                    val s2 = if (k2.source != LiveChannel.Source.IPTV) 0 else 1
                    if (s1 != s2) s1.compareTo(s2) else trCollator.compare(k1.displayName, k2.displayName)
                }
                WebSiralamaKriteri.SAGLIK_CALISAN_ONCE -> {
                    val p1 = saglikOnceligi(k1, saglikDurumu(k1.sourceKey))
                    val p2 = saglikOnceligi(k2, saglikDurumu(k2.sourceKey))
                    if (p1 != p2) p1.compareTo(p2) else trCollator.compare(k1.displayName, k2.displayName)
                }
                WebSiralamaKriteri.FAVORI_ONCE -> {
                    val f1 = if (k1.favorite) 0 else 1
                    val f2 = if (k2.favorite) 0 else 1
                    if (f1 != f2) f1.compareTo(f2) else trCollator.compare(k1.displayName, k2.displayName)
                }
            }
            if (fark != 0) fark else i1.compareTo(i2)
        }

        val siralanmisIndeksler = siralanacakIndeksler.sortedWith(karsilastirici)
        val yeniSira = eskiSira.toMutableList()
        siralanacakIndeksler.forEachIndexed { pos, hedefIndeks ->
            yeniSira[hedefIndeks] = eskiSira[siralanmisIndeksler[pos]]
        }

        val degisenAnahtarlar = eskiSira.indices
            .asSequence()
            .filter { yeniSira[it] != eskiSira[it] }
            .map { yeniSira[it] }
            .toSet()

        return WebSiralamaSonucu(yeniSira, degisenAnahtarlar)
    }

    private fun saglikOnceligi(kanal: LiveChannel, durum: StreamHealthStatus?): Int {
        if (kanal.source != LiveChannel.Source.IPTV) return 0
        return when (durum) {
            StreamHealthStatus.WORKING -> 0
            null -> 1
            StreamHealthStatus.TIMEOUT -> 2
            StreamHealthStatus.BROKEN -> 3
        }
    }
}
