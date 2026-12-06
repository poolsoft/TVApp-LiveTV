package com.tvapp.livetv.ui

import java.util.Locale

object IstatistikBicimleyici {
    fun okunabilirCodecAdi(hamCodec: String?): String {
        val temiz = hamCodec?.trim()?.takeIf { it.isNotEmpty() } ?: return "-"
        val kucuk = temiz.lowercase(Locale.ROOT)
        return when {
            kucuk.contains("avc") || kucuk.contains("h264") || kucuk.contains("h.264") -> "H.264 (AVC)"
            kucuk.contains("hev") || kucuk.contains("hvc") || kucuk.contains("h265") || kucuk.contains("h.265") -> "H.265 (HEVC)"
            kucuk.contains("vp09") || kucuk.contains("vp9") -> "VP9"
            kucuk.contains("av01") || kucuk.contains("av1") -> "AV1"
            kucuk.contains("mp2v") || kucuk.contains("mpeg2") -> "MPEG-2"
            kucuk.contains("ec-3") || kucuk.contains("eac3") -> "E-AC-3 (Dolby)"
            kucuk.contains("ac-3") || kucuk.contains("ac3") -> "AC-3 (Dolby)"
            kucuk.contains("mp4a") || kucuk.contains("aac") -> "AAC"
            kucuk.contains("opus") -> "Opus"
            kucuk.contains("mpeg") || kucuk.contains("mp3") -> "MP3"
            kucuk.contains("dts") -> "DTS"
            else -> temiz.substringAfterLast('/').take(16)
        }
    }

    fun tifVideoYokNedeniEtiketi(reason: Int?): String = when (reason) {
        0 -> "Bilinmiyor"
        1 -> "Ayarlanıyor"
        2 -> "Zayıf Sinyal"
        3 -> "Tamponlanıyor"
        4 -> "Sadece Ses"
        else -> reason?.toString() ?: "-"
    }
}
