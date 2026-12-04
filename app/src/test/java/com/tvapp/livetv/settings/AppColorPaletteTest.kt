package com.tvapp.livetv.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppColorPaletteTest {

    @Test
    fun fromName_resolvesEveryDefinedPaletteAndFallsBackToOceanBlue() {
        AppColorPalette.entries.forEach { palet ->
            assertEquals(palet, AppColorPalette.fromName(palet.name))
        }
        assertEquals(AppColorPalette.OCEAN_BLUE, AppColorPalette.fromName(null))
        assertEquals(AppColorPalette.OCEAN_BLUE, AppColorPalette.fromName(""))
        assertEquals(AppColorPalette.OCEAN_BLUE, AppColorPalette.fromName("NON_EXISTENT"))
    }

    @Test
    fun palettes_haveUniqueOpaqueAccentColors() {
        val vurguRenkleri = AppColorPalette.entries.map { it.anaVurgu }
        assertEquals(AppColorPalette.entries.size, vurguRenkleri.distinct().size)
        vurguRenkleri.forEach { renk ->
            val alfa = (renk ushr 24) and 0xFF
            assertEquals(0xFF, alfa)
        }
    }
}
