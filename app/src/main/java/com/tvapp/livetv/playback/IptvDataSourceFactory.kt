package com.tvapp.livetv.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.tvapp.livetv.BuildConfig
import com.tvapp.livetv.data.StalkerStreamUri
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
object IptvDataSourceFactory {
    fun create(
        userAgent: String?,
        referrer: String?,
        origin: String? = null,
        cookie: String? = null,
        streamUri: String? = null,
        liveEdge: Boolean = false,
        reconnectLive: Boolean = false,
        livePrefetchBytes: Int = 8 * 1024 * 1024,
        removeLiveOverlap: Boolean = false,
        diagnostics: (String) -> Unit = {},
    ): DataSource.Factory {
        // Live MPEG-TS streams can sit silent longer than VOD between reads
        // (pause filler, source hiccups), so they get a longer read timeout
        // instead of failing the open and waiting for watchdog recovery.
        val resolvedHeaders = StreamHeaderResolver.resolve(
            url = streamUri,
            existingReferrer = referrer,
            existingOrigin = origin,
        )
        val okHttp = OkHttpDataSource.Factory(if (liveEdge) LIVE_HTTP_CLIENT else HTTP_CLIENT)
            .setUserAgent(userAgent?.takeIf(String::isNotBlank) ?: DEFAULT_USER_AGENT)
        okHttp.setDefaultRequestProperties(buildMap {
            resolvedHeaders.referrer?.takeIf(String::isNotBlank)?.let { put("Referer", it) }
            resolvedHeaders.origin?.takeIf(String::isNotBlank)?.let { put("Origin", it) }
            cookie?.takeIf(String::isNotBlank)?.let { put("Cookie", it) }
        })
        val resolved = ResolvingDataSource.Factory(okHttp) { dataSpec ->
            val resolved = StalkerStreamUri.resolve(dataSpec.uri)
            if (resolved == null) dataSpec else dataSpec.withUri(Uri.parse(resolved))
        }
        if (!liveEdge || !reconnectLive) return resolved
        val reconnecting = ReconnectingHttpDataSource.factory(resolved, diagnostics, removeLiveOverlap)
        return DataSource.Factory { BufferedLiveDataSource(reconnecting, livePrefetchBytes, diagnostics) }
    }

    fun createExtractors(): ExtractorsFactory = DefaultExtractorsFactory()
        .setConstantBitrateSeekingEnabled(true)
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
        )
        .setTsExtractorTimestampSearchBytes(TS_TIMESTAMP_SEARCH_BYTES)
        .setAdtsExtractorFlags(androidx.media3.extractor.ts.AdtsExtractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING)
        .setMp3ExtractorFlags(
            androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING or
                androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING,
        )
        .setFragmentedMp4ExtractorFlags(
            androidx.media3.extractor.mp4.FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_TFDT_BOX or
                androidx.media3.extractor.mp4.FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS,
        )

    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val LIVE_CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 20_000
    // Canli yayinda soket sessizce donarsa tampon tamamen sifirlanmadan (10 sn icinde)
    // yeniden baglanti tetiklensin; normal ag dalgalanmalarinda yanlis kopma uretmez.
    private const val LIVE_READ_TIMEOUT_MS = 10_000
    private const val TS_PACKET_SIZE = 188
    private const val TS_TIMESTAMP_SEARCH_BYTES = 1_500 * TS_PACKET_SIZE
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 11; Android TV) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    private val trustAllCerts = arrayOf<javax.net.ssl.TrustManager>(
        object : javax.net.ssl.X509TrustManager {
            override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
            override fun checkClientTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
            override fun checkServerTrusted(certs: Array<java.security.cert.X509Certificate>, authType: String) {}
        }
    )

    private val trustAllSslSocketFactory: javax.net.ssl.SSLSocketFactory by lazy {
        val sslContext = javax.net.ssl.SSLContext.getInstance("TLS")
        sslContext.init(null, trustAllCerts, java.security.SecureRandom())
        sslContext.socketFactory
    }

    // Ortak ConnectionPool ve Dispatcher paylasimi: HLS segmentlerinde Keep-Alive
    // yeniden kullanimi saglar ve ikinci bir thread havuzu/bellek yukunu onler.
    // Play (paid) varyantinda standart sistem TLS dogrulamasi kullanilir.
    private val BASE_HTTP_CLIENT = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .apply {
            if (!BuildConfig.STORE_BILLING_ENABLED) {
                sslSocketFactory(trustAllSslSocketFactory, trustAllCerts[0] as javax.net.ssl.X509TrustManager)
                hostnameVerifier { _, _ -> true }
            }
        }
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val HTTP_CLIENT = BASE_HTTP_CLIENT
    private val LIVE_HTTP_CLIENT = BASE_HTTP_CLIENT.newBuilder()
        .connectTimeout(LIVE_CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(LIVE_READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
        .build()

    fun createProbeClient(timeoutMs: Long = 4_500L): OkHttpClient = BASE_HTTP_CLIENT.newBuilder()
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .build()
}
