package com.tvapp.livetv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MultiViewChannelAdapterTest {

    @Test
    fun stabilKimlikUretFarkliKaynakAnahtarlariIcinCakismaUretmez() {
        val tifKey = "tif:com.android.tv/.TvInputService:101"
        val iptvKey = "iptv:12:101"

        assertEquals(
            MultiViewChannelAdapter.stabilKimlikUret(tifKey),
            MultiViewChannelAdapter.stabilKimlikUret(tifKey),
        )
        assertNotEquals(
            MultiViewChannelAdapter.stabilKimlikUret(tifKey),
            MultiViewChannelAdapter.stabilKimlikUret(iptvKey),
        )
    }
}
