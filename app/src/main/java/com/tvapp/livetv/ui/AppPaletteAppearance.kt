package com.tvapp.livetv.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View
import com.tvapp.livetv.settings.AppColorPalette
import com.tvapp.livetv.settings.OsdTheme

object AppPaletteAppearance {

    private fun dp(context: Context, value: Float): Int =
        (value * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    private fun sekil(
        dolgu: Int,
        koseDp: Float,
        context: Context,
        kenarlikRenk: Int = Color.TRANSPARENT,
        kenarlikDp: Float = 0f,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = context.resources.displayMetrics.density * koseDp
        setColor(dolgu)
        if (kenarlikDp > 0f) {
            setStroke(dp(context, kenarlikDp), kenarlikRenk)
        }
    }

    fun ayarSatirArkaPlani(context: Context, palet: AppColorPalette): StateListDrawable =
        StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                sekil(palet.odakDolgu, 10f, context, palet.anaVurgu, 1.5f),
            )
            addState(
                intArrayOf(),
                sekil(Color.TRANSPARENT, 10f, context),
            )
        }

    fun ayarSekmeArkaPlani(
        context: Context,
        palet: AppColorPalette,
        masterDetail: Boolean,
    ): StateListDrawable = StateListDrawable().apply {
        val kose = if (masterDetail) 12f else 18f
        addState(
            intArrayOf(android.R.attr.state_focused),
            sekil(palet.odakDolgu, kose, context, palet.anaVurgu, 2f),
        )
        addState(
            intArrayOf(android.R.attr.state_selected),
            sekil(palet.seciliDolgu, kose, context, palet.anaVurgu, 1.5f),
        )
        addState(
            intArrayOf(),
            sekil(0x1AFFFFFF, kose, context),
        )
    }

    fun ayarSekmeMetinRengi(primary: Int, secondary: Int): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_selected),
            intArrayOf(),
        ),
        intArrayOf(primary, primary, secondary),
    )

    fun ayarAnahtarTrackArkaPlani(context: Context, palet: AppColorPalette): StateListDrawable =
        StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_selected),
                sekil(palet.anaVurgu, 12f, context),
            )
            addState(
                intArrayOf(android.R.attr.state_activated),
                sekil(palet.anaVurgu, 12f, context),
            )
            addState(
                intArrayOf(),
                sekil(0xFF3A424E.toInt(), 12f, context),
            )
        }

    fun ayarStepperButonArkaPlani(context: Context, palet: AppColorPalette): StateListDrawable =
        StateListDrawable().apply {
            addState(
                intArrayOf(android.R.attr.state_focused),
                sekil(palet.odakDolgu, 8f, context, palet.anaVurgu, 1.5f),
            )
            addState(
                intArrayOf(),
                sekil(0x26FFFFFF, 8f, context),
            )
        }

    fun paletKartArkaPlani(
        context: Context,
        palet: AppColorPalette,
        secili: Boolean,
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_focused),
            sekil(palet.odakDolgu, 12f, context, palet.anaVurgu, 2f),
        )
        if (secili) {
            addState(
                intArrayOf(),
                sekil(palet.seciliDolgu, 12f, context, palet.anaVurgu, 1.5f),
            )
        } else {
            addState(
                intArrayOf(),
                sekil(0x1CFFFFFF, 12f, context, 0x26FFFFFF, 1f),
            )
        }
    }

    fun paletDaireArkaPlani(
        context: Context,
        renk: Int,
        secili: Boolean,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(renk)
        if (secili) {
            setStroke(dp(context, 2f), Color.WHITE)
        }
    }

    fun kanalSatirArkaPlani(
        context: Context,
        theme: OsdTheme,
        palet: AppColorPalette,
    ): StateListDrawable = StateListDrawable().apply {
        val kose = when (theme) {
            OsdTheme.DEFAULT -> 4f
            OsdTheme.GLASS -> 8f
            OsdTheme.HIGH_CONTRAST -> 4f
        }
        val odakDolgu = when (theme) {
            OsdTheme.HIGH_CONTRAST -> 0xFF14181D.toInt()
            else -> palet.odakDolgu
        }
        val normalDolgu = when (theme) {
            OsdTheme.HIGH_CONTRAST -> 0xFF0A0D10.toInt()
            else -> Color.TRANSPARENT
        }
        addState(
            intArrayOf(android.R.attr.state_focused),
            sekil(odakDolgu, kose, context, palet.anaVurgu, 2f),
        )
        addState(
            intArrayOf(android.R.attr.state_selected),
            sekil(palet.seciliDolgu, kose, context),
        )
        addState(
            intArrayOf(),
            sekil(normalDolgu, kose, context),
        )
    }

    fun pipArkaPlan(context: Context): GradientDrawable =
        sekil(Color.BLACK, 8f, context)

    fun pipAktifCerceveArkaPlani(context: Context, palet: AppColorPalette): GradientDrawable =
        sekil(Color.TRANSPARENT, 8f, context, palet.anaVurgu, 2.5f)

    fun vodPosterOdakArkaPlani(context: Context, palet: AppColorPalette): GradientDrawable =
        sekil(palet.odakDolgu, 10f, context, palet.anaVurgu, 2f)

    fun vodKontrolSeciliArkaPlani(context: Context, palet: AppColorPalette): GradientDrawable =
        sekil(palet.seciliDolgu, 10f, context, palet.anaVurgu, 2f)

    fun panelKenarlikUygula(view: View, palet: AppColorPalette, theme: OsdTheme) {
        val bg = view.background?.mutate()
        if (bg is GradientDrawable) {
            val kalinlik = if (theme == OsdTheme.HIGH_CONTRAST) 1.5f else 1f
            val renk = if (theme == OsdTheme.HIGH_CONTRAST) palet.anaVurgu else palet.panelKenarlik
            bg.setStroke(dp(view.context, kalinlik), renk)
        }
    }
}
