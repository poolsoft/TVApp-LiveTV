package com.tvapp.livetv.settings

import androidx.annotation.StringRes
import com.tvapp.livetv.R

enum class AppColorPalette(
    val anaVurgu: Int,
    val seciliDolgu: Int,
    val odakDolgu: Int,
    val panelKenarlik: Int,
    @StringRes val adRes: Int,
) {
    OCEAN_BLUE(
        anaVurgu = 0xFF33B5E5.toInt(),
        seciliDolgu = 0x4833B5E5.toInt(),
        odakDolgu = 0xC81B2C38.toInt(),
        panelKenarlik = 0x5533B5E5.toInt(),
        adRes = R.string.palette_ocean_blue,
    ),
    EMERALD_GREEN(
        anaVurgu = 0xFF26D97F.toInt(),
        seciliDolgu = 0x4426D97F.toInt(),
        odakDolgu = 0xC8162E24.toInt(),
        panelKenarlik = 0x5526D97F.toInt(),
        adRes = R.string.palette_emerald_green,
    ),
    AMBER_GOLD(
        anaVurgu = 0xFFF5A623.toInt(),
        seciliDolgu = 0x44F5A623.toInt(),
        odakDolgu = 0xC8332714.toInt(),
        panelKenarlik = 0x55F5A623.toInt(),
        adRes = R.string.palette_amber_gold,
    ),
    RUBY_RED(
        anaVurgu = 0xFFFF4D5A.toInt(),
        seciliDolgu = 0x44FF4D5A.toInt(),
        odakDolgu = 0xC836191D.toInt(),
        panelKenarlik = 0x55FF4D5A.toInt(),
        adRes = R.string.palette_ruby_red,
    ),
    AMETHYST_PURPLE(
        anaVurgu = 0xFFA855F7.toInt(),
        seciliDolgu = 0x44A855F7.toInt(),
        odakDolgu = 0xC8281B38.toInt(),
        panelKenarlik = 0x55A855F7.toInt(),
        adRes = R.string.palette_amethyst_purple,
    ),
    TEAL_CYAN(
        anaVurgu = 0xFF14B8A6.toInt(),
        seciliDolgu = 0x4414B8A6.toInt(),
        odakDolgu = 0xC8142E2D.toInt(),
        panelKenarlik = 0x5514B8A6.toInt(),
        adRes = R.string.palette_teal_cyan,
    );

    companion object {
        fun fromName(value: String?): AppColorPalette =
            entries.firstOrNull { it.name == value } ?: OCEAN_BLUE
    }
}
