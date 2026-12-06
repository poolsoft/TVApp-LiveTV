package com.tvapp.livetv.data

import com.tvapp.livetv.model.LiveChannel

data class TifTaramaFarkSonucu(
    val eklenenler: List<LiveChannel>,
    val kaldirilanlar: List<LiveChannel>,
) {
    val degisiklikVarMi: Boolean
        get() = eklenenler.isNotEmpty() || kaldirilanlar.isNotEmpty()
}

/**
 * Uydu/TKGS taramasi oncesi ve sonrasi TIF kanallarini sourceKey (ONID:TSID:SID)
 * bazinda karsilastirir.
 */
object TifTaramaFarki {
    fun tifTaramaFarkiHesapla(
        onceki: List<LiveChannel>,
        sonraki: List<LiveChannel>,
    ): TifTaramaFarkSonucu {
        val oncekiUydu = onceki.filter { it.source == LiveChannel.Source.TIF }
        val sonrakiUydu = sonraki.filter { it.source == LiveChannel.Source.TIF }

        val oncekiAnahtarlar = oncekiUydu.mapTo(HashSet()) { it.sourceKey }
        val sonrakiAnahtarlar = sonrakiUydu.mapTo(HashSet()) { it.sourceKey }

        val eklenenler = sonrakiUydu.filter { it.sourceKey !in oncekiAnahtarlar }
        val kaldirilanlar = oncekiUydu.filter { it.sourceKey !in sonrakiAnahtarlar }

        return TifTaramaFarkSonucu(
            eklenenler = eklenenler,
            kaldirilanlar = kaldirilanlar,
        )
    }
}
