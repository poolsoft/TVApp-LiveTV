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
    fun `embedHtmlUret sessizBasla false iken mute sifir uretir`() {
        val html = YoutubeAdresCozumleyici.embedHtmlUret("dQw4w9WgXcQ", sessizBasla = false)
        assertTrue(html.contains("mute=0"))
    }
}
