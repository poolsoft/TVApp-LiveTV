package com.tvapp.livetv.web

import com.tvapp.livetv.model.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebKanalDuzenleyiciMantigiTest {

    @Test
    fun tekliKanalHedefinUstuneVeAltinaDogruTasinir() {
        val sira = listOf("k1", "k2", "k3", "k4", "k5")

        assertEquals(
            listOf("k1", "k4", "k2", "k3", "k5"),
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(sira, setOf("k4"), "k2", BirakmaKonumu.UST),
        )
        assertEquals(
            listOf("k1", "k2", "k4", "k3", "k5"),
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(sira, setOf("k4"), "k2", BirakmaKonumu.ALT),
        )
        // Aşağı sürüklemede 1 kayma hatası olmamalı
        assertEquals(
            listOf("k2", "k3", "k1", "k4", "k5"),
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(sira, setOf("k1"), "k3", BirakmaKonumu.ALT),
        )
        assertEquals(
            listOf("k2", "k1", "k3", "k4", "k5"),
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(sira, setOf("k1"), "k3", BirakmaKonumu.UST),
        )
    }

    @Test
    fun cokluSecimBlokHalindeGoreceliSirayiKoruyarakTasinir() {
        val sira = listOf("k1", "k2", "k3", "k4", "k5", "k6")

        assertEquals(
            listOf("k1", "k3", "k5", "k2", "k4", "k6"),
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(
                sira,
                setOf("k4", "k2"),
                "k5",
                BirakmaKonumu.ALT,
            ),
        )
        // Hedef seçili blok içindeyse değişiklik yapılmaz
        assertEquals(
            sira,
            WebKanalDuzenleyiciMantigi.blokTasiHedefKanala(sira, setOf("k2", "k4"), "k2", BirakmaKonumu.UST),
        )
    }

    @Test
    fun adimTasimaTekliVeCokluBlokIleCalisir() {
        val sira = listOf("k1", "k2", "k3", "k4", "k5")

        assertEquals(
            listOf("k1", "k3", "k2", "k4", "k5"),
            WebKanalDuzenleyiciMantigi.blokAdimTasi(sira, setOf("k3"), -1),
        )
        assertEquals(
            listOf("k1", "k2", "k4", "k3", "k5"),
            WebKanalDuzenleyiciMantigi.blokAdimTasi(sira, setOf("k3"), 1),
        )
        // Çoklu seçim blok halinde yukarı kayar
        assertEquals(
            listOf("k1", "k3", "k5", "k2", "k4"),
            WebKanalDuzenleyiciMantigi.blokAdimTasi(sira, setOf("k3", "k5"), -1),
        )
    }

    @Test
    fun numarayaTasimaSinirlariGuvenliKorur() {
        val sira = listOf("k1", "k2", "k3", "k4", "k5")

        assertEquals(
            listOf("k4", "k1", "k2", "k3", "k5"),
            WebKanalDuzenleyiciMantigi.blokTasiNumaraya(sira, setOf("k4"), 1),
        )
        assertEquals(
            listOf("k1", "k3", "k5", "k2", "k4"),
            WebKanalDuzenleyiciMantigi.blokTasiNumaraya(sira, setOf("k2", "k4"), 99),
        )
    }

    @Test
    fun saglikVeKaynakFiltreleriTumDurumlariDogruEsler() {
        assertTrue(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("all", null))
        assertTrue(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("working", StreamHealthStatus.WORKING))
        assertFalse(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("working", StreamHealthStatus.BROKEN))
        assertTrue(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("broken", StreamHealthStatus.BROKEN))
        assertTrue(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("broken", StreamHealthStatus.TIMEOUT))
        assertFalse(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("broken", null))
        assertTrue(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("unchecked", null))
        assertFalse(WebKanalDuzenleyiciMantigi.saglikDurumuEslesiyorMu("unchecked", StreamHealthStatus.WORKING))

        assertTrue(WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu("all", LiveChannel.Source.IPTV))
        assertTrue(WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu("iptv", LiveChannel.Source.IPTV))
        assertFalse(WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu("tif", LiveChannel.Source.IPTV))
        assertTrue(WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu("tif", LiveChannel.Source.TIF))
        assertFalse(WebKanalDuzenleyiciMantigi.kaynakTuruEslesiyorMu("iptv", LiveChannel.Source.TIF))
    }

    @Test
    fun webAdminHostCanliDegisiklikVeOynatmaDinleyicileriniCagirir() {
        var degisimSayisi = 0
        val oynatilanlar = mutableListOf<String>()
        val degisimDinleyicisi: () -> Unit = { degisimSayisi++ }
        val oynatmaDinleyicisi: (String) -> Unit = { oynatilanlar.add(it) }

        WebAdminHost.veriDegisimDinleyicisiEkle(degisimDinleyicisi)
        WebAdminHost.oynatmaDinleyicisiEkle(oynatmaDinleyicisi)
        try {
            WebAdminHost.veriDegisikligiBildir()
            assertEquals(1, degisimSayisi)

            assertTrue(WebAdminHost.kanalOynatmaIstegiGonder("iptv:1:ch42"))
            assertEquals(listOf("iptv:1:ch42"), oynatilanlar)
            assertFalse(WebAdminHost.kanalOynatmaIstegiGonder("   "))
        } finally {
            WebAdminHost.veriDegisimDinleyicisiKaldir(degisimDinleyicisi)
            WebAdminHost.oynatmaDinleyicisiKaldir(oynatmaDinleyicisi)
        }
    }
}
