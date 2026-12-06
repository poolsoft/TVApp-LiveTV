package com.tvapp.livetv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class IstatistikBicimleyiciTest {

    @Test
    fun okunabilirCodecAdiBilinenKodlariCozumler() {
        assertEquals("H.264 (AVC)", IstatistikBicimleyici.okunabilirCodecAdi("avc1.640028"))
        assertEquals("H.265 (HEVC)", IstatistikBicimleyici.okunabilirCodecAdi("hev1.1.6.L120.90"))
        assertEquals("VP9", IstatistikBicimleyici.okunabilirCodecAdi("vp09.00.41.08"))
        assertEquals("AV1", IstatistikBicimleyici.okunabilirCodecAdi("av01.0.08M.08"))
        assertEquals("AAC", IstatistikBicimleyici.okunabilirCodecAdi("mp4a.40.2"))
        assertEquals("E-AC-3 (Dolby)", IstatistikBicimleyici.okunabilirCodecAdi("ec-3"))
        assertEquals("AC-3 (Dolby)", IstatistikBicimleyici.okunabilirCodecAdi("ac-3"))
        assertEquals("Opus", IstatistikBicimleyici.okunabilirCodecAdi("opus"))
        assertEquals("-", IstatistikBicimleyici.okunabilirCodecAdi(null))
        assertEquals("-", IstatistikBicimleyici.okunabilirCodecAdi("   "))
    }

    @Test
    fun tifVideoYokNedeniEtiketiBilinenKodlariCevirir() {
        assertEquals("Bilinmiyor", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(0))
        assertEquals("Ayarlanıyor", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(1))
        assertEquals("Zayıf Sinyal", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(2))
        assertEquals("Tamponlanıyor", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(3))
        assertEquals("Sadece Ses", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(4))
        assertEquals("-", IstatistikBicimleyici.tifVideoYokNedeniEtiketi(null))
    }
}
