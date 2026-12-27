package com.tvapp.livetv.web

import java.net.URI

/**
 * YouTube video linklerinden veya dogrudan ID'lerden 11 karakterlik video kimligini cozer.
 */
object YoutubeAdresCozumleyici {
    private val VIDEO_ID_DESENI = Regex("^[A-Za-z0-9_-]{11}$")

    fun videoIdCoz(girdi: String): String? {
        val temiz = girdi.trim()
        if (temiz.isEmpty()) return null
        if (VIDEO_ID_DESENI.matches(temiz)) return temiz

        val uri = runCatching { URI(temiz) }.getOrNull() ?: return null
        val host = uri.host?.lowercase().orEmpty()
        if (host.isEmpty()) return null

        val parcalar = uri.path?.split('/')?.filter { it.isNotBlank() }.orEmpty()
        val aday = when {
            host == "youtu.be" || host.endsWith(".youtu.be") -> parcalar.firstOrNull()
            host.contains("youtube.com") || host.contains("youtube-nocookie.com") -> {
                val queryV = sorguParametresi(uri.rawQuery, "v")
                when {
                    !queryV.isNullOrBlank() -> queryV
                    parcalar.size >= 2 && parcalar[0] in listOf("shorts", "live", "embed", "v") -> parcalar[1]
                    else -> null
                }
            }
            else -> null
        }?.trim()

        return aday?.takeIf { VIDEO_ID_DESENI.matches(it) }
    }

    fun embedUrlUret(videoId: String): String =
        "https://www.youtube.com/embed/$videoId?autoplay=1&playsinline=1&rel=0&modestbranding=1"

    private fun sorguParametresi(rawQuery: String?, anahtar: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&')
            .asSequence()
            .map { it.split('=', limit = 2) }
            .firstOrNull { it.firstOrNull() == anahtar }
            ?.getOrNull(1)
    }
}
