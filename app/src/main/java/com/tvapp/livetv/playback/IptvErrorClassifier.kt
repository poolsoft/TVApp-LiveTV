package com.tvapp.livetv.playback

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource

enum class IptvErrorKind {
    HTTP_NOT_FOUND,
    HTTP_FORBIDDEN,
    HTTP_SERVER,
    HTTP_OTHER,
    INVALID_CONTENT_TYPE,
    CLEARTEXT_BLOCKED,
    NETWORK_FAILED,
    TIMEOUT,
    DECODER_UNSUPPORTED,
    FORMAT_UNSUPPORTED,
    UNKNOWN,
}

data class IptvErrorDiagnosis(
    val kind: IptvErrorKind,
    val httpCode: Int? = null,
    val contentType: String? = null,
    val technicalCode: String? = null,
)

object IptvErrorClassifier {
    fun diagnose(error: Throwable?): IptvErrorDiagnosis {
        if (error == null) return IptvErrorDiagnosis(IptvErrorKind.UNKNOWN)

        var httpCode: Int? = null
        var contentType: String? = null
        var cursor: Throwable? = error
        while (cursor != null) {
            if (httpCode == null && cursor is HttpDataSource.InvalidResponseCodeException) {
                httpCode = cursor.responseCode
            }
            if (contentType == null && cursor is HttpDataSource.InvalidContentTypeException) {
                contentType = cursor.contentType
            }
            cursor = cursor.cause
        }

        val playbackError = error as? PlaybackException
        return classify(
            errorCode = playbackError?.errorCode,
            httpCode = httpCode,
            contentType = contentType,
            errorCodeName = playbackError?.errorCodeName,
            fallbackClassName = error.javaClass.simpleName,
        )
    }

    internal fun classify(
        errorCode: Int?,
        httpCode: Int?,
        contentType: String?,
        errorCodeName: String?,
        fallbackClassName: String?,
    ): IptvErrorDiagnosis {
        val technicalCode = when {
            httpCode != null -> "HTTP $httpCode"
            !errorCodeName.isNullOrBlank() -> errorCodeName.removePrefix("ERROR_CODE_")
            else -> fallbackClassName?.takeIf { it.isNotBlank() }
        }

        val kind = when {
            httpCode == 404 || httpCode == 410 || httpCode == 451 ||
                errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                IptvErrorKind.HTTP_NOT_FOUND
            httpCode == 401 || httpCode == 403 ->
                IptvErrorKind.HTTP_FORBIDDEN
            httpCode != null && httpCode >= 500 ->
                IptvErrorKind.HTTP_SERVER
            httpCode != null ->
                IptvErrorKind.HTTP_OTHER
            contentType != null ||
                errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE ->
                IptvErrorKind.INVALID_CONTENT_TYPE
            errorCode == PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                IptvErrorKind.CLEARTEXT_BLOCKED
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                IptvErrorKind.NETWORK_FAILED
            errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                IptvErrorKind.TIMEOUT
            errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                IptvErrorKind.DECODER_UNSUPPORTED
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                IptvErrorKind.FORMAT_UNSUPPORTED
            else -> IptvErrorKind.UNKNOWN
        }

        return IptvErrorDiagnosis(
            kind = kind,
            httpCode = httpCode,
            contentType = contentType,
            technicalCode = technicalCode,
        )
    }
}
