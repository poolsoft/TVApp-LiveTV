package com.tvapp.livetv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class IzlemeIstatistikStoreTest {

    @Test
    fun sureBicimleSaniyeDakikaSaatFormatlariniDogruUretir() {
        assertEquals("0 sn", IzlemeIstatistikStore.sureBicimle(-5L))
        assertEquals("45 sn", IzlemeIstatistikStore.sureBicimle(45L))
        assertEquals("12 dk", IzlemeIstatistikStore.sureBicimle(12 * 60L))
        assertEquals("2 sa", IzlemeIstatistikStore.sureBicimle(2 * 3600L))
        assertEquals("1 sa 35 dk", IzlemeIstatistikStore.sureBicimle(3600L + 35 * 60L))
    }
}
