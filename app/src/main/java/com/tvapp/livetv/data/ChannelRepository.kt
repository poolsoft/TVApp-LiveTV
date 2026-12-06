package com.tvapp.livetv.data

import android.content.Context
import android.content.Intent
import android.media.tv.TvInputInfo
import android.os.SystemClock
import androidx.room.withTransaction
import com.tvapp.livetv.diagnostics.CrashReportStore
import com.tvapp.livetv.data.local.TVAppDatabase
import com.tvapp.livetv.data.local.UserChannelEntity
import com.tvapp.livetv.model.LiveChannel

class ChannelRepository(context: Context) {
    private val tifRepository = TifRepository(context)
    private val iptvRepository = IptvRepository(context)
    private val database = TVAppDatabase.getInstance(context)
    private val channelDao = database.channelDao()
    private val debugLog = CrashReportStore(context)

    fun tunerInputs(): List<TvInputInfo> = tifRepository.tunerInputs()

    fun physicalInputs(): List<TvInputInfo> = tifRepository.physicalInputs()

    fun tifChannelRawValues(channelId: Long): Result<List<Pair<String, String>>> =
        tifRepository.channelRawValues(channelId)

    fun tunerSetupIntent(): Intent? = tunerInputs()
        .firstNotNullOfOrNull { input -> input.createSetupIntent() }

    suspend fun channels(
        includeHidden: Boolean = false,
        refreshSources: Boolean = false,
        includeTif: Boolean = true,
    ): Result<List<LiveChannel>> = runCatching {
        val startedAt = SystemClock.elapsedRealtime()
        val iptvChannels = iptvRepository.channels()
        val afterIptv = SystemClock.elapsedRealtime()
        
        // Also include favorited IPTV channels that are not in the main list (selected=0)
        // so they appear in the favorites filter
        val favoriteIptvChannels = iptvRepository.favoriteChannelsNotInMainList()
        val allIptvChannels = (iptvChannels + favoriteIptvChannels).distinctBy { it.sourceKey }
        
        val tifChannels = if (includeTif) {
            tifRepository.channels(forceRefresh = refreshSources).getOrElse { error ->
                if (allIptvChannels.isEmpty()) throw error else emptyList()
            }
        } else {
            emptyList()
        }
        val source = tifChannels + allIptvChannels
        val afterTif = SystemClock.elapsedRealtime()
        val now = System.currentTimeMillis()
        val existingRows = source.map(LiveChannel::sourceKey).chunked(900)
            .flatMap { channelDao.getChannelsForKeys(it) }
        val existing = existingRows.associateBy { it.sourceKey }
        var nextSortOrder = if (source.any { it.sourceKey !in existing }) {
            (channelDao.maxSortOrder() ?: -1) + 1
        } else 0
        val synchronized = source.map { channel ->
            val saved = existing[channel.sourceKey]
            if (saved == null) {
                UserChannelEntity(
                    sourceKey = channel.sourceKey,
                    sourceType = channel.source.name,
                    originalDisplayNumber = channel.displayNumber,
                    lastKnownName = channel.displayName,
                    sortOrder = nextSortOrder++,
                    lastSeenAt = now,
                )
            } else if (
                saved.sourceType != channel.source.name ||
                saved.originalDisplayNumber != channel.displayNumber ||
                saved.lastKnownName != channel.displayName
            ) {
                saved.copy(
                    sourceType = channel.source.name,
                    originalDisplayNumber = channel.displayNumber,
                    lastKnownName = channel.displayName,
                    lastSeenAt = now,
                )
            } else {
                saved
            }
        }
        val changed = synchronized.filter { entity -> existing[entity.sourceKey] != entity }
        if (changed.isNotEmpty()) {
            database.withTransaction {
                channelDao.upsertChannels(changed)
            }
        }
        val groupNames = channelDao.getGroups().associate { it.id to it.name }
        val merged = ChannelMerger.merge(source, synchronized, includeHidden, groupNames)
        if (merged.isNotEmpty()) {
            cachedChannels = merged
        }
        val finishedAt = SystemClock.elapsedRealtime()
        debugLog.recordDebug(
            "CHANNEL_LOAD_TIMING | iptv=${afterIptv - startedAt}ms, " +
                "tif=${if (includeTif) "${afterTif - afterIptv}ms" else "skipped"}, " +
                "roomMerge=${finishedAt - afterTif}ms, " +
                "total=${finishedAt - startedAt}ms, count=${merged.size}, " +
                "refresh=$refreshSources, includeTif=$includeTif",
        )
        merged
    }

    suspend fun setFavorite(sourceKey: String, favorite: Boolean) =
        channelDao.setFavorite(sourceKey, favorite)

    suspend fun setFavorite(channel: LiveChannel, favorite: Boolean) = database.withTransaction {
        val existing = channelDao.getChannel(channel.sourceKey)
        val row = existing ?: UserChannelEntity(
            sourceKey = channel.sourceKey,
            sourceType = channel.source.name,
            originalDisplayNumber = channel.displayNumber,
            lastKnownName = channel.displayName,
            sortOrder = (channelDao.maxSortOrder() ?: -1) + 1,
            lastSeenAt = System.currentTimeMillis(),
        )
        channelDao.upsertChannels(listOf(row.copy(favorite = favorite)))
    }

    suspend fun isFavorite(sourceKey: String): Boolean =
        channelDao.getChannel(sourceKey)?.favorite == true

    suspend fun setHidden(sourceKey: String, hidden: Boolean) =
        channelDao.setHidden(sourceKey, hidden)

    suspend fun setCustomNumber(sourceKey: String, number: Int?) =
        channelDao.setCustomNumber(sourceKey, number)

    suspend fun setCustomName(sourceKey: String, name: String?) =
        channelDao.setCustomName(sourceKey, name)

    suspend fun setGroup(sourceKey: String, groupId: Long?) =
        channelDao.setGroup(sourceKey, groupId)

    suspend fun channelPreference(sourceKey: String): UserChannelEntity? =
        channelDao.getChannel(sourceKey)

    suspend fun channelPreferences(): Map<String, UserChannelEntity> =
        channelDao.getAllChannels().associateBy(UserChannelEntity::sourceKey)

    suspend fun setEpgOverride(sourceKey: String, epgId: String?, sourceId: Long?) {
        channelDao.setEpgOverride(sourceKey, epgId, sourceId)
        EpgSnapshotCache.invalidate(sourceKey)
    }

    suspend fun setPlaybackEngineOverride(channel: LiveChannel, engine: String?) =
        database.withTransaction {
            val existing = channelDao.getChannel(channel.sourceKey)
            val row = existing ?: UserChannelEntity(
                sourceKey = channel.sourceKey,
                sourceType = channel.source.name,
                originalDisplayNumber = channel.displayNumber,
                lastKnownName = channel.displayName,
                sortOrder = (channelDao.maxSortOrder() ?: -1) + 1,
                lastSeenAt = System.currentTimeMillis(),
            )
            channelDao.upsertChannels(listOf(row.copy(playbackEngineOverride = engine)))
        }

    suspend fun setRemoveLiveOverlap(channel: LiveChannel, enabled: Boolean) = database.withTransaction {
        val row = channelDao.getChannel(channel.sourceKey) ?: UserChannelEntity(
            sourceKey = channel.sourceKey,
            sourceType = channel.source.name,
            originalDisplayNumber = channel.displayNumber,
            lastKnownName = channel.displayName,
            sortOrder = (channelDao.maxSortOrder() ?: -1) + 1,
            lastSeenAt = System.currentTimeMillis(),
        )
        channelDao.upsertChannels(listOf(row.copy(removeLiveOverlap = enabled)))
    }

    suspend fun setSortOrder(sourceKey: String, sortOrder: Int) =
        channelDao.setSortOrder(sourceKey, sortOrder)

    suspend fun moveChannel(sourceKey: String, offset: Int) = database.withTransaction {
        val ordered = channelDao.getOrderedChannels()
        val currentIndex = ordered.indexOfFirst { it.sourceKey == sourceKey }
        if (currentIndex < 0) return@withTransaction
        val targetIndex = (currentIndex + offset).coerceIn(0, ordered.lastIndex)
        if (targetIndex == currentIndex) return@withTransaction
        val current = ordered[currentIndex]
        val target = ordered[targetIndex]
        channelDao.setSortOrder(current.sourceKey, target.sortOrder)
        channelDao.setSortOrder(target.sourceKey, current.sortOrder)
    }

    suspend fun replaceOrder(sourceKeys: List<String>) = database.withTransaction {
        persistOrder(sourceKeys)
    }

    suspend fun moveChannelsToNumber(
        sourceKeys: Set<String>,
        startNumber: Int,
        activeOrder: List<String>? = null,
    ) =
        database.withTransaction {
            val currentOrder = activeOrder ?: channelDao.getOrderedChannels().map { it.sourceKey }
            val reordered = ChannelOrderer.moveToPosition(currentOrder, sourceKeys, startNumber)
            persistOrder(reordered)
        }

    suspend fun tkgsKategorileriniAta(sadeceBosOlanlar: Boolean = false): Int {
        val tumKanallar = channels(includeHidden = true, includeTif = true).getOrElse { emptyList() }
        val uyduKanallari = tumKanallar.filter { it.source == LiveChannel.Source.TIF }
        if (uyduKanallari.isEmpty()) return 0

        return database.withTransaction {
            val grupHaritasi = mutableMapOf<String, Long>()
            val mevcutGruplar = channelDao.getGroups()
            mevcutGruplar.forEach { grupHaritasi[it.name] = it.id }

            var sonrakiGrupSira = (mevcutGruplar.maxOfOrNull { it.sortOrder } ?: 0) + 1
            for (kat in TkgsKategori.entries) {
                if (kat.grupAdi !in grupHaritasi) {
                    val yeniId = channelDao.insertGroup(
                        com.tvapp.livetv.data.local.ChannelGroupEntity(
                            name = kat.grupAdi,
                            sortOrder = sonrakiGrupSira++,
                        ),
                    )
                    grupHaritasi[kat.grupAdi] = yeniId
                }
            }

            var atanan = 0
            for (kanal in uyduKanallari) {
                if (sadeceBosOlanlar && kanal.groupId != null) continue
                val kategori = TkgsSiralayici.kategoriBelirle(kanal)
                val grupId = grupHaritasi[kategori.grupAdi] ?: continue
                if (kanal.groupId != grupId) {
                    channelDao.setGroup(kanal.sourceKey, grupId)
                }
                atanan++
            }
            atanan
        }
    }

    suspend fun tkgsIlkKurulumSirasiUygula(): Int {
        tkgsKategorileriniAta(sadeceBosOlanlar = false)
        val tumKanallar = channels(includeHidden = true, includeTif = true).getOrElse { emptyList() }
        val uyduSayisi = tumKanallar.count { it.source == LiveChannel.Source.TIF }
        if (uyduSayisi == 0) return 0
        val yeniSira = TkgsSiralayici.ilkKurulumSirasiOlustur(tumKanallar)
        replaceOrder(yeniSira)
        return uyduSayisi
    }

    suspend fun tkgsSablonuIceAktar(jsonMetni: String): Int {
        val tumKanallar = channels(includeHidden = true, includeTif = true).getOrElse { emptyList() }
        val sonuc = TkgsSiralayici.sablonJsonUygula(tumKanallar, jsonMetni)
        if (sonuc.eslesenSayisi <= 0) return 0

        database.withTransaction {
            val grupHaritasi = mutableMapOf<String, Long>()
            val mevcutGruplar = channelDao.getGroups()
            mevcutGruplar.forEach { grupHaritasi[it.name] = it.id }
            var sonrakiSira = (mevcutGruplar.maxOfOrNull { it.sortOrder } ?: 0) + 1

            sonuc.kategoriHaritasi.values.distinct().forEach { grupAdi ->
                if (grupAdi !in grupHaritasi) {
                    val id = channelDao.insertGroup(
                        com.tvapp.livetv.data.local.ChannelGroupEntity(
                            name = grupAdi,
                            sortOrder = sonrakiSira++,
                        ),
                    )
                    grupHaritasi[grupAdi] = id
                }
            }

            persistOrder(sonuc.yeniSira)
            sonuc.gizliHaritasi.forEach { (key, hidden) -> channelDao.setHidden(key, hidden) }
            sonuc.favoriHaritasi.forEach { (key, fav) -> channelDao.setFavorite(key, fav) }
            sonuc.kategoriHaritasi.forEach { (key, grupAdi) ->
                grupHaritasi[grupAdi]?.let { grupId -> channelDao.setGroup(key, grupId) }
            }
        }
        return sonuc.eslesenSayisi
    }

    private suspend fun persistOrder(sourceKeys: List<String>) {
        val byKey = channelDao.getAllChannels().associateBy { it.sourceKey }
        val updated = sourceKeys.mapIndexedNotNull { index, sourceKey ->
            byKey[sourceKey]?.copy(sortOrder = index)
        }
        if (updated.isNotEmpty()) channelDao.upsertChannels(updated)
    }

    companion object {
        @Volatile
        private var cachedChannels: List<LiveChannel> = emptyList()

        fun cachedChannels(): List<LiveChannel> = cachedChannels
    }
}
