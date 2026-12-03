package com.tvapp.livetv.data

import android.content.Context
import com.tvapp.livetv.BuildConfig
import android.net.Uri
import android.os.SystemClock
import androidx.room.withTransaction
import com.tvapp.livetv.data.local.IptvChannelEntity
import com.tvapp.livetv.data.local.IptvChannelListProjection
import com.tvapp.livetv.data.local.IptvChannelStagingEntity
import com.tvapp.livetv.data.local.IptvSourceEntity
import com.tvapp.livetv.data.local.TVAppDatabase
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.tifinput.IptvInputSyncScheduler
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class IptvSourceSummary(
    val source: IptvSourceEntity,
    val channelCount: Int,
    val selectedChannelCount: Int,
    val vodCount: Int = 0,
)

data class IptvImportResult(
    val sourceId: Long,
    val sourceName: String,
    val channelCount: Int,
)

enum class IptvImportStage { CONNECTING, READING, SAVING, FINISHING }

data class IptvImportProgress(
    val stage: IptvImportStage,
    val processedChannels: Int = 0,
)

data class IptvStatistics(
    val sourceCount: Int,
    val channelCount: Int,
    val selectedChannelCount: Int,
)

enum class IptvPageDirection { FIRST, NEXT, PREVIOUS, LAST, AT_INDEX }

data class IptvPageAnchor(val originalIndex: Int, val sourceKey: String)

data class IptvLibraryPage(
    val channels: List<LiveChannel>,
    val firstAnchor: IptvPageAnchor?,
    val lastAnchor: IptvPageAnchor?,
)

class IptvRepository(context: Context) {
    private val appContext = context.applicationContext
    private val database = TVAppDatabase.getInstance(appContext)
    private val dao = database.iptvDao()
    private val channelDao = database.channelDao()
    private val debugLog = CrashReportStore(appContext)
    private val xmlTvRepository by lazy { XmlTvRepository(appContext) }

    suspend fun sources(): List<IptvSourceSummary> {
        val vodDao = database.vodDao()
        val allSources = dao.getSources()
        val vodCounts = runCatching {
            vodDao.countTitlesGroupedBySourceId().associate { it.sourceId to it.count }
        }.getOrDefault(emptyMap())
        return allSources.map { source ->
            val vCount = vodCounts[source.id] ?: 0
            IptvSourceSummary(
                source,
                dao.channelCount(source.id),
                dao.selectedChannelCount(source.id),
                vCount,
            )
        }
    }

    suspend fun sourceNames(): Map<String, String> =
        dao.getSources().associate { "iptv:${it.id}" to it.name }

    suspend fun statistics(): IptvStatistics {
        val sources = sources()
        return IptvStatistics(
            sourceCount = sources.size,
            channelCount = sources.sumOf(IptvSourceSummary::channelCount),
            selectedChannelCount = sources.sumOf(IptvSourceSummary::selectedChannelCount),
        )
    }

    suspend fun rename(source: IptvSourceEntity, name: String) {
        val normalized = name.trim()
        require(normalized.isNotBlank()) { "Liste adi bos olamaz." }
        dao.renameSource(source.id, normalized)
        notifySharedChannelsChanged()
    }

    suspend fun saveSourcePlaybackOptions(sourceId: Long, options: com.tvapp.livetv.settings.IptvSourcePlaybackOptions) {
        require(options.liveBufferSeconds == null || options.liveBufferSeconds in com.tvapp.livetv.settings.IptvPlaybackPreferences.BUFFER_OPTIONS)
        require(options.vodBufferSeconds == null || options.vodBufferSeconds in com.tvapp.livetv.settings.IptvPlaybackPreferences.BUFFER_OPTIONS)
        require(options.maximumVideoHeight == null || options.maximumVideoHeight in com.tvapp.livetv.settings.IptvPlaybackPreferences.QUALITY_HEIGHT_OPTIONS)
        dao.updateSourcePlaybackOptions(sourceId, options.liveBufferSeconds, options.vodBufferSeconds,
            options.maximumVideoHeight, options.automaticRecovery, options.continuousLiveReconnect,
            options.reconnectLeadMillis())
    }

    suspend fun sourceCategories(sourceId: Long): List<String> =
        dao.getCategoriesForSource(sourceId)

    suspend fun xtreamAccount(sourceId: Long): XtreamAccountInfo {
        val source = requireNotNull(dao.getSource(sourceId))
        require(source.kind == KIND_XTREAM)
        val account = XtreamClient(requireNotNull(source.serverUrl), requireNotNull(source.username),
            requireNotNull(source.password)).accountInfo()
        dao.updateReportedMaximumConnections(sourceId, account.maximumConnections)
        return account
    }

    suspend fun saveSourceNetworkOptions(sourceId: Long, agent: String?, referrer: String?, origin: String?, maximum: Int?) {
        require(maximum == null || maximum > 0)
        fun header(value: String?): String? = value?.trim()?.takeIf(String::isNotBlank)?.also {
            require(it.none { character -> character == '\r' || character == '\n' })
        }
        dao.updateSourceNetworkOptions(sourceId, header(agent), header(referrer), header(origin), maximum)
        notifySharedChannelsChanged()
    }

    suspend fun setSourceEnabled(sourceId: Long, enabled: Boolean) {
        dao.setSourceEnabled(sourceId, enabled)
        notifySharedChannelsChanged()
    }

    suspend fun connectionLimitViolation(channels: List<LiveChannel>): Pair<String, Int>? {
        val counts = channels.filter { it.source == LiveChannel.Source.IPTV }
            .mapNotNull { it.inputId.removePrefix("iptv:").toLongOrNull() }.groupingBy { it }.eachCount()
        for ((id, count) in counts) {
            val source = dao.getSource(id) ?: continue
            val limit = source.connectionLimit() ?: continue
            if (count > limit) return source.name to limit
        }
        return null
    }

    suspend fun withSourceHeaders(channel: LiveChannel): LiveChannel {
        val id = channel.inputId.takeIf { it.startsWith("iptv:") }?.removePrefix("iptv:")?.toLongOrNull()
        val source = id?.let { dao.getSource(it) } ?: return channel
        return channel.copy(userAgent = channel.userAgent ?: source.defaultUserAgent,
            referrer = channel.referrer ?: source.defaultReferrer, origin = channel.origin ?: source.defaultOrigin)
    }

    suspend fun selectionPage(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        limit: Int,
        offset: Int,
    ): List<IptvChannelListProjection> = dao.getSelectionPage(
        sourceId,
        category,
        IptvFtsQuery.from(query),
        selectedOnly,
        limit,
        offset,
    )

    suspend fun selectionWindow(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        limit: Int,
        direction: IptvPageDirection,
        anchor: IptvPageAnchor? = null,
        targetIndex: Int = 0,
    ): List<IptvChannelListProjection> {
        val ftsQuery = IptvFtsQuery.from(query)
        return when (direction) {
            IptvPageDirection.FIRST -> dao.getSelectionPage(
                sourceId, category, ftsQuery, selectedOnly, limit, 0,
            )
            IptvPageDirection.NEXT -> requireNotNull(anchor).let {
                dao.getSelectionPageAfter(
                    sourceId, category, ftsQuery, selectedOnly,
                    it.originalIndex, it.sourceKey, limit,
                )
            }
            IptvPageDirection.PREVIOUS -> requireNotNull(anchor).let {
                dao.getSelectionPageBefore(
                    sourceId, category, ftsQuery, selectedOnly,
                    it.originalIndex, it.sourceKey, limit,
                ).asReversed()
            }
            IptvPageDirection.LAST -> dao.getSelectionLastPage(
                sourceId, category, ftsQuery, selectedOnly, limit,
            ).asReversed()
            IptvPageDirection.AT_INDEX -> dao.getSelectionPageAtOrAfter(
                sourceId, category, ftsQuery, selectedOnly, targetIndex, limit,
            )
        }
    }

    suspend fun selectionCount(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
    ): Int = dao.selectionCount(
        sourceId,
        category,
        IptvFtsQuery.from(query),
        selectedOnly,
    )

    suspend fun selectedChannelCount(sourceId: Long): Int = dao.selectedChannelCount(sourceId)

    suspend fun setFilteredChannelsSelected(
        sourceId: Long,
        category: String?,
        query: String,
        selected: Boolean,
    ): Int {
        val changed = dao.setFilteredChannelsSelected(
            sourceId,
            category,
            IptvFtsQuery.from(query),
            selected,
        )
        if (changed > 0) {
            notifySharedChannelsChanged()
            if (selected) xmlTvRepository.requestXtreamRefresh(force = true)
        }
        return changed
    }

    suspend fun isChannelSelected(sourceKey: String): Boolean =
        dao.getChannel(sourceKey)?.selected == true

    suspend fun setChannelSelected(sourceKey: String, selected: Boolean) {
        dao.setChannelSelected(sourceKey, selected)
        notifySharedChannelsChanged()
        if (selected) xmlTvRepository.requestXtreamRefresh(force = true)
    }

    suspend fun setChannelsSelected(sourceKeys: List<String>, selected: Boolean) {
        database.withTransaction {
            sourceKeys.chunked(SELECTION_UPDATE_CHUNK_SIZE).forEach { chunk ->
                if (chunk.isNotEmpty()) dao.setChannelsSelected(chunk, selected)
            }
        }
        if (sourceKeys.isNotEmpty()) {
            notifySharedChannelsChanged()
            if (selected) xmlTvRepository.requestXtreamRefresh(force = true)
        }
    }

    suspend fun deleteChannels(sourceKeys: List<String>): Int {
        if (sourceKeys.isEmpty()) return 0
        val deleted = database.withTransaction {
            sourceKeys.distinct().chunked(SELECTION_UPDATE_CHUNK_SIZE).sumOf { chunk ->
                dao.deleteChannelsByKeys(chunk)
            }
        }
        if (deleted > 0) notifySharedChannelsChanged()
        return deleted
    }

    /** Keyset-paged VOD/catalog window: `originalIndex >= fromIndex`. Prefer this
     *  over OFFSET paging — SQLite scans the index instead of skipping rows. */
    suspend fun libraryLiveChannelsPageFrom(
        sourceId: Long,
        category: String?,
        contentType: String,
        limit: Int,
        fromIndex: Int,
        query: String = "",
    ): IptvLibraryPage {
        val entities = dao.getLibraryPageFrom(
            sourceId, category, contentType, IptvFtsQuery.from(query), fromIndex, limit,
        )
        return IptvLibraryPage(
            channels = entities.map { it.toLiveChannel() },
            firstAnchor = entities.firstOrNull()?.pageAnchor(),
            lastAnchor = entities.lastOrNull()?.pageAnchor(),
        )
    }

    suspend fun libraryLiveChannelsWindow(
        sourceId: Long,
        category: String?,
        contentType: String,
        limit: Int,
        direction: IptvPageDirection,
        anchor: IptvPageAnchor? = null,
        targetIndex: Int = 0,
        query: String = "",
        initials: List<String>? = null,
    ): IptvLibraryPage {
        val ftsQuery = IptvFtsQuery.from(query)
        val entities = when (direction) {
            IptvPageDirection.FIRST -> dao.getLibraryPageFrom(
                sourceId, category, contentType, ftsQuery, 0, limit, initials.orEmpty(), initials != null,
            )
            IptvPageDirection.NEXT -> requireNotNull(anchor).let {
                dao.getLibraryPageAfter(
                    sourceId, category, contentType, ftsQuery,
                    it.originalIndex, it.sourceKey, limit, initials.orEmpty(), initials != null,
                )
            }
            IptvPageDirection.PREVIOUS -> requireNotNull(anchor).let {
                dao.getLibraryPageBefore(
                    sourceId, category, contentType, ftsQuery,
                    it.originalIndex, it.sourceKey, limit, initials.orEmpty(), initials != null,
                ).asReversed()
            }
            IptvPageDirection.LAST -> dao.getLibraryLastPage(
                sourceId, category, contentType, ftsQuery, limit, initials.orEmpty(), initials != null,
            ).asReversed()
            // Direct numeric jumps land at the first row at/after the requested
            // ordinal; originalIndex is sparse after category/FTS filtering, so
            // the jump is approximate by design (same as the previous OFFSET form).
            IptvPageDirection.AT_INDEX -> if (initials != null) dao.getAlphabetPageAtOrdinal(
                sourceId, category, contentType, ftsQuery, initials, limit, targetIndex,
            ) else dao.getLibraryPageAtOrAfter(
                sourceId, category, contentType, ftsQuery, targetIndex, limit,
            )
        }
        return IptvLibraryPage(
            channels = entities.map { it.toLiveChannel() },
            firstAnchor = entities.firstOrNull()?.pageAnchor(),
            lastAnchor = entities.lastOrNull()?.pageAnchor(),
        )
    }

    suspend fun libraryChannelCount(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String = "",
        initials: List<String>? = null,
    ): Int = dao.libraryCount(sourceId, category, contentType, IptvFtsQuery.from(query), initials.orEmpty(), initials != null)

    suspend fun libraryAlphabetInitials(sourceId: Long, category: String?, contentType: String, query: String) =
        dao.libraryInitials(sourceId, category, contentType, IptvFtsQuery.from(query))
            .groupBy { com.tvapp.livetv.ui.AlphabetJump.letter(it.initial) }
            .mapValues { (_, entries) -> entries.map { it.initial } }

    suspend fun channel(sourceKey: String): LiveChannel? = dao.getChannel(sourceKey)?.toLiveChannel()
        ?: database.vodDao().metadata(sourceKey)?.let(VodRepository::playbackChannel)

    suspend fun alternativeStreams(sourceKey: String): List<LiveChannel> {
        val current = dao.getChannel(sourceKey)
        val directAlternatives = current?.let { entity ->
            val sources = com.tvapp.livetv.model.IptvStreamSource.fromJson(entity.alternativeStreamsJson)
            sources.filter { it.url != entity.streamUrl }.mapIndexed { index, s ->
                entity.toLiveChannel().copy(
                    uri = s.url,
                    displayName = "${entity.displayName} (${s.label.ifBlank { "Alternatif ${index + 2}" }})",
                )
            }
        }.orEmpty()

        val dbAlternatives = dao.getAlternativeChannels(sourceKey)
            .filter { it.streamUrl != current?.streamUrl }
            .map { it.toLiveChannel() }

        return (directAlternatives + dbAlternatives).distinctBy(LiveChannel::uri)
    }

    suspend fun setSelectedChannels(sourceId: Long, sourceKeys: Set<String>) {
        database.withTransaction {
            dao.clearSelectedChannels(sourceId)
            sourceKeys.chunked(SELECTION_UPDATE_CHUNK_SIZE).forEach { chunk ->
                if (chunk.isNotEmpty()) dao.selectChannels(chunk)
            }
        }
        notifySharedChannelsChanged()
        if (sourceKeys.isNotEmpty()) xmlTvRepository.requestXtreamRefresh(force = true)
    }

    suspend fun channels(): List<LiveChannel> {
        val channels = dao.getEnabledChannels()
        val effective = if (BuildConfig.MOBILE_UI_ENABLED && channels.isEmpty()) {
            dao.getAllLiveChannels()
        } else {
            channels
        }
        return effective.map { it.toLiveChannel() }
    }

    /** Returns favorited IPTV channels that are not in the main list (selected=0).
     * Used to make favorited-but-unselected channels appear in the favorites filter. */
    suspend fun favoriteChannelsNotInMainList(): List<LiveChannel> {
        val favoritedSourceKeys = channelDao.getFavoriteSourceKeys()
        if (favoritedSourceKeys.isEmpty()) return emptyList()
        val entities = dao.getChannelsForKeys(favoritedSourceKeys)
            .filter { it.selected == false && it.contentType == "LIVE" }
        return entities.map { it.toLiveChannel().copy(inMainList = false) }
    }

    private fun IptvChannelEntity.toLiveChannel() =
        LiveChannel(
            id = stableLongId(sourceKey),
            sourceKey = sourceKey,
            inputId = "iptv:$sourceId",
            displayNumber = (originalIndex + 1).toString(),
            displayName = displayName,
            uri = streamUrl,
            source = LiveChannel.Source.IPTV,
            logoUrl = logoUrl,
            groupTitle = groupTitle,
            epgId = tvgId?.takeIf(String::isNotBlank)
                ?: tvgName?.takeIf(String::isNotBlank),
            userAgent = userAgent,
            referrer = referrer,
            origin = origin,
            subtitleUrl = subtitleUrl,
            iptvContentType = contentType,
            catchUpMode = catchUpMode,
            catchUpSource = catchUpSource,
            catchUpDays = catchUpDays,
            inMainList = selected,
            alternativeSources = com.tvapp.livetv.model.IptvStreamSource.fromJson(alternativeStreamsJson),
        )

    suspend fun catchUpChannel(
        sourceKey: String,
        startTimeMillis: Long,
        endTimeMillis: Long,
    ): LiveChannel? {
        val entity = dao.getChannel(sourceKey) ?: return null
        if (entity.catchUpDays <= 0 || startTimeMillis >= System.currentTimeMillis()) return null
        val oldestAllowed = System.currentTimeMillis() - entity.catchUpDays * DAY_MILLIS
        if (endTimeMillis < oldestAllowed) return null
        val source = dao.getSource(entity.sourceId) ?: return null
        val archiveUrl = when {
            source.kind == KIND_XTREAM && entity.catchUpMode == "xtream" -> {
                val streamId = XtreamClient.streamIdFromHttpUrl(entity.streamUrl) ?: return null
                val baseUrl = source.serverUrl?.let(XtreamClient::normalizeBaseUrl) ?: return null
                val username = source.username?.takeIf(String::isNotBlank) ?: return null
                val password = source.password?.takeIf(String::isNotBlank) ?: return null
                val durationMinutes = ((endTimeMillis - startTimeMillis + 59_999L) / 60_000L)
                    .coerceAtLeast(1L)
                val start = SimpleDateFormat("yyyy-MM-dd:HH-mm", Locale.US).format(Date(startTimeMillis))
                "$baseUrl/timeshift/${encodePath(username)}/${encodePath(password)}/" +
                    "$durationMinutes/$start/$streamId.ts"
            }
            !entity.catchUpSource.isNullOrBlank() -> CatchUpUrlResolver.resolve(
                entity.catchUpSource,
                entity,
                startTimeMillis,
                endTimeMillis,
            )
            else -> null
        } ?: return null
        return entity.toLiveChannel().copy(uri = archiveUrl, iptvContentType = "CATCHUP")
    }

    private fun IptvChannelListProjection.toLiveChannel() =
        LiveChannel(
            id = stableLongId(sourceKey),
            sourceKey = sourceKey,
            inputId = "iptv:$sourceId",
            displayNumber = (originalIndex + 1).toString(),
            displayName = displayName,
            uri = "",
            source = LiveChannel.Source.IPTV,
            logoUrl = logoUrl,
            groupTitle = groupTitle,
            epgId = tvgId?.takeIf(String::isNotBlank)
                ?: tvgName?.takeIf(String::isNotBlank),
            iptvContentType = contentType,
            inMainList = selected,
        )

    private fun IptvChannelEntity.pageAnchor() = IptvPageAnchor(originalIndex, sourceKey)

    private fun IptvChannelListProjection.pageAnchor() = IptvPageAnchor(originalIndex, sourceKey)

    suspend fun importUrl(
        location: String,
        nameOverride: String? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
        username: String? = null,
    ): IptvImportResult {
        if (location.trim().endsWith(".json", ignoreCase = true)) {
            val name = nameOverride?.trim()?.takeIf(String::isNotBlank) ?: "JSON VOD"
            return importJsonVodUrl(location, name, username, onProgress)
        }
        return importUrlInternal(location, nameOverride, null, onProgress, username)
    }

    suspend fun importJsonVodUrl(
        location: String,
        name: String,
        username: String? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult {
        val normalized = location.trim()
        require(normalized.startsWith("http://") || normalized.startsWith("https://"))
        onProgress(IptvImportProgress(IptvImportStage.CONNECTING))
        val opened = openPlaylistConnection(normalized)
        val jsonText = try {
            opened.connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            opened.connection.disconnect()
        }
        val conflicting = dao.getSourceByLocation(normalized)
        val now = System.currentTimeMillis()
        val sourceId = conflicting?.id ?: dao.insertSource(
            IptvSourceEntity(
                name = name,
                location = normalized,
                kind = KIND_JSON_VOD,
                username = username,
                enabled = true,
                lastUpdatedAt = now,
            ),
        )
        dao.updateSource(
            (conflicting ?: dao.getSource(sourceId)!!).copy(
                name = name,
                location = normalized,
                kind = KIND_JSON_VOD,
                username = username ?: conflicting?.username,
                enabled = true,
                lastUpdatedAt = now,
            ),
        )
        onProgress(IptvImportProgress(IptvImportStage.SAVING))
        val count = JsonVodImporter.importJsonVod(sourceId, jsonText, database) { current, _ ->
            onProgress(IptvImportProgress(IptvImportStage.SAVING, current))
        }
        notifySharedChannelsChanged()
        return IptvImportResult(sourceId, name, count)
    }

    suspend fun registerJsonVodSource(location: String, name: String, username: String? = null): Long {
        val normalized = location.trim()
        val conflicting = dao.getSourceByLocation(normalized)
        val now = System.currentTimeMillis()
        val sourceId = conflicting?.id ?: dao.insertSource(
            IptvSourceEntity(
                name = name,
                location = normalized,
                kind = KIND_JSON_VOD,
                username = username,
                enabled = true,
                lastUpdatedAt = now,
            ),
        )
        if (conflicting != null) {
            dao.updateSource(
                conflicting.copy(
                    name = name,
                    location = normalized,
                    kind = KIND_JSON_VOD,
                    username = username ?: conflicting.username,
                    enabled = true,
                    lastUpdatedAt = now,
                ),
            )
        }
        notifySharedChannelsChanged()
        return sourceId
    }

    suspend fun updateUrl(
        source: IptvSourceEntity,
        location: String,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult {
        require(source.kind == KIND_URL) { "Yalniz URL kaynaklari duzenlenebilir." }
        if (location.trim().endsWith(".json", ignoreCase = true)) {
            return importJsonVodUrl(location, source.name, source.username, onProgress)
        }
        return importUrlInternal(location, source.name, source, onProgress, source.username)
    }

    private suspend fun importUrlInternal(
        location: String,
        nameOverride: String?,
        replacementSource: IptvSourceEntity?,
        onProgress: (IptvImportProgress) -> Unit,
        username: String? = null,
    ): IptvImportResult {
        val normalized = location.trim()
        require(normalized.startsWith("http://") || normalized.startsWith("https://"))
        val conflicting = dao.getSourceByLocation(normalized)
        require(conflicting == null || conflicting.id == replacementSource?.id) {
            "Bu adres zaten baska bir IPTV listesinde kayitli."
        }
        onProgress(IptvImportProgress(IptvImportStage.CONNECTING))
        val requestStartedAt = SystemClock.elapsedRealtime()
        val opened = openPlaylistConnection(normalized)
        val responseReadyAt = SystemClock.elapsedRealtime()
        val connection = opened.connection
        try {
            check(connection.responseCode in 200..299) {
                "HTTP ${connection.responseCode} ${connection.responseMessage}"
            }
            val compressed = connection.contentEncoding.equals("gzip", ignoreCase = true) ||
                opened.finalUrl.path.endsWith(".gz", ignoreCase = true)
            val input = if (compressed) GZIPInputStream(connection.inputStream) else connection.inputStream
            val derivedName = Uri.parse(opened.finalUrl.toString()).lastPathSegment
                ?.substringBeforeLast('.')
                ?.takeIf(String::isNotBlank)
                ?: Uri.parse(normalized).host
                ?: "IPTV"
            val name = nameOverride?.trim()?.takeIf(String::isNotBlank) ?: derivedName
            val imported = input.use {
                importStream(normalized, KIND_URL, name, it, replacementSource, onProgress, username ?: replacementSource?.username)
            }
            debugLog.recordDebug(
                "IPTV_HTTP_TIMING | source=${imported.sourceId}, " +
                    "response=${responseReadyAt - requestStartedAt}ms",
            )
            return imported
        } finally {
            connection.disconnect()
        }
    }

    private fun openPlaylistConnection(location: String): OpenedPlaylistConnection {
        var currentUrl = URL(location)
        var cookieHeader: String? = null
        val visited = linkedSetOf<String>()
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            require(currentUrl.protocol.equals("http", true) || currentUrl.protocol.equals("https", true)) {
                "IPTV yönlendirmesi yalnız HTTP veya HTTPS adresine gidebilir."
            }
            check(visited.add(currentUrl.toExternalForm())) { "IPTV adresi yönlendirme döngüsüne girdi." }
            val connection = (currentUrl.openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECTION_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", DEFAULT_USER_AGENT)
                setRequestProperty("Accept", "application/x-mpegURL, audio/x-mpegurl, text/plain, */*")
                cookieHeader?.let { setRequestProperty("Cookie", it) }
            }
            connection.connect()
            if (connection.responseCode !in REDIRECT_STATUS_CODES) {
                return OpenedPlaylistConnection(connection, currentUrl)
            }
            val redirectLocation = connection.getHeaderField("Location")
            val responseCookies = connection.headerFields.entries
                .firstOrNull { (name, _) -> name?.equals("Set-Cookie", true) == true }
                ?.value
                .orEmpty()
                .map { it.substringBefore(';').trim() }
                .filter(String::isNotBlank)
            val nextUrl = try {
                resolveHttpRedirect(currentUrl, redirectLocation)
            } finally {
                connection.disconnect()
            }
            cookieHeader = if (nextUrl.host.equals(currentUrl.host, ignoreCase = true)) {
                responseCookies.takeIf(List<String>::isNotEmpty)?.joinToString("; ") ?: cookieHeader
            } else {
                null
            }
            check(redirectCount < MAX_REDIRECTS) { "IPTV adresi çok fazla yönlendirme yaptı." }
            currentUrl = nextUrl
        }
        error("IPTV adresi yönlendirilemedi.")
    }

    suspend fun importDocument(
        uri: Uri,
        name: String,
        replacementSource: IptvSourceEntity? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult {
        val input = checkNotNull(appContext.contentResolver.openInputStream(uri))
        val compressed = uri.lastPathSegment?.endsWith(".gz", ignoreCase = true) == true
        val decoded = if (compressed) GZIPInputStream(input) else input
        return decoded.use {
            importStream(uri.toString(), KIND_DOCUMENT, name, it, replacementSource, onProgress)
        }
    }

    suspend fun importXtream(
        serverUrl: String,
        username: String,
        password: String,
        name: String,
        replacementSource: IptvSourceEntity? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult {
        require(username.isNotBlank() && password.isNotBlank()) {
            "Xtream kullanıcı adı ve parola gereklidir."
        }
        val client = XtreamClient(serverUrl, username.trim(), password)
        val account = client.verifyAccount()
        val result = importGenerated(
            location = "xtream:${client.baseUrl}|${username.trim()}",
            kind = KIND_XTREAM,
            name = name,
            serverUrl = client.baseUrl,
            username = username.trim(),
            password = password,
            replacementSource = replacementSource,
            reportedMaximumConnections = account.maximumConnections,
            onProgress = onProgress,
        ) { client.channels().asIterable() }
        xmlTvRepository.ensurePeriodicRefresh()
        xmlTvRepository.requestXtreamRefresh(force = true)
        return result
    }

    suspend fun importStalker(
        portalUrl: String,
        macAddress: String,
        name: String,
        replacementSource: IptvSourceEntity? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult {
        val normalizedMac = normalizeMac(macAddress)
        val client = StalkerClient(portalUrl, normalizedMac)
        return importGenerated(
            location = "stalker:${client.endpoint}|$normalizedMac",
            kind = KIND_STALKER,
            name = name,
            serverUrl = client.endpoint,
            macAddress = normalizedMac,
            replacementSource = replacementSource,
            onProgress = onProgress,
        ) { client.channels().asIterable() }
    }

    suspend fun refresh(
        source: IptvSourceEntity,
        onProgress: (IptvImportProgress) -> Unit = {},
    ): IptvImportResult = when (source.kind) {
        KIND_URL -> {
            if (source.location.endsWith(".json", ignoreCase = true)) {
                importJsonVodUrl(source.location, source.name, source.username, onProgress)
            } else {
                importUrlInternal(source.location, source.name, source, onProgress, source.username)
            }
        }
        KIND_JSON_VOD -> importJsonVodUrl(source.location, source.name, source.username, onProgress)
        KIND_DOCUMENT -> importDocument(Uri.parse(source.location), source.name, source, onProgress)
        KIND_XTREAM -> importXtream(
            checkNotNull(source.serverUrl),
            checkNotNull(source.username),
            checkNotNull(source.password),
            source.name,
            source,
            onProgress,
        )
        KIND_STALKER -> importStalker(
            checkNotNull(source.serverUrl),
            checkNotNull(source.macAddress),
            source.name,
            source,
            onProgress,
        )
        else -> error("Bilinmeyen IPTV kaynak türü: ${source.kind}")
    }

    suspend fun delete(source: IptvSourceEntity) {
        dao.deleteSource(source)
        if (source.kind == KIND_DOCUMENT) runCatching {
            val uri = Uri.parse(source.location)
            val directory = java.io.File(appContext.filesDir, "web-playlists").canonicalFile
            if (uri.scheme == "file") uri.path?.let { path ->
                java.io.File(path).canonicalFile.takeIf { it.parentFile == directory }?.delete()
            }
        }.onFailure { debugLog.recordDebug("IPTV_WEB_FILE_CLEANUP | ${it.javaClass.simpleName}") }
        notifySharedChannelsChanged()
    }

    private suspend fun importStream(
        location: String,
        kind: String,
        name: String,
        input: InputStream,
        replacementSource: IptvSourceEntity? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
        username: String? = null,
    ): IptvImportResult = importGenerated(
        location,
        kind,
        name,
        username = username ?: replacementSource?.username,
        replacementSource = replacementSource,
        onProgress = onProgress,
    ) {
        M3uParser.sequence(InputStreamReader(input, Charsets.UTF_8)).asIterable()
    }

    private suspend fun importGenerated(
        location: String,
        kind: String,
        name: String,
        serverUrl: String? = null,
        username: String? = null,
        password: String? = null,
        macAddress: String? = null,
        reportedMaximumConnections: Int? = null,
        replacementSource: IptvSourceEntity? = null,
        onProgress: (IptvImportProgress) -> Unit = {},
        produce: () -> Iterable<ParsedIptvChannel>,
    ): IptvImportResult {
        val result = IMPORT_MUTEX.withLock {
            val sessionId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val startedAt = SystemClock.elapsedRealtime()
            try {
                dao.deleteStaleStaging(now - STAGING_MAX_AGE_MS)
                onProgress(IptvImportProgress(IptvImportStage.READING))
                val batch = ArrayList<IptvChannelStagingEntity>(IMPORT_BATCH_SIZE)
                var channelCount = 0
                for (item in produce()) {
                    coroutineContext.ensureActive()
                    val tvgId = item.tvgId?.trim()?.takeIf(String::isNotBlank)
                    val matchKey = selectionName(item.name, item.groupTitle)
                    val identity = tvgId?.let { "id:$it" } ?: listOf(
                        "name:$matchKey",
                        item.streamUrl.substringBefore('?'),
                    ).joinToString("|")
                    batch += IptvChannelStagingEntity(
                        sessionId = sessionId,
                        originalIndex = channelCount,
                        identityHash = sha256Prefix(identity),
                        tvgId = tvgId,
                        tvgName = item.tvgName,
                        displayName = item.name,
                        streamUrl = item.streamUrl,
                        logoUrl = item.logoUrl,
                        groupTitle = item.groupTitle?.trim()?.takeIf(String::isNotBlank),
                        userAgent = item.userAgent,
                        referrer = item.referrer,
                        origin = item.origin,
                        subtitleUrl = item.subtitleUrl,
                        contentType = item.contentType,
                        matchKey = matchKey,
                        catchUpMode = item.catchUpMode,
                        catchUpSource = item.catchUpSource,
                        catchUpDays = item.catchUpDays,
                        createdAt = now,
                        alternativeStreamsJson = item.alternativeStreamsJson,
                    )
                    channelCount++
                    if (batch.size >= IMPORT_BATCH_SIZE) {
                        dao.insertStagedChannels(batch)
                        batch.clear()
                        onProgress(IptvImportProgress(IptvImportStage.READING, channelCount))
                    }
                }
                if (batch.isNotEmpty()) dao.insertStagedChannels(batch)
                val readingFinishedAt = SystemClock.elapsedRealtime()
                onProgress(IptvImportProgress(IptvImportStage.READING, channelCount))
                require(channelCount > 0 && dao.stagingCount(sessionId) > 0) {
                    "Listede oynatılabilir IPTV kanalı bulunamadı."
                }

                onProgress(IptvImportProgress(IptvImportStage.SAVING, channelCount))
                var resolvingFinishedAt = readingFinishedAt
                var dedupingFinishedAt = readingFinishedAt
                var selectionFinishedAt = readingFinishedAt
                var replacementFinishedAt = readingFinishedAt
                val imported = database.withTransaction {
                    val existing = replacementSource?.let { dao.getSource(it.id) }
                        ?: dao.getSourceByLocation(location)
                    val sourceId = existing?.id ?: dao.insertSource(
                        IptvSourceEntity(
                            name = name,
                            location = location,
                            kind = kind,
                            serverUrl = serverUrl,
                            username = username,
                            password = password,
                            macAddress = macAddress,
                        ),
                    )
                    check(sourceId > 0) { "IPTV kaynağı kaydedilemedi." }
                    val source = (existing ?: IptvSourceEntity(
                        id = sourceId,
                        name = name,
                        location = location,
                        kind = kind,
                    )).copy(
                        name = name,
                        location = location,
                        kind = kind,
                        enabled = true,
                        lastUpdatedAt = now,
                        serverUrl = serverUrl,
                        username = username,
                        password = password,
                        macAddress = macAddress,
                        reportedMaximumConnections = reportedMaximumConnections,
                    )
                    dao.updateSource(source)
                    dao.resolveStagedSourceKeys(sessionId, sourceId)
                    resolvingFinishedAt = SystemClock.elapsedRealtime()
                    dao.discardSupersededStagedDuplicates(sessionId)
                    dedupingFinishedAt = SystemClock.elapsedRealtime()
                    dao.preserveStagedSelection(sessionId)
                    selectionFinishedAt = SystemClock.elapsedRealtime()
                    dao.deleteSourceChannels(sourceId)
                    dao.insertStagedAsSource(sessionId, sourceId, now)
                    if (BuildConfig.MOBILE_UI_ENABLED) {
                        dao.selectAllLiveChannels(sourceId)
                    }
                    replacementFinishedAt = SystemClock.elapsedRealtime()
                    onProgress(IptvImportProgress(IptvImportStage.FINISHING, channelCount))
                    IptvImportResult(sourceId, source.name, dao.channelCount(sourceId))
                }
                val finishedAt = SystemClock.elapsedRealtime()
                debugLog.recordDebug(
                    "IPTV_IMPORT_TIMING | source=${imported.sourceId}, channels=$channelCount, " +
                        "read=${readingFinishedAt - startedAt}ms, " +
                        "resolve=${resolvingFinishedAt - readingFinishedAt}ms, " +
                        "dedupe=${dedupingFinishedAt - resolvingFinishedAt}ms, " +
                        "selection=${selectionFinishedAt - dedupingFinishedAt}ms, " +
                        "replace=${replacementFinishedAt - selectionFinishedAt}ms, " +
                        "total=${finishedAt - startedAt}ms",
                )
                imported
            } finally {
                withContext(NonCancellable) {
                    runCatching { dao.deleteStagingSession(sessionId) }
                }
            }
        }
        notifySharedChannelsChanged()
        return result
    }

    private fun normalizeMac(value: String): String {
        val hex = value.filter(Char::isLetterOrDigit).uppercase()
        require(hex.length == 12 && hex.all { it.isDigit() || it in 'A'..'F' }) {
            "Geçerli bir MAC adresi girin."
        }
        return hex.chunked(2).joinToString(":")
    }

    private fun notifySharedChannelsChanged() {
        IptvInputSyncScheduler.scheduleImmediate(appContext)
    }

    /** Yalnızca IMPORT_MUTEX altında, tek seferde çağrılır; MessageDigest instance'ı
     *  thread-safe olmadığı için paylaşılan alan burada güvenlidir. Yeniden kurulum,
     *  15k+ kanallı içe aktarmada kanal başına ek maliyet olurdu. */
    private val importDigest = MessageDigest.getInstance("SHA-256")

    private fun sha256Prefix(value: String): String {
        val digest = importDigest.digest(value.toByteArray(Charsets.UTF_8))
        return buildString(24) {
            repeat(12) { index ->
                val byte = digest[index].toInt() and 0xff
                append(HEX_DIGITS[byte ushr 4])
                append(HEX_DIGITS[byte and 0x0f])
            }
        }
    }

    private fun stableLongId(value: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        var result = 0L
        for (index in 0 until Long.SIZE_BYTES) {
            result = (result shl 8) or (digest[index].toLong() and 0xff)
        }
        return result or Long.MIN_VALUE
    }

    private fun selectionName(name: String, group: String?): String {
        val trimmedGroup = group?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val trimmedName = name.trim().lowercase(Locale.ROOT)
        return if (trimmedGroup.isEmpty()) "|$trimmedName" else "$trimmedGroup|$trimmedName"
    }

    companion object {
        const val KIND_URL = "URL"
        const val KIND_DOCUMENT = "DOCUMENT"
        const val KIND_XTREAM = "XTREAM"
        const val KIND_STALKER = "STALKER"
        const val KIND_JSON_VOD = "JSON_VOD"
        private const val CONNECTION_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val DEFAULT_USER_AGENT = "TVApp/0.1 AndroidTV"
        private const val SELECTION_UPDATE_CHUNK_SIZE = 500
        private const val IMPORT_BATCH_SIZE = 1_000
        private const val STAGING_MAX_AGE_MS = 24L * 60L * 60L * 1_000L
        private const val MAX_REDIRECTS = 5
        private const val DAY_MILLIS = 24L * 60L * 60L * 1_000L
        private const val HEX_DIGITS = "0123456789abcdef"
        private val IMPORT_MUTEX = Mutex()
        private val REDIRECT_STATUS_CODES = setOf(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308,
        )

        private fun encodePath(value: String): String =
            URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }

    private data class OpenedPlaylistConnection(
        val connection: HttpURLConnection,
        val finalUrl: URL,
    )
}

internal fun resolveHttpRedirect(currentUrl: URL, location: String?): URL {
    require(!location.isNullOrBlank()) { "HTTP yönlendirmesinde Location başlığı yok." }
    return URL(currentUrl, location).also { resolved ->
        require(resolved.protocol.equals("http", true) || resolved.protocol.equals("https", true)) {
            "IPTV yönlendirmesi yalnız HTTP veya HTTPS adresine gidebilir."
        }
    }
}
