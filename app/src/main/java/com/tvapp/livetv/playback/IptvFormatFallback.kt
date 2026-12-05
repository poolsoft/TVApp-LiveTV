package com.tvapp.livetv.playback

import androidx.media3.common.PlaybackException

enum class IptvFallbackTarget {
    NONE,
    PROGRESSIVE,
    HLS,
}

object IptvFormatFallback {
    private val NON_HLS_FILE_EXTENSIONS = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "mp3", "aac", "flac", "ogg", "wav",
    )

    fun allowed(errorCode: Int, path: String?, attempted: Boolean, hasDrm: Boolean): Boolean =
        !attempted && !hasDrm &&
            (errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) &&
            (path?.endsWith(".m3u8", true) == true || path?.endsWith(".m3u", true) == true)

    fun resolveFallback(
        errorCode: Int,
        path: String?,
        currentWasHls: Boolean,
        attempted: Boolean,
        hasDrm: Boolean,
    ): IptvFallbackTarget {
        if (attempted || hasDrm) return IptvFallbackTarget.NONE
        if (currentWasHls) {
            val isManifestOrContainerError =
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                    errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                    errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
            return if (isManifestOrContainerError && allowed(errorCode, path, false, false)) {
                IptvFallbackTarget.PROGRESSIVE
            } else if (
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
            ) {
                IptvFallbackTarget.PROGRESSIVE
            } else {
                IptvFallbackTarget.NONE
            }
        }
        val isContainerError =
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        if (!isContainerError) return IptvFallbackTarget.NONE
        val ext = path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return if (ext in NON_HLS_FILE_EXTENSIONS) IptvFallbackTarget.NONE else IptvFallbackTarget.HLS
    }
}
