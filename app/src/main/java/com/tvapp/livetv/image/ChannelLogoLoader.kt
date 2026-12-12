package com.tvapp.livetv.image

import android.content.Context
import android.widget.ImageView
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.dispose
import coil.disk.DiskCache
import coil.load
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.CachePolicy
import coil.size.Precision
import com.tvapp.livetv.platform.DeviceCapabilities
import com.tvapp.livetv.platform.DeviceCapabilitiesSession
import com.tvapp.livetv.platform.DeviceResourcePolicy
import com.tvapp.livetv.platform.resourcePolicyFor
import com.tvapp.livetv.settings.LogoCachePreferencesStore
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object ChannelLogoLoader {
    private const val LOGO_MAX_WIDTH_PX = 128
    private const val LOGO_MAX_HEIGHT_PX = 96
    @Volatile private var holder: LoaderHolder? = null
    private var configuredPolicy: DeviceResourcePolicy? = null
    private val failedRequests = FailedLogoTracker()

    fun load(imageView: ImageView, data: Any?, fallbackRes: Int) {
        if (data == null || data is String && data.isBlank()) {
            imageView.dispose()
            imageView.tag = null
            imageView.setImageResource(fallbackRes)
            return
        }
        val requestKey = data.toString()
        if (failedRequests.isFailed(requestKey)) {
            imageView.dispose()
            imageView.tag = null
            imageView.setImageResource(fallbackRes)
            return
        }
        if (imageView.tag == requestKey) return
        imageView.tag = requestKey
        val current = loader(imageView.context)
        imageView.load(data, current.loader) {
            size(LOGO_MAX_WIDTH_PX, LOGO_MAX_HEIGHT_PX)
            precision(Precision.INEXACT)
            placeholder(fallbackRes)
            error(fallbackRes)
            fallback(fallbackRes)
            listener(
                onSuccess = { _, _ -> failedRequests.recordSuccess(requestKey) },
                onError = { _, _ ->
                    failedRequests.recordFailure(requestKey)
                    if (imageView.tag == requestKey) imageView.tag = null
                },
            )
            diskCachePolicy(if (current.diskEnabled) CachePolicy.ENABLED else CachePolicy.DISABLED)
        }
    }

    fun clearImage(imageView: ImageView) {
        imageView.dispose()
        imageView.setImageDrawable(null)
        imageView.tag = null
    }

    @Synchronized
    fun configure(context: Context, capabilities: DeviceCapabilities) {
        val policy = resourcePolicyFor(capabilities)
        if (configuredPolicy == policy) return
        configuredPolicy = policy
        invalidate()
        loader(context)
    }

    fun prefetch(context: Context, items: Sequence<Any?>) {
        val current = loader(context)
        items
            .filterNotNull()
            .filterNot { it is String && it.isBlank() }
            .distinctBy(Any::toString)
            .filterNot { failedRequests.isFailed(it.toString()) }
            .take(current.prefetchCount)
            .forEach { data ->
                val requestKey = data.toString()
                current.loader.enqueue(
                    ImageRequest.Builder(context.applicationContext)
                        .data(data)
                        .size(LOGO_MAX_WIDTH_PX, LOGO_MAX_HEIGHT_PX)
                        .precision(Precision.INEXACT)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .diskCachePolicy(
                            if (current.diskEnabled) CachePolicy.ENABLED else CachePolicy.DISABLED,
                        )
                        .listener(
                            onSuccess = { _, _ -> failedRequests.recordSuccess(requestKey) },
                            onError = { _, _ -> failedRequests.recordFailure(requestKey) },
                        )
                        .build(),
                )
            }
    }

    fun trimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            holder?.loader?.memoryCache?.clear()
            failedRequests.clear()
        }
    }

    @Synchronized
    fun invalidate() {
        holder?.loader?.shutdown()
        holder = null
        failedRequests.clear()
    }

    @OptIn(ExperimentalCoilApi::class)
    @Synchronized
    fun clear(context: Context) {
        loader(context).loader.memoryCache?.clear()
        loader(context).loader.diskCache?.clear()
        failedRequests.clear()
    }

    fun cacheSizeBytes(context: Context): Long = runCatching {
        logoCacheDirectory(context).walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }.getOrDefault(0L)

    private fun loader(context: Context): LoaderHolder {
        holder?.let { return it }
        return synchronized(this) {
            holder?.let { return@synchronized it }
            val appContext = context.applicationContext
            val preferences = LogoCachePreferencesStore(appContext).load()
            val policy = configuredPolicy ?: resourcePolicyFor(DeviceCapabilitiesSession.get(appContext))
                .also { configuredPolicy = it }
            val effectiveMaximumMegabytes = minOf(
                preferences.maximumMegabytes,
                policy.maximumLogoDiskMegabytes,
            )
            val loader = ImageLoader.Builder(appContext)
                .okHttpClient {
                    OkHttpClient.Builder()
                        .connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(4, TimeUnit.SECONDS)
                        .callTimeout(5, TimeUnit.SECONDS)
                        .build()
                }
                .memoryCache {
                    MemoryCache.Builder(appContext)
                        .maxSizePercent(policy.logoMemoryPercent)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(logoCacheDirectory(appContext))
                        .maxSizeBytes(effectiveMaximumMegabytes * 1_024L * 1_024L)
                        .build()
                }
                .build()
            LoaderHolder(
                loader,
                preferences.enabled,
                effectiveMaximumMegabytes,
                policy.logoMemoryPercent,
                policy.logoPrefetchCount,
            ).also { holder = it }
        }
    }

    private fun logoCacheDirectory(context: Context) = context.cacheDir.resolve("channel-logos")

    private data class LoaderHolder(
        val loader: ImageLoader,
        val diskEnabled: Boolean,
        val maximumMegabytes: Int,
        val memoryPercent: Double,
        val prefetchCount: Int,
    )
}
