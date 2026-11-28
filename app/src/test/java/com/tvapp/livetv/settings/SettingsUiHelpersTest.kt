package com.tvapp.livetv.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsUiHelpersTest {
    @Test
    fun `ayarDegerAdimla artirma ve azaltmada sinirlari korur`() {
        assertEquals(85, ayarDegerAdimla(80, yon = 1, adim = 5, enAz = 30, enCok = 100))
        assertEquals(75, ayarDegerAdimla(80, yon = -1, adim = 5, enAz = 30, enCok = 100))
        assertEquals(100, ayarDegerAdimla(100, yon = 1, adim = 5, enAz = 30, enCok = 100))
        assertEquals(30, ayarDegerAdimla(30, yon = -1, adim = 5, enAz = 30, enCok = 100))
    }

    @Test
    fun `ayarAramaEslesirMi bos sorguda her zaman eslesir`() {
        assertTrue(ayarAramaEslesirMi("", "OSD Teması", null))
        assertTrue(ayarAramaEslesirMi("   ", "OSD Teması", "Açıklama"))
    }

    @Test
    fun `ayarAramaEslesirMi baslik ve aciklama metinlerini Turkce karakter duyarsiz eslestirir`() {
        assertTrue(ayarAramaEslesirMi("siyah", "Kanal geçerken siyah ekran", null))
        assertTrue(ayarAramaEslesirMi("İPTV", "IPTV tampon süresi", null))
        assertTrue(
            ayarAramaEslesirMi(
                "yedek",
                "VOD tarayıcı yedeklemesi",
                "Açılmayan VOD içeriklerini tarayıcıda açar",
            ),
        )
        assertFalse(ayarAramaEslesirMi("uyku", "Kanal logosunu göster", "Listede kanal logosu görünür"))
    }
}
