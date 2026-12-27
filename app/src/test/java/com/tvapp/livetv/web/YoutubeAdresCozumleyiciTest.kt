package com.tvapp.livetv.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YoutubeAdresCozumleyiciTest {

    @Test
    fun gecerliTumYoutubeFormatlarindanVideoIdCozulur() {
        assertEquals("dQw4w9WgXcQ", YoutubeAdresCozumleyici.videoIdCoz("dQw4w9WgXcQ"))
        assertEquals(
            "dQw4w9WgXcQ",
            YoutubeAdresCozumleyici.videoIdCoz("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YoutubeAdresCozumleyici.videoIdCoz("https://youtu.be/dQw4w9WgXcQ?si=abc"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YoutubeAdresCozumleyici.videoIdCoz("https://www.youtube.com/shorts/dQw4w9WgXcQ"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YoutubeAdresCozumleyici.videoIdCoz("https://www.youtube.com/live/dQw4w9WgXcQ?feature=share"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            YoutubeAdresCozumleyici.videoIdCoz("https://www.youtube.com/embed/dQw4w9WgXcQ"),
        )
    }

    @Test
    fun gecersizAdreslerdeNullDoner() {
        assertNull(YoutubeAdresCozumleyici.videoIdCoz(""))
        assertNull(YoutubeAdresCozumleyici.videoIdCoz("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(YoutubeAdresCozumleyici.videoIdCoz("https://www.youtube.com/channel/UC123"))
        assertNull(YoutubeAdresCozumleyici.videoIdCoz("kisa"))
    }

    @Test
    fun embedHtmlVeOriginHata153IcinGecerliRefererIcermeli() {
        assertEquals("https://com.tvapp.livetv", YoutubeAdresCozumleyici.embedOriginUret("com.tvapp.livetv"))
        val html = YoutubeAdresCozumleyici.embedHtmlUret("dQw4w9WgXcQ")
        org.junit.Assert.assertTrue(html.contains("strict-origin-when-cross-origin"))
        org.junit.Assert.assertTrue(html.contains("https://www.youtube.com/embed/dQw4w9WgXcQ"))
        org.junit.Assert.assertTrue(html.contains("mute=1"))
        org.junit.Assert.assertTrue(html.contains("setYtMuted"))
    }
}
