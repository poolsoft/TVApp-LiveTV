package com.tvapp.livetv.playback

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Test

class IptvErrorClassifierTest {

    @Test
    fun classify_identifiesHttpCodesAndContentTypes() {
        val d404 = IptvErrorClassifier.classify(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpCode = 404,
            contentType = null,
            errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
            fallbackClassName = null,
        )
        assertEquals(IptvErrorKind.HTTP_NOT_FOUND, d404.kind)
        assertEquals("HTTP 404", d404.technicalCode)

        val d410 = IptvErrorClassifier.classify(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpCode = 410,
            contentType = null,
            errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
            fallbackClassName = null,
        )
        assertEquals(IptvErrorKind.HTTP_NOT_FOUND, d410.kind)

        val d403 = IptvErrorClassifier.classify(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpCode = 403,
            contentType = null,
            errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
            fallbackClassName = null,
        )
        assertEquals(IptvErrorKind.HTTP_FORBIDDEN, d403.kind)

        val d502 = IptvErrorClassifier.classify(
            errorCode = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            httpCode = 502,
            contentType = null,
            errorCodeName = "ERROR_CODE_IO_BAD_HTTP_STATUS",
            fallbackClassName = null,
        )
        assertEquals(IptvErrorKind.HTTP_SERVER, d502.kind)

        val dHtml = IptvErrorClassifier.classify(
            errorCode = PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            httpCode = null,
            contentType = "text/html",
            errorCodeName = "ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE",
            fallbackClassName = null,
        )
        assertEquals(IptvErrorKind.INVALID_CONTENT_TYPE, dHtml.kind)
    }

    @Test
    fun classify_identifiesCleartextNetworkTimeoutDecoderAndFormat() {
        assertEquals(
            IptvErrorKind.CLEARTEXT_BLOCKED,
            IptvErrorClassifier.classify(
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
                null,
                null,
                "ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED",
                null,
            ).kind,
        )
        assertEquals(
            IptvErrorKind.NETWORK_FAILED,
            IptvErrorClassifier.classify(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                null,
                null,
                "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
                null,
            ).kind,
        )
        assertEquals(
            IptvErrorKind.TIMEOUT,
            IptvErrorClassifier.classify(
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                null,
                null,
                "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
                null,
            ).kind,
        )
        assertEquals(
            IptvErrorKind.DECODER_UNSUPPORTED,
            IptvErrorClassifier.classify(
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                null,
                null,
                "ERROR_CODE_DECODING_FAILED",
                null,
            ).kind,
        )
        assertEquals(
            IptvErrorKind.FORMAT_UNSUPPORTED,
            IptvErrorClassifier.classify(
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                null,
                null,
                "ERROR_CODE_PARSING_CONTAINER_MALFORMED",
                null,
            ).kind,
        )
    }

    @Test
    fun diagnose_handlesNullSafely() {
        assertEquals(IptvErrorKind.UNKNOWN, IptvErrorClassifier.diagnose(null).kind)
    }
}
