package com.tvapp.livetv.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.*
import org.junit.Test

class IptvFormatFallbackTest {
    @Test fun malformedHlsCanRetryOnce() {
        val code = PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
        assertTrue(IptvFormatFallback.allowed(code, "/live/channel.M3U8", false, false))
        assertFalse(IptvFormatFallback.allowed(code, "/live/channel.m3u8", true, false))
    }
    @Test fun networkCodecDrmAndUnrelatedUrlsDoNotFallback() {
        assertFalse(IptvFormatFallback.allowed(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "/a.m3u8", false, false))
        assertFalse(IptvFormatFallback.allowed(PlaybackException.ERROR_CODE_DECODING_FAILED, "/a.m3u8", false, false))
        assertFalse(IptvFormatFallback.allowed(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, "/a.m3u8", false, true))
        assertFalse(IptvFormatFallback.allowed(PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED, "/live.php", false, false))
    }

    @Test fun resolveFallback_supportsBidirectionalHlsAndProgressive() {
        assertEquals(
            IptvFallbackTarget.PROGRESSIVE,
            IptvFormatFallback.resolveFallback(
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                "/live/channel.m3u8",
                currentWasHls = true,
                attempted = false,
                hasDrm = false,
            ),
        )
        assertEquals(
            IptvFallbackTarget.HLS,
            IptvFormatFallback.resolveFallback(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                "/live/user/pass/12345",
                currentWasHls = false,
                attempted = false,
                hasDrm = false,
            ),
        )
        assertEquals(
            IptvFallbackTarget.HLS,
            IptvFormatFallback.resolveFallback(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                "/stream.php",
                currentWasHls = false,
                attempted = false,
                hasDrm = false,
            ),
        )
        assertEquals(
            IptvFallbackTarget.NONE,
            IptvFormatFallback.resolveFallback(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                "/movie.mp4",
                currentWasHls = false,
                attempted = false,
                hasDrm = false,
            ),
        )
        assertEquals(
            IptvFallbackTarget.NONE,
            IptvFormatFallback.resolveFallback(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                "/live/12345",
                currentWasHls = false,
                attempted = true,
                hasDrm = false,
            ),
        )
    }
}
