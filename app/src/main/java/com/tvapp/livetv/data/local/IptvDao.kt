package com.tvapp.livetv.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import com.tvapp.livetv.tifinput.SharedIptvInputChannel

@Dao
interface IptvDao {
    @Query("UPDATE iptv_sources SET reportedMaximumConnections = :maximum WHERE id = :id")
    suspend fun updateReportedMaximumConnections(id: Long, maximum: Int?)
    @Query("UPDATE iptv_sources SET defaultUserAgent = :agent, defaultReferrer = :referrer, defaultOrigin = :origin, maximumConnections = :maximum WHERE id = :id")
    suspend fun updateSourceNetworkOptions(id: Long, agent: String?, referrer: String?, origin: String?, maximum: Int?)
    @Query("UPDATE iptv_sources SET name = :name WHERE id = :sourceId")
    suspend fun renameSource(sourceId: Long, name: String)
    @Query("SELECT liveBufferSeconds, vodBufferSeconds, maximumVideoHeight, automaticRecovery, continuousLiveReconnect, liveReconnectLeadMillis FROM iptv_sources WHERE id = :sourceId")
    suspend fun sourcePlaybackOptions(sourceId: Long): com.tvapp.livetv.settings.IptvSourcePlaybackOptions?

    @Query("UPDATE iptv_sources SET liveBufferSeconds = :liveBuffer, vodBufferSeconds = :vodBuffer, maximumVideoHeight = :height, automaticRecovery = :recovery, continuousLiveReconnect = :continuous, liveReconnectLeadMillis = :leadMillis WHERE id = :sourceId")
    suspend fun updateSourcePlaybackOptions(sourceId: Long, liveBuffer: Int?, vodBuffer: Int?, height: Int?, recovery: Boolean?, continuous: Boolean = false, leadMillis: Int = 3_000)

    @Query("UPDATE iptv_sources SET liveBufferSeconds = :seconds WHERE id = :sourceId")
    suspend fun updateLiveBuffer(sourceId: Long, seconds: Int)

    @Query("UPDATE iptv_sources SET vodBufferSeconds = :seconds WHERE id = :sourceId")
    suspend fun updateVodBuffer(sourceId: Long, seconds: Int)

    @Query(
        "SELECT SUBSTR(TRIM(displayName), 1, 1) AS initial, MIN(originalIndex) AS firstIndex " +
            "FROM iptv_channels WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) GROUP BY initial",
    )
    suspend fun libraryInitials(sourceId: Long, category: String?, contentType: String, query: String): List<IptvInitial>

    @Query(
        "SELECT COUNT(*) FROM iptv_channels WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) AND originalIndex < :originalIndex",
    )
    suspend fun libraryCountBefore(sourceId: Long, category: String?, contentType: String, query: String, originalIndex: Int): Int

    @Query(
        "SELECT c.sourceKey AS sourceKey, " +
            "COALESCE(u.customName, c.displayName) AS displayName, " +
            "c.streamUrl AS streamUrl, c.logoUrl AS logoUrl, " +
            "c.groupTitle AS groupTitle, c.tvgId AS epgId, " +
            "COALESCE(c.userAgent, s.defaultUserAgent) AS userAgent, " +
            "COALESCE(c.referrer, s.defaultReferrer) AS referrer, COALESCE(c.origin, s.defaultOrigin) AS origin " +
            "FROM iptv_channels c " +
            "INNER JOIN iptv_sources s ON s.id = c.sourceId " +
            "LEFT JOIN user_channels u ON u.sourceKey = c.sourceKey " +
            "WHERE s.enabled = 1 AND c.selected = 1 AND COALESCE(u.hidden, 0) = 0 " +
            "ORDER BY COALESCE(u.sortOrder, 2147483647), s.name, c.originalIndex " +
            "LIMIT :limit OFFSET :offset",
    )
    fun getSharedChannelsPage(limit: Int, offset: Int): List<SharedIptvInputChannel>

    @Query("SELECT * FROM iptv_sources ORDER BY name")
    suspend fun getSources(): List<IptvSourceEntity>

    @Query("SELECT * FROM iptv_sources WHERE location = :location LIMIT 1")
    suspend fun getSourceByLocation(location: String): IptvSourceEntity?

    @Query("SELECT * FROM iptv_sources WHERE id = :sourceId LIMIT 1")
    suspend fun getSource(sourceId: Long): IptvSourceEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSource(source: IptvSourceEntity): Long

    @Update
    suspend fun updateSource(source: IptvSourceEntity)

    @Query("UPDATE iptv_sources SET enabled = :enabled WHERE id = :sourceId")
    suspend fun setSourceEnabled(sourceId: Long, enabled: Boolean)

    @Upsert
    suspend fun upsertSources(sources: List<IptvSourceEntity>)

    @Delete
    suspend fun deleteSource(source: IptvSourceEntity)

    @Query("DELETE FROM iptv_sources")
    suspend fun deleteAllSources()

    @Query("SELECT COUNT(*) FROM iptv_channels WHERE sourceId = :sourceId")
    suspend fun channelCount(sourceId: Long): Int

    @Query("SELECT COUNT(*) FROM iptv_channels WHERE sourceId = :sourceId AND selected = 1")
    suspend fun selectedChannelCount(sourceId: Long): Int

    @Query(
        "SELECT displayName, tvgId, tvgName FROM iptv_channels c " +
            "INNER JOIN iptv_sources s ON s.id = c.sourceId " +
            "WHERE s.enabled = 1 AND c.selected = 1",
    )
    suspend fun getEpgKeyColumnsForEnabledChannels(): List<IptvEpgKeyColumns>

    @Query("SELECT * FROM iptv_channels WHERE sourceId = :sourceId AND selected = 1")
    suspend fun getSelectedChannelsForSource(sourceId: Long): List<IptvChannelEntity>

    @Query(
        "SELECT * FROM iptv_channels WHERE sourceId = :sourceId AND " +
            "(originalIndex > :anchorIndex OR " +
            "(originalIndex = :anchorIndex AND sourceKey > :anchorKey)) " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit",
    )
    suspend fun getBackupPageAfter(
        sourceId: Long,
        anchorIndex: Int,
        anchorKey: String,
        limit: Int,
    ): List<IptvChannelEntity>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "ORDER BY originalIndex LIMIT :limit OFFSET :offset",
    )
    suspend fun getChannelsPage(
        sourceId: Long,
        category: String?,
        limit: Int,
        offset: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND originalIndex >= :fromIndex " +
            "ORDER BY originalIndex LIMIT :limit",
    )
    suspend fun getLibraryPageFrom(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String,
        fromIndex: Int,
        limit: Int,
        initials: List<String> = emptyList(),
        alphabetFiltered: Boolean = false,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (originalIndex > :anchorIndex " +
            "OR (originalIndex = :anchorIndex AND sourceKey > :anchorKey)) " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit",
    )
    suspend fun getLibraryPageAfter(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String,
        anchorIndex: Int,
        anchorKey: String,
        limit: Int,
        initials: List<String> = emptyList(),
        alphabetFiltered: Boolean = false,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (originalIndex < :anchorIndex " +
            "OR (originalIndex = :anchorIndex AND sourceKey < :anchorKey)) " +
            "ORDER BY originalIndex DESC, sourceKey DESC LIMIT :limit",
    )
    suspend fun getLibraryPageBefore(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String,
        anchorIndex: Int,
        anchorKey: String,
        limit: Int,
        initials: List<String> = emptyList(),
        alphabetFiltered: Boolean = false,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "ORDER BY originalIndex DESC, sourceKey DESC LIMIT :limit",
    )
    suspend fun getLibraryLastPage(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String,
        limit: Int,
        initials: List<String> = emptyList(),
        alphabetFiltered: Boolean = false,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND originalIndex >= :targetIndex " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit",
    )
    suspend fun getLibraryPageAtOrAfter(
        sourceId: Long,
        category: String?,
        contentType: String,
        query: String,
        targetIndex: Int,
        limit: Int,
        initials: List<String> = emptyList(),
        alphabetFiltered: Boolean = false,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT COUNT(*) FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND (:alphabetFiltered = 0 OR SUBSTR(TRIM(displayName), 1, 1) IN (:initials)) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query))",
    )
    suspend fun libraryCount(
        sourceId: Long, category: String?, contentType: String, query: String,
        initials: List<String> = emptyList(), alphabetFiltered: Boolean = false,
    ): Int

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:contentType = 'ALL' OR contentType = :contentType) " +
            "AND SUBSTR(TRIM(displayName), 1, 1) IN (:initials) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit OFFSET :offset",
    )
    suspend fun getAlphabetPageAtOrdinal(
        sourceId: Long, category: String?, contentType: String, query: String,
        initials: List<String>, limit: Int, offset: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1) " +
            "ORDER BY originalIndex LIMIT :limit OFFSET :offset",
    )
    suspend fun getSelectionPage(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        limit: Int,
        offset: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1) " +
            "AND (originalIndex > :anchorIndex " +
            "OR (originalIndex = :anchorIndex AND sourceKey > :anchorKey)) " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit",
    )
    suspend fun getSelectionPageAfter(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        anchorIndex: Int,
        anchorKey: String,
        limit: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1) " +
            "AND (originalIndex < :anchorIndex " +
            "OR (originalIndex = :anchorIndex AND sourceKey < :anchorKey)) " +
            "ORDER BY originalIndex DESC, sourceKey DESC LIMIT :limit",
    )
    suspend fun getSelectionPageBefore(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        anchorIndex: Int,
        anchorKey: String,
        limit: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1) " +
            "ORDER BY originalIndex DESC, sourceKey DESC LIMIT :limit",
    )
    suspend fun getSelectionLastPage(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        limit: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT sourceKey, sourceId, tvgId, tvgName, displayName, logoUrl, groupTitle, " +
            "originalIndex, contentType, selected FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1) " +
            "AND originalIndex >= :targetIndex " +
            "ORDER BY originalIndex, sourceKey LIMIT :limit",
    )
    suspend fun getSelectionPageAtOrAfter(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
        targetIndex: Int,
        limit: Int,
    ): List<IptvChannelListProjection>

    @Query(
        "SELECT COUNT(*) FROM iptv_channels " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query)) " +
            "AND (:selectedOnly = 0 OR selected = 1)",
    )
    suspend fun selectionCount(
        sourceId: Long,
        category: String?,
        query: String,
        selectedOnly: Boolean,
    ): Int

    @Query(
        "UPDATE iptv_channels SET selected = :selected " +
            "WHERE sourceId = :sourceId " +
            "AND (:category IS NULL OR groupTitle = :category) " +
            "AND (:query = '' OR sourceKey IN (SELECT sourceKey FROM iptv_channel_search " +
            "WHERE iptv_channel_search MATCH :query))",
    )
    suspend fun setFilteredChannelsSelected(
        sourceId: Long,
        category: String?,
        query: String,
        selected: Boolean,
    ): Int

    @Query(
        "SELECT DISTINCT groupTitle FROM iptv_channels " +
            "WHERE sourceId = :sourceId AND groupTitle IS NOT NULL " +
            "AND groupTitle != '' ORDER BY groupTitle COLLATE NOCASE",
    )
    suspend fun getCategoriesForSource(sourceId: Long): List<String>

    @Query("SELECT * FROM iptv_channels WHERE sourceKey = :sourceKey LIMIT 1")
    suspend fun getChannel(sourceKey: String): IptvChannelEntity?

    @Query("SELECT * FROM iptv_channels WHERE sourceKey IN (:sourceKeys)")
    suspend fun getChannelsForKeys(sourceKeys: List<String>): List<IptvChannelEntity>

    @Query(
        "SELECT candidate.* FROM iptv_channels candidate " +
            "INNER JOIN iptv_channels active ON active.sourceKey = :sourceKey " +
            "INNER JOIN iptv_sources candidateSource ON candidateSource.id = candidate.sourceId " +
            "WHERE candidateSource.enabled = 1 AND candidate.sourceKey != active.sourceKey " +
            "AND candidate.streamUrl != active.streamUrl " +
            "AND candidate.contentType = active.contentType " +
            "AND ((active.tvgId IS NOT NULL AND TRIM(active.tvgId) != '' " +
            "AND candidate.tvgId = active.tvgId) " +
            "OR (active.tvgName IS NOT NULL AND TRIM(active.tvgName) != '' " +
            "AND candidate.tvgName = active.tvgName) " +
            "OR candidate.displayName = active.displayName COLLATE NOCASE) " +
            "ORDER BY CASE WHEN candidate.sourceId = active.sourceId THEN 0 ELSE 1 END, " +
            "candidate.originalIndex LIMIT 8",
    )
    suspend fun getAlternativeChannels(sourceKey: String): List<IptvChannelEntity>

    @Query(
        "SELECT c.* FROM iptv_channels c " +
            "INNER JOIN iptv_sources s ON s.id = c.sourceId " +
            "WHERE s.enabled = 1 AND c.selected = 1 ORDER BY s.name, c.originalIndex",
    )
    suspend fun getEnabledChannels(): List<IptvChannelEntity>

    @Query(
        "SELECT c.* FROM iptv_channels c " +
            "INNER JOIN iptv_sources s ON s.id = c.sourceId " +
            "WHERE s.enabled = 1 AND c.contentType = 'LIVE' ORDER BY s.name, c.originalIndex",
    )
    suspend fun getAllLiveChannels(): List<IptvChannelEntity>

    @Query("UPDATE iptv_channels SET selected = 1 WHERE sourceId = :sourceId AND contentType = 'LIVE'")
    suspend fun selectAllLiveChannels(sourceId: Long)

    @Query("DELETE FROM iptv_channels WHERE sourceId = :sourceId")
    suspend fun deleteChannelsForSource(sourceId: Long)

    @Query("DELETE FROM iptv_channels WHERE sourceKey IN (:sourceKeys)")
    suspend fun deleteChannelsByKeys(sourceKeys: List<String>): Int

    @Query("UPDATE iptv_channels SET selected = 0 WHERE sourceId = :sourceId")
    suspend fun clearSelectedChannels(sourceId: Long)

    @Query("UPDATE iptv_channels SET selected = 1 WHERE sourceKey IN (:sourceKeys)")
    suspend fun selectChannels(sourceKeys: List<String>)

    @Query("UPDATE iptv_channels SET selected = :selected WHERE sourceKey = :sourceKey")
    suspend fun setChannelSelected(sourceKey: String, selected: Boolean)

    @Query("UPDATE iptv_channels SET selected = :selected WHERE sourceKey IN (:sourceKeys)")
    suspend fun setChannelsSelected(sourceKeys: List<String>, selected: Boolean)

    @Upsert
    suspend fun upsertChannels(channels: List<IptvChannelEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertStagedChannels(channels: List<IptvChannelStagingEntity>)

    @Query("DELETE FROM iptv_channel_staging WHERE sessionId = :sessionId")
    suspend fun deleteStagingSession(sessionId: String)

    @Query("DELETE FROM iptv_channel_staging WHERE createdAt < :cutoff")
    suspend fun deleteStaleStaging(cutoff: Long)

    @Query("SELECT COUNT(*) FROM iptv_channel_staging WHERE sessionId = :sessionId")
    suspend fun stagingCount(sessionId: String): Int

    @Query(
        "UPDATE iptv_channel_staging SET resolvedSourceKey = COALESCE(" +
            "(SELECT old.sourceKey FROM iptv_channels old " +
            "WHERE old.sourceId = :sourceId " +
            "AND TRIM(COALESCE(iptv_channel_staging.tvgId, '')) != '' " +
            "AND old.tvgId = iptv_channel_staging.tvgId " +
            "ORDER BY old.selected DESC, old.originalIndex LIMIT 1), " +
            "(SELECT old.sourceKey FROM iptv_channels old " +
            "WHERE old.sourceId = :sourceId AND old.matchKey = iptv_channel_staging.matchKey " +
            "ORDER BY old.selected DESC, old.originalIndex LIMIT 1), " +
            "'iptv:' || :sourceId || ':' || iptv_channel_staging.identityHash) " +
            "WHERE sessionId = :sessionId",
    )
    suspend fun resolveStagedSourceKeys(sessionId: String, sourceId: Long)

    @Query(
        "DELETE FROM iptv_channel_staging WHERE sessionId = :sessionId AND EXISTS " +
            "(SELECT 1 FROM iptv_channel_staging newer " +
            "WHERE newer.sessionId = :sessionId " +
            "AND newer.resolvedSourceKey = iptv_channel_staging.resolvedSourceKey " +
            "AND newer.originalIndex > iptv_channel_staging.originalIndex)",
    )
    suspend fun discardSupersededStagedDuplicates(sessionId: String)

    @Query(
        "UPDATE iptv_channel_staging SET selected = COALESCE((SELECT old.selected " +
            "FROM iptv_channels old WHERE old.sourceKey = iptv_channel_staging.resolvedSourceKey), 0) " +
            "WHERE sessionId = :sessionId AND resolvedSourceKey IS NOT NULL",
    )
    suspend fun preserveStagedSelection(sessionId: String)

    @Query(
        "INSERT INTO iptv_channels " +
            "(sourceKey, sourceId, tvgId, tvgName, displayName, streamUrl, logoUrl, " +
            "groupTitle, userAgent, referrer, origin, subtitleUrl, originalIndex, contentType, " +
            "selected, lastSeenAt, matchKey, catchUpMode, catchUpSource, catchUpDays, alternativeStreamsJson) " +
            "SELECT staged.resolvedSourceKey, :sourceId, staged.tvgId, staged.tvgName, " +
            "staged.displayName, staged.streamUrl, staged.logoUrl, staged.groupTitle, " +
            "staged.userAgent, staged.referrer, staged.origin, staged.subtitleUrl, staged.originalIndex, " +
            "staged.contentType, staged.selected, :lastSeenAt, staged.matchKey, staged.catchUpMode, " +
            "staged.catchUpSource, staged.catchUpDays, staged.alternativeStreamsJson " +
            "FROM iptv_channel_staging staged WHERE staged.sessionId = :sessionId " +
            "AND staged.resolvedSourceKey IS NOT NULL",
    )
    suspend fun insertStagedAsSource(sessionId: String, sourceId: Long, lastSeenAt: Long): Long

    @Query("DELETE FROM iptv_channels WHERE sourceId = :sourceId")
    suspend fun deleteSourceChannels(sourceId: Long)

}
