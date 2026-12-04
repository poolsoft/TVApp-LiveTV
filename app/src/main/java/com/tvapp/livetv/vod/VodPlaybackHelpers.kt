package com.tvapp.livetv.vod

object VodPlaybackHelpers {
    const val ARDISIK_SARMA_PENCERE_MS = 1_600L

    fun kademeliSarmaAdimiMillis(ardisikSayi: Int): Long = when {
        ardisikSayi <= 2 -> 10_000L
        ardisikSayi <= 4 -> 30_000L
        ardisikSayi <= 6 -> 60_000L
        else -> 180_000L
    }

    fun sarmaEtiketi(deltaMillis: Long): String {
        val isaret = if (deltaMillis >= 0L) "+" else "-"
        val saniye = kotlin.math.abs(deltaMillis) / 1_000L
        return if (saniye >= 60L) {
            "$isaret${saniye / 60L}dk"
        } else {
            "$isaret${saniye}sn"
        }
    }

    fun bitisZamaniHesapla(
        simdiMillis: Long,
        pozisyonMillis: Long,
        sureMillis: Long,
    ): Long? {
        if (sureMillis <= 0L || pozisyonMillis < 0L || pozisyonMillis >= sureMillis) {
            return null
        }
        return simdiMillis + (sureMillis - pozisyonMillis)
    }

    fun sonrakiBolumTetiklenmeliMi(
        pozisyonMillis: Long,
        sureMillis: Long,
        kalanEsikMillis: Long = 25_000L,
    ): Boolean {
        if (sureMillis < 60_000L || pozisyonMillis <= 0L) return false
        val kalan = sureMillis - pozisyonMillis
        return kalan in 1_000L..kalanEsikMillis
    }
}
