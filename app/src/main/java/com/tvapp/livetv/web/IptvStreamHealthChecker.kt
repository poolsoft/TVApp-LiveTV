package com.tvapp.livetv.web

import android.net.Uri
import com.tvapp.livetv.data.StalkerStreamUri
import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.playback.IptvDataSourceFactory
import com.tvapp.livetv.playback.StreamHeaderResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class StreamHealthStatus(val wireValue: String) {
    WORKING("working"),
    BROKEN("broken"),
    TIMEOUT("timeout"),
}

data class StreamHealthResult(
    val sourceKey: String,
    val status: StreamHealthStatus,
    val httpCode: Int?,
    val detail: String,
    val checkedAt: Long,
)

data class StreamHealthSnapshot(
    val running: Boolean,
    val total: Int,
    val checked: Int,
    val working: Int,
    val broken: Int,
)

internal fun classifyHttpProbeStatus(httpCode: Int): StreamHealthStatus =
    if (httpCode in 200..299) StreamHealthStatus.WORKING else StreamHealthStatus.BROKEN

internal class IptvStreamHealthChecker {
    private val probeClient = IptvDataSourceFactory.createProbeClient()
    private val results = ConcurrentHashMap<String, StreamHealthResult>()
    private val runningFlag = AtomicBoolean(false)
    private val totalCount = AtomicInteger(0)
    private val checkedCount = AtomicInteger(0)
    private val workingCount = AtomicInteger(0)
    private val brokenCount = AtomicInteger(0)
    private var checkJob: Job? = null

    fun resultFor(sourceKey: String): StreamHealthResult? = results[sourceKey]

    fun snapshot(): StreamHealthSnapshot = StreamHealthSnapshot(
        running = runningFlag.get(),
        total = totalCount.get(),
        checked = checkedCount.get(),
        working = workingCount.get(),
        broken = brokenCount.get(),
    )

    fun resultsForKeys(keys: Collection<String>): Map<String, StreamHealthResult> =
        if (keys.isEmpty()) results.toMap() else buildMap {
            keys.forEach { key -> results[key]?.let { put(key, it) } }
        }

    fun startCheck(
        keys: List<String>,
        scope: CoroutineScope,
        lookup: suspend (String) -> LiveChannel?,
    ) {
        stopCheck()
        val distinctKeys = keys.distinct()
        if (distinctKeys.isEmpty()) return
        totalCount.set(distinctKeys.size)
        checkedCount.set(0)
        workingCount.set(0)
        brokenCount.set(0)
        runningFlag.set(true)

        checkJob = scope.launch(Dispatchers.IO) {
            try {
                val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
                coroutineScope {
                    distinctKeys.map { key ->
                        async {
                            semaphore.withPermit {
                                val channel = lookup(key)
                                val outcome = if (channel == null) {
                                    StreamHealthResult(
                                        sourceKey = key,
                                        status = StreamHealthStatus.BROKEN,
                                        httpCode = null,
                                        detail = "Missing channel",
                                        checkedAt = System.currentTimeMillis(),
                                    )
                                } else {
                                    probeStream(channel)
                                }
                                results[key] = outcome
                                checkedCount.incrementAndGet()
                                if (outcome.status == StreamHealthStatus.WORKING) {
                                    workingCount.incrementAndGet()
                                } else {
                                    brokenCount.incrementAndGet()
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                runningFlag.set(false)
            }
        }
    }

    fun stopCheck() {
        checkJob?.cancel()
        checkJob = null
        runningFlag.set(false)
    }

    private suspend fun probeStream(channel: LiveChannel): StreamHealthResult = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val rawUri = channel.uri
        val resolvedUri = if (rawUri.startsWith("stalker://", ignoreCase = true)) {
            runCatching { StalkerStreamUri.resolve(Uri.parse(rawUri)) }.getOrNull()
        } else {
            rawUri
        }
        if (resolvedUri.isNullOrBlank()) {
            return@withContext StreamHealthResult(
                sourceKey = channel.sourceKey,
                status = StreamHealthStatus.BROKEN,
                httpCode = null,
                detail = "Unresolved URI",
                checkedAt = now,
            )
        }
        val scheme = runCatching { Uri.parse(resolvedUri).scheme?.lowercase() }.getOrNull()
        if (scheme != "http" && scheme != "https") {
            return@withContext StreamHealthResult(
                sourceKey = channel.sourceKey,
                status = StreamHealthStatus.BROKEN,
                httpCode = null,
                detail = "Unsupported scheme",
                checkedAt = now,
            )
        }

        val headers = StreamHeaderResolver.resolve(
            url = resolvedUri,
            existingReferrer = channel.referrer,
            existingOrigin = channel.origin,
        )

        fun buildRequest(method: String, rangeHeader: String? = null): Request {
            val builder = Request.Builder().url(resolvedUri)
            builder.header("User-Agent", channel.userAgent?.takeIf(String::isNotBlank) ?: DEFAULT_USER_AGENT)
            headers.referrer?.takeIf(String::isNotBlank)?.let { builder.header("Referer", it) }
            headers.origin?.takeIf(String::isNotBlank)?.let { builder.header("Origin", it) }
            channel.cookie?.takeIf(String::isNotBlank)?.let { builder.header("Cookie", it) }
            if (rangeHeader != null) builder.header("Range", rangeHeader)
            return if (method == "HEAD") builder.head().build() else builder.get().build()
        }

        return@withContext try {
            val headResponse = probeClient.newCall(buildRequest("HEAD")).execute()
            val headCode = headResponse.code
            headResponse.close()

            if (headCode in 200..299) {
                StreamHealthResult(channel.sourceKey, StreamHealthStatus.WORKING, headCode, "HTTP $headCode", now)
            } else if (headCode in listOf(400, 403, 405, 501)) {
                val getResponse = probeClient.newCall(buildRequest("GET", "bytes=0-1023")).execute()
                val getCode = getResponse.code
                runCatching { getResponse.body?.byteStream()?.read() }
                getResponse.close()
                val status = classifyHttpProbeStatus(getCode)
                StreamHealthResult(channel.sourceKey, status, getCode, "HTTP $getCode", now)
            } else {
                StreamHealthResult(channel.sourceKey, StreamHealthStatus.BROKEN, headCode, "HTTP $headCode", now)
            }
        } catch (_: SocketTimeoutException) {
            StreamHealthResult(channel.sourceKey, StreamHealthStatus.TIMEOUT, null, "Timeout", now)
        } catch (_: InterruptedIOException) {
            StreamHealthResult(channel.sourceKey, StreamHealthStatus.TIMEOUT, null, "Timeout", now)
        } catch (error: IOException) {
            StreamHealthResult(
                channel.sourceKey,
                StreamHealthStatus.BROKEN,
                null,
                error.javaClass.simpleName,
                now,
            )
        } catch (error: Exception) {
            StreamHealthResult(
                channel.sourceKey,
                StreamHealthStatus.BROKEN,
                null,
                error.javaClass.simpleName,
                now,
            )
        }
    }

    private companion object {
        const val MAX_CONCURRENT_PROBES = 4
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    }
}
