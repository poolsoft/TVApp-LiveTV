package com.tvapp.livetv.web

import android.content.Context
import com.tvapp.livetv.data.local.IptvChannelHealthEntity
import com.tvapp.livetv.data.local.TVAppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * IPTV kanallarinin calisirlik durumunu hem bellek ici onbellekte tutar
 * hem de Room veritabanina kalici olarak kaydeder.
 */
object IptvChannelHealthStore {
    private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cache = ConcurrentHashMap<String, StreamHealthResult>()
    private val listeners = CopyOnWriteArrayList<(StreamHealthResult) -> Unit>()
    @Volatile private var loaded = false

    suspend fun ensureLoaded(context: Context) {
        if (loaded) return
        val entities = withContext(Dispatchers.IO) {
            runCatching {
                TVAppDatabase.getInstance(context).iptvChannelHealthDao().getAll()
            }.getOrDefault(emptyList())
        }
        entities.forEach { entity ->
            val status = statusFromCode(entity.status) ?: return@forEach
            cache.putIfAbsent(
                entity.sourceKey,
                StreamHealthResult(
                    sourceKey = entity.sourceKey,
                    status = status,
                    httpCode = null,
                    detail = entity.detail,
                    checkedAt = entity.checkedAt,
                ),
            )
        }
        loaded = true
    }

    fun get(sourceKey: String): StreamHealthResult? = cache[sourceKey]

    fun snapshotMap(): Map<String, StreamHealthStatus> = buildMap(cache.size) {
        cache.forEach { (key, result) -> put(key, result.status) }
    }

    fun allBrokenKeys(): Set<String> = cache.entries
        .filter {
            it.value.status == StreamHealthStatus.BROKEN ||
                it.value.status == StreamHealthStatus.TIMEOUT
        }
        .mapTo(HashSet()) { it.key }

    fun brokenKeysFor(keys: Collection<String>): List<String> = keys.filter { key ->
        val status = cache[key]?.status
        status == StreamHealthStatus.BROKEN || status == StreamHealthStatus.TIMEOUT
    }

    fun resultsForKeys(keys: Collection<String>): Map<String, StreamHealthResult> =
        if (keys.isEmpty()) cache.toMap() else buildMap {
            keys.forEach { key -> cache[key]?.let { put(key, it) } }
        }

    fun record(context: Context?, result: StreamHealthResult) {
        cache[result.sourceKey] = result
        listeners.forEach { it(result) }
        val appContext = context?.applicationContext ?: return
        storeScope.launch {
            runCatching {
                TVAppDatabase.getInstance(appContext).iptvChannelHealthDao().upsert(
                    IptvChannelHealthEntity(
                        sourceKey = result.sourceKey,
                        status = statusToCode(result.status),
                        detail = result.detail,
                        checkedAt = result.checkedAt,
                    ),
                )
            }
        }
    }

    fun recordPlaybackOutcome(
        context: Context,
        sourceKey: String,
        working: Boolean,
        detail: String = "",
    ) {
        val status = if (working) StreamHealthStatus.WORKING else StreamHealthStatus.BROKEN
        val previous = cache[sourceKey]
        if (previous?.status == status && (detail.isEmpty() || previous.detail == detail)) return
        record(
            context,
            StreamHealthResult(
                sourceKey = sourceKey,
                status = status,
                httpCode = null,
                detail = detail.ifBlank { if (working) "OK" else "Error" },
                checkedAt = System.currentTimeMillis(),
            ),
        )
    }

    fun removeKeys(context: Context, keys: List<String>) {
        if (keys.isEmpty()) return
        keys.forEach { cache.remove(it) }
        val appContext = context.applicationContext
        storeScope.launch {
            keys.distinct().chunked(500).forEach { chunk ->
                runCatching {
                    TVAppDatabase.getInstance(appContext).iptvChannelHealthDao().deleteByKeys(chunk)
                }
            }
        }
    }

    fun addListener(listener: (StreamHealthResult) -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: (StreamHealthResult) -> Unit) {
        listeners.remove(listener)
    }

    private fun statusToCode(status: StreamHealthStatus): Int = when (status) {
        StreamHealthStatus.WORKING -> IptvChannelHealthEntity.STATUS_WORKING
        StreamHealthStatus.BROKEN -> IptvChannelHealthEntity.STATUS_BROKEN
        StreamHealthStatus.TIMEOUT -> IptvChannelHealthEntity.STATUS_TIMEOUT
    }

    private fun statusFromCode(code: Int): StreamHealthStatus? = when (code) {
        IptvChannelHealthEntity.STATUS_WORKING -> StreamHealthStatus.WORKING
        IptvChannelHealthEntity.STATUS_BROKEN -> StreamHealthStatus.BROKEN
        IptvChannelHealthEntity.STATUS_TIMEOUT -> StreamHealthStatus.TIMEOUT
        else -> null
    }
}
