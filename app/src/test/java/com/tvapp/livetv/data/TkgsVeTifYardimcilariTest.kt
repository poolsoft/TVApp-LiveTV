package com.tvapp.livetv.data

import com.tvapp.livetv.main.UyduIptvYedekEsleyici
import com.tvapp.livetv.model.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TkgsVeTifYardimcilariTest {

    private fun uyduKanal(
        id: Long,
        ad: String,
        videoFormat: String? = null,
        serviceType: String? = null,
        groupTitle: String? = null,
    ) = LiveChannel(
        id = id,
        sourceKey = "tif:$id:42:1:$id",
        inputId = "com.vendor.tv/.TunerInput",
        displayNumber = id.toString(),
        displayName = ad,
        uri = "content://android.media.tv/channel/$id",
        videoFormat = videoFormat,
        serviceType = serviceType,
        source = LiveChannel.Source.TIF,
        groupTitle = groupTitle,
    )

    private fun iptvKanal(
        id: Long,
        ad: String,
        inMainList: Boolean = true,
        vod: Boolean = false,
    ) = LiveChannel(
        id = id,
        sourceKey = "iptv:1:$id",
        inputId = "iptv:1",
        displayNumber = id.toString(),
        displayName = ad,
        uri = "http://example.com/live/$id.ts",
        iptvContentType = if (vod) "VOD" else "LIVE",
        inMainList = inMainList,
        source = LiveChannel.Source.IPTV,
    )

    @Test
    fun tkgsKategoriBelirlemeBilinenKanallariDogruAyirir() {
        assertEquals(TkgsKategori.ULUSAL, TkgsSiralayici.kategoriBelirle(uyduKanal(1, "TRT 1 HD")))
        assertEquals(TkgsKategori.HABER, TkgsSiralayici.kategoriBelirle(uyduKanal(2, "CNN TÜRK HD")))
        assertEquals(TkgsKategori.SPOR, TkgsSiralayici.kategoriBelirle(uyduKanal(3, "TRT SPOR YILDIZ")))
        assertEquals(TkgsKategori.BELGESEL, TkgsSiralayici.kategoriBelirle(uyduKanal(4, "DMAX HD")))
        assertEquals(TkgsKategori.COCUK, TkgsSiralayici.kategoriBelirle(uyduKanal(5, "TRT ÇOCUK")))
        assertEquals(TkgsKategori.MUZIK, TkgsSiralayici.kategoriBelirle(uyduKanal(6, "KRAL POP TV")))
        assertEquals(
            TkgsKategori.RADYO,
            TkgsSiralayici.kategoriBelirle(
                uyduKanal(7, "TRT FM", serviceType = android.media.tv.TvContract.Channels.SERVICE_TYPE_AUDIO),
            ),
        )
        assertEquals(TkgsKategori.YEREL, TkgsSiralayici.kategoriBelirle(uyduKanal(8, "ANADOLU TV")))
    }

    @Test
    fun ilkKurulumSiralamasiKategorileriVeHdOnceliginiKorur() {
        val kanallar = listOf(
            uyduKanal(1, "CNN TÜRK HD"),
            uyduKanal(2, "TRT 1"),
            uyduKanal(3, "TRT 1 HD"),
            iptvKanal(99, "IPTV Kanal"),
            uyduKanal(4, "DMAX HD"),
        )
        val sirali = TkgsSiralayici.ilkKurulumSirasiOlustur(kanallar)
        assertEquals(
            listOf(
                "tif:3:42:1:3", // TRT 1 HD (Ulusal + HD)
                "tif:2:42:1:2", // TRT 1 (Ulusal + SD)
                "tif:1:42:1:1", // CNN TÜRK HD (Haber)
                "tif:4:42:1:4", // DMAX HD (Belgesel)
                "iptv:1:99",    // IPTV korunur
            ),
            sirali,
        )
    }

    @Test
    fun sablonDisaVeIceAktarmaSourceKeyVeAdIleEsler() {
        val mevcut = listOf(
            uyduKanal(10, "TRT 1 HD", groupTitle = "Ulusal"),
            uyduKanal(11, "ATV HD", groupTitle = "Ulusal"),
            iptvKanal(50, "IPTV Test"),
        )
        val json = TkgsSiralayici.sablonJsonUret(mevcut)
        // Farkli sourceKey ama ayni kanal adi olan yeni tarama kanaliyla test et
        val yeniTarama = listOf(
            uyduKanal(11, "ATV HD"),
            uyduKanal(999, "TRT 1 HD"),
            iptvKanal(50, "IPTV Test"),
        )
        val sonuc = TkgsSiralayici.sablonJsonUygula(yeniTarama, json)
        assertEquals(2, sonuc.eslesenSayisi)
        assertEquals(listOf("tif:999:42:1:999", "tif:11:42:1:11", "iptv:1:50"), sonuc.yeniSira)
        assertEquals("Ulusal", sonuc.kategoriHaritasi["tif:999:42:1:999"])
    }

    @Test
    fun tifTaramaFarkiYalnizcaUyduKanallarindakiDegisikligiBulur() {
        val onceki = listOf(uyduKanal(1, "TRT 1"), uyduKanal(2, "ATV"), iptvKanal(5, "IPTV"))
        val sonraki = listOf(uyduKanal(1, "TRT 1"), uyduKanal(3, "SHOW"), iptvKanal(6, "IPTV 2"))
        val fark = TifTaramaFarki.tifTaramaFarkiHesapla(onceki, sonraki)
        assertEquals(listOf("SHOW"), fark.eklenenler.map { it.displayName })
        assertEquals(listOf("ATV"), fark.kaldirilanlar.map { it.displayName })
    }

    @Test
    fun uyduIptvYedekEsleyiciBozukOlmayanEnIyiKanaliSecer() {
        val uydu = uyduKanal(1, "TRT 1 HD")
        val bozuk = iptvKanal(10, "TR: TRT 1 FHD")
        val calisan = iptvKanal(11, "TR: TRT 1 HD", inMainList = true)
        val vod = iptvKanal(12, "TRT 1 HD", vod = true)
        val alakasiz = iptvKanal(13, "Show TV HD")

        val secilen = UyduIptvYedekEsleyici.yedekIptvKanaliBul(
            uyduKanali = uydu,
            adaylar = listOf(bozuk, vod, alakasiz, calisan),
            bozukAnahtarlar = setOf(bozuk.sourceKey),
        )
        assertNotNull(secilen)
        assertEquals(calisan.sourceKey, secilen?.sourceKey)

        assertNull(
            UyduIptvYedekEsleyici.yedekIptvKanaliBul(uydu, listOf(alakasiz), emptySet()),
        )
    }

    @Test
    fun transponderOzetiYalnizcaGercekAlanlariGosterir() {
        val bos = TifTransponderOzeti.transponderOzetSatirlari(emptyList())
        assertTrue(bos.isEmpty())

        val ham = listOf(
            "original_network_id" to "42",
            "transport_stream_id" to "108",
            "service_id" to "1501",
            "internal_provider_data.frequency" to "11958",
            "internal_provider_data.symbolRate" to "27500",
            "internal_provider_data.polarization" to "V",
        )
        val ozet = TifTransponderOzeti.transponderOzetSatirlari(ham)
        assertEquals(4, ozet.size)
        assertEquals("ONID / TSID / SID" to "42 / 108 / 1501", ozet[0])
        assertEquals("Frekans" to "11958", ozet[1])
        assertEquals("Sembol Oranı" to "27500", ozet[2])
        assertEquals("Polarizasyon" to "V", ozet[3])
    }
}
