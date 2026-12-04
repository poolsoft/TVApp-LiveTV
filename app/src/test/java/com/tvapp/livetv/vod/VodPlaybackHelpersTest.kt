package com.tvapp.livetv.vod

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VodPlaybackHelpersTest {

    @Test
    fun kademeliSarmaAdimiMillis_scalesAcrossConsecutivePresses() {
        assertEquals(10_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(1))
        assertEquals(10_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(2))
        assertEquals(30_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(3))
        assertEquals(30_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(4))
        assertEquals(60_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(5))
        assertEquals(60_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(6))
        assertEquals(180_000L, VodPlaybackHelpers.kademeliSarmaAdimiMillis(7))
    }

    @Test
    fun sarmaEtiketi_formatsSecondsAndMinutesWithSign() {
        assertEquals("+10sn", VodPlaybackHelpers.sarmaEtiketi(10_000L))
        assertEquals("-30sn", VodPlaybackHelpers.sarmaEtiketi(-30_000L))
        assertEquals("+1dk", VodPlaybackHelpers.sarmaEtiketi(60_000L))
        assertEquals("-3dk", VodPlaybackHelpers.sarmaEtiketi(-180_000L))
    }

    @Test
    fun bitisZamaniHesapla_returnsEndTimestampOnlyForValidPlayback() {
        assertEquals(1_050_000L, VodPlaybackHelpers.bitisZamaniHesapla(1_000_000L, 10_000L, 60_000L))
        assertNull(VodPlaybackHelpers.bitisZamaniHesapla(1_000_000L, 0L, 0L))
        assertNull(VodPlaybackHelpers.bitisZamaniHesapla(1_000_000L, 60_000L, 60_000L))
        assertNull(VodPlaybackHelpers.bitisZamaniHesapla(1_000_000L, -5L, 60_000L))
    }

    @Test
    fun sonrakiBolumTetiklenmeliMi_triggersWithinThresholdForLongEnoughVideos() {
        assertFalse(VodPlaybackHelpers.sonrakiBolumTetiklenmeliMi(45_000L, 50_000L))
        assertFalse(VodPlaybackHelpers.sonrakiBolumTetiklenmeliMi(50_000L, 120_000L))
        assertTrue(VodPlaybackHelpers.sonrakiBolumTetiklenmeliMi(100_000L, 120_000L))
        assertFalse(VodPlaybackHelpers.sonrakiBolumTetiklenmeliMi(119_500L, 120_000L))
    }
}
