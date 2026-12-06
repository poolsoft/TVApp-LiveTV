package com.tvapp.livetv.playback

import java.net.URI

/** Reconnect policy for live sources that close the HTTP connection on a
 *  regular cadence (byte count or wall clock) instead of failing. A normal
 *  end-of-input reconnects immediately; abnormal failures back off with a
 *  capped exponential delay and give Media3 error handling back after
 *  LIVE_RECONNECT_MAX_CONSECUTIVE_FAILURES so the player retry and watchdog
 *  paths take over instead of a silent infinite loop. */
internal const val LIVE_RECONNECT_BASE_DELAY_MS = 300L
internal const val LIVE_RECONNECT_MAX_DELAY_MS = 4_000L
internal const val LIVE_RECONNECT_MAX_CONSECUTIVE_FAILURES = 4

private val COMPATIBLE_LIVE_CONTENT_TYPES = setOf(
    "video/mp2t",
    "video/mp2p",
    "video/ts",
    "video/x-mpegts",
    "video/mpeg",
    "application/octet-stream",
    "binary/octet-stream",
)

internal fun canliOtomatikYenidenBaglanmaAktifMi(
    otomatikKurtarma: Boolean,
    surekliYenidenBaglan: Boolean,
    ortusmeTemizle: Boolean,
    icerikTuru: String?,
): Boolean {
    val vodMu = icerikTuru.equals("VOD", ignoreCase = true) || icerikTuru.equals("CATCHUP", ignoreCase = true)
    if (vodMu) return false
    return surekliYenidenBaglan || ortusmeTemizle || otomatikKurtarma
}

internal fun shouldReconnectAfterEndOfInput(
    consecutiveFailures: Int,
    connectionDeliveredBytes: Boolean,
): Boolean = connectionDeliveredBytes &&
    consecutiveFailures < LIVE_RECONNECT_MAX_CONSECUTIVE_FAILURES

internal fun liveReconnectBackoffMillis(consecutiveFailures: Int): Long = when {
    consecutiveFailures <= 0 -> 0L
    else -> (LIVE_RECONNECT_BASE_DELAY_MS shl (consecutiveFailures - 1).coerceIn(0, 4))
        .coerceAtMost(LIVE_RECONNECT_MAX_DELAY_MS)
}

/** Diagnostics summary that never carries query parameters such as MAC,
 *  stream or play tokens that live inside private IPTV URLs. */
internal fun liveConnectionSummary(value: String): String {
    val uri = runCatching { URI(value) }.getOrNull() ?: return "unknown"
    val host = uri.host ?: return "scheme=${uri.scheme}"
    return "${uri.scheme}://$host"
}

internal fun canReconnectLiveRequest(contentType: String?, position: Long, length: Long, httpMethod: Int): Boolean =
    canReconnectLiveRequest(contentType, position, length, httpMethod, null)

internal fun canReconnectLiveRequest(
    contentType: String?,
    position: Long,
    length: Long,
    httpMethod: Int,
    uriString: String?,
): Boolean {
    if (position != 0L || length != -1L || httpMethod != 1) return false
    val uriLower = uriString?.lowercase().orEmpty()
    if (uriLower.endsWith(".m3u8") || uriLower.contains(".m3u8?")) return false
    val cleanType = contentType?.substringBefore(';')?.trim()?.lowercase()
    if (cleanType == "application/vnd.apple.mpegurl" || cleanType == "video/mp4") return false
    if (cleanType != null && cleanType in COMPATIBLE_LIVE_CONTENT_TYPES) return true
    return uriLower.endsWith(".ts") || uriLower.contains("/live/") || uriLower.contains(".ts?") || uriLower.contains("/play/")
}
