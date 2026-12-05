package com.tvapp.livetv.web

import com.tvapp.livetv.data.ChannelOrderer
import com.tvapp.livetv.model.LiveChannel

internal enum class BirakmaKonumu {
    UST,
    ALT,
}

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
}
