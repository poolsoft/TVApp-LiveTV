package com.tvapp.livetv.settings

import java.util.Locale

private val TURKCE_LOCALE = Locale.forLanguageTag("tr")

/**
 * Sayisal ayar satirlarinda artirma/azaltma adimini guvenli sinirlar icinde hesaplar.
 */
fun ayarDegerAdimla(
    mevcut: Int,
    yon: Int,
    adim: Int,
    enAz: Int,
    enCok: Int,
): Int {
    if (enAz >= enCok) return enAz
    val adimli = mevcut + yon * adim
    return adimli.coerceIn(enAz, enCok)
}

/**
 * Ayarlar aramasinda baslik ve opsiyonel aciklama metnini buyuk/kucuk harf duyarsiz eslestirir.
 */
fun ayarAramaEslesirMi(
    sorgu: String,
    baslik: String,
    aciklama: String? = null,
): Boolean {
    val temizSorgu = sorgu.trim()
    if (temizSorgu.isEmpty()) return true
    val kucukSorgu = metniKucult(temizSorgu)
    if (metniKucult(baslik).contains(kucukSorgu)) return true
    if (!aciklama.isNullOrBlank() && metniKucult(aciklama).contains(kucukSorgu)) return true
    return false
}

private fun metniKucult(metin: String): String =
    metin.replace('İ', 'i')
        .replace('I', 'i')
        .replace('ı', 'i')
        .lowercase(TURKCE_LOCALE)
