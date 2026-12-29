package com.tvapp.livetv.data

import com.tvapp.livetv.web.YoutubeAdresCozumleyici
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YoutubeCanliTarayiciTest {

    @Test
    fun `takeoutCsvAyristir tirnakli ve yinelenen satirlari ayristirir`() {
        val csv = """
            Channel Id,Channel Url,Channel Title
            UC1234567890123456789012,http://www.youtube.com/channel/UC1234567890123456789012,"Haber, Canlı"
            UC1234567890123456789012,http://www.youtube.com/channel/UC1234567890123456789012,"Haber, Canlı"
            UCabcdefghijklmnopqrstuv,http://www.youtube.com/channel/UCabcdefghijklmnopqrstuv,Bilim TV
        """.trimIndent()

        val kanallar = YoutubeAbonelikStore.takeoutCsvAyristir(csv)

        assertEquals(2, kanallar.size)
        assertEquals("UC1234567890123456789012", kanallar[0].kanalId)
        assertEquals("Haber, Canlı", kanallar[0].ad)
        assertEquals("UCabcdefghijklmnopqrstuv", kanallar[1].kanalId)
        assertEquals("Bilim TV", kanallar[1].ad)
    }

    @Test
    fun `canliHtmlAyristir aktif canli yayini bulur`() {
        val html = """
            <html><head>
            <link rel="canonical" href="https://www.youtube.com/watch?v=dQw4w9WgXcQ">
            <meta name="title" content="Son Dakika &amp; Canlı Yayın">
            </head><body><script>{"isLive":true,"videoId":"dQw4w9WgXcQ"}</script></body></html>
        """.trimIndent()
        val kanal = YoutubeTakipKanali("UC1234567890123456789012", "Haber TV")

        val yayin = YoutubeCanliTarayici.canliHtmlAyristir(html, kanal)

        assertNotNull(yayin)
        assertEquals("dQw4w9WgXcQ", yayin?.videoId)
        assertEquals("Son Dakika & Canlı Yayın", yayin?.yayinBasligi)
        assertEquals("Haber TV", yayin?.kanalAdi)
    }

    @Test
    fun `canliHtmlAyristir yaklasan veya cevrimdisi yayini reddeder`() {
        val kanal = YoutubeTakipKanali("UC1234567890123456789012", "Haber TV")
        val yaklasanHtml = """
            <link rel="canonical" href="https://www.youtube.com/watch?v=dQw4w9WgXcQ">
            <script>{"isLive":true,"isUpcoming":true}</script>
        """.trimIndent()
        val cevrimdisiHtml = "<html><title>Haber TV - YouTube</title></html>"

        assertNull(YoutubeCanliTarayici.canliHtmlAyristir(yaklasanHtml, kanal))
        assertNull(YoutubeCanliTarayici.canliHtmlAyristir(cevrimdisiHtml, kanal))
    }

    @Test
    fun `kanalGirdisiNormalle farkli formatlari dogru ayirir`() {
        assertEquals(
            "UC1234567890123456789012" to null,
            YoutubeCanliTarayici.kanalGirdisiNormalle("UC1234567890123456789012"),
        )
        assertEquals(
            "UC1234567890123456789012" to null,
            YoutubeCanliTarayici.kanalGirdisiNormalle("https://www.youtube.com/channel/UC1234567890123456789012/live"),
        )
        assertEquals(
            null to "@haberturk",
            YoutubeCanliTarayici.kanalGirdisiNormalle("@haberturk"),
        )
        assertEquals(
            null to "@haberturk",
            YoutubeCanliTarayici.kanalGirdisiNormalle("https://www.youtube.com/@haberturk/streams"),
        )
    }

    @Test
    fun `embedHtmlUret sessizBasla false iken mute sifir ve kontrolleri uretir`() {
        val html = YoutubeAdresCozumleyici.embedHtmlUret("dQw4w9WgXcQ", sessizBasla = false)
        assertTrue(html.contains("mute=0"))
        assertTrue(html.contains("controls=0"))
        assertTrue(html.contains("ytTogglePlay"))
        assertTrue(html.contains("ytSeekBy"))
        assertTrue(html.contains("ytJumpLive"))
    }

    @Test
    fun `akilliTaramaListesiSec favori varsa sadece favorileri yoksa ilk 25 kanali secer`() {
        val kanallar = (1..30).map { i ->
            YoutubeTakipKanali(
                kanalId = "UC12345678901234567890%02d".format(i),
                ad = "Kanal $i",
                favori = (i == 5 || i == 28),
            )
        }
        val favoriliSecim = YoutubeCanliTarayici.akilliTaramaListesiSec(kanallar)
        assertEquals(2, favoriliSecim.size)
        assertEquals("Kanal 5", favoriliSecim[0].ad)
        assertEquals("Kanal 28", favoriliSecim[1].ad)

        val favorisiz = kanallar.map { it.copy(favori = false) }
        val ilk25 = YoutubeCanliTarayici.akilliTaramaListesiSec(favorisiz)
        assertEquals(25, ilk25.size)
    }

    @Test
    fun `onbellek guncelleme ve tek kanal temizleme dogru calisir`() {
        YoutubeCanliTarayici.onbellekTemizle()
        val y1 = YoutubeCanliYayin("UC1", "Kanal 1", "vid11111111", "Baslik 1", "https://i.ytimg.com/vi/vid11111111/hqdefault.jpg")
        YoutubeCanliTarayici.onbellekGuncelle(listOf(y1), tamDegistir = true, simdiMs = 1_000L)

        assertTrue(YoutubeCanliTarayici.onbellekGecerliMi(simdiMs = 60_000L))
        assertEquals(1, YoutubeCanliTarayici.onbellekYayinlariOku().size)

        YoutubeCanliTarayici.onbellekTekKanalGuncelle("UC1", null, simdiMs = 60_000L)
        assertEquals(0, YoutubeCanliTarayici.onbellekYayinlariOku().size)
        YoutubeCanliTarayici.onbellekTemizle()
    }
}
