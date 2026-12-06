package com.tvapp.livetv.main

import com.tvapp.livetv.data.TkgsSiralayici
import com.tvapp.livetv.model.LiveChannel

/**
 * Uydu yayini alinamadiginda (sinyal yok / sifreli) ayni kanalin calisan canli
 * IPTV karsiligini normalize ad eslesmesiyle bulur.
 */
object UyduIptvYedekEsleyici {
    fun yedekIptvKanaliBul(
        uyduKanali: LiveChannel,
        adaylar: List<LiveChannel>,
        bozukAnahtarlar: Set<String> = emptySet(),
    ): LiveChannel? {
        val hedefNorm = TkgsSiralayici.normalizeKanalAdi(uyduKanali.displayName)
        if (hedefNorm.length < 3) return null

        var enIyiAday: LiveChannel? = null
        var enIyiPuan = Int.MIN_VALUE

        for (aday in adaylar) {
            if (aday.source != LiveChannel.Source.IPTV) continue
            if (aday.isVodContent()) continue
            if (aday.sourceKey in bozukAnahtarlar) continue

            val adayNorm = TkgsSiralayici.normalizeKanalAdi(aday.displayName)
            if (adayNorm != hedefNorm) continue

            var puan = 100
            if (aday.inMainList) puan += 15
            if (TkgsSiralayici.hdMi(aday)) puan += 5

            if (puan > enIyiPuan) {
                enIyiPuan = puan
                enIyiAday = aday
            }
        }
        return enIyiAday
    }
}
