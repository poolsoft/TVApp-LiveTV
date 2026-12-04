package com.tvapp.livetv.data

import androidx.sqlite.db.SimpleSQLiteQuery

data class VodFilter(
    val category: String? = null,
    val query: String = "",
    val section: String = "MOVIE",
    val view: String = "ALL",
    val order: String = "SOURCE",
    val parentKey: String? = null,
    val season: Int? = null,
    val searchWholeSource: Boolean = false,
)

/** Queries stay bounded; favorites live in user_channels, not in duplicated VOD flags. */
object VodCatalogQuery {
    private const val CATALOG = """
        SELECT c.sourceKey, c.sourceId, COALESCE(u.customName,c.displayName) AS name,
          COALESCE(m.logoUrl,c.logoUrl) AS logoUrl, c.groupTitle AS category,
          CASE WHEN INSTR(LOWER(c.streamUrl),'/series/') > 0 THEN 'EPISODE' ELSE 'MOVIE' END AS kind,
          m.providerId, NULL AS parentKey, NULL AS seasonNumber, NULL AS episodeNumber,
          m.description, m.durationMillis, c.originalIndex AS ordinal, COALESCE(u.favorite,0) AS favorite
        FROM iptv_channels c
        JOIN iptv_sources s ON s.id=c.sourceId
        LEFT JOIN user_channels u ON u.sourceKey=c.sourceKey
        LEFT JOIN vod_metadata m ON m.sourceKey=c.sourceKey
        WHERE c.contentType='VOD' AND s.enabled=1 AND COALESCE(u.hidden,0)=0
        UNION ALL
        SELECT m.sourceKey,m.sourceId,COALESCE(u.customName,m.name),m.logoUrl,m.category,
          m.kind,m.providerId,m.parentKey,m.seasonNumber,m.episodeNumber,m.description,m.durationMillis,
          COALESCE(m.episodeNumber,0),COALESCE(u.favorite,0)
        FROM vod_metadata m
        JOIN iptv_sources s ON s.id=m.sourceId
        LEFT JOIN user_channels u ON u.sourceKey=m.sourceKey
        WHERE m.kind IN ('MOVIE','SERIES','EPISODE') AND s.enabled=1 AND COALESCE(u.hidden,0)=0
    """

    private fun catalogSubquery(sourceId: Long, args: MutableList<Any>): String {
        val cSourceFilter = if (sourceId > 0L) {
            args += sourceId
            " AND c.sourceId=?"
        } else {
            ""
        }
        val mSourceFilter = if (sourceId > 0L) {
            args += sourceId
            " AND m.sourceId=?"
        } else {
            ""
        }
        return """
        SELECT c.sourceKey, c.sourceId, COALESCE(u.customName,c.displayName) AS name,
          COALESCE(m.logoUrl,c.logoUrl) AS logoUrl, c.groupTitle AS category,
          CASE WHEN INSTR(LOWER(c.streamUrl),'/series/') > 0 THEN 'EPISODE' ELSE 'MOVIE' END AS kind,
          m.providerId, NULL AS parentKey, NULL AS seasonNumber, NULL AS episodeNumber,
          m.description, m.durationMillis, c.originalIndex AS ordinal, COALESCE(u.favorite,0) AS favorite
        FROM iptv_channels c
        JOIN iptv_sources s ON s.id=c.sourceId
        LEFT JOIN user_channels u ON u.sourceKey=c.sourceKey
        LEFT JOIN vod_metadata m ON m.sourceKey=c.sourceKey
        WHERE c.contentType='VOD' AND s.enabled=1 AND COALESCE(u.hidden,0)=0$cSourceFilter
        UNION ALL
        SELECT m.sourceKey,m.sourceId,COALESCE(u.customName,m.name),m.logoUrl,m.category,
          m.kind,m.providerId,m.parentKey,m.seasonNumber,m.episodeNumber,m.description,m.durationMillis,
          COALESCE(m.episodeNumber,0),COALESCE(u.favorite,0)
        FROM vod_metadata m
        JOIN iptv_sources s ON s.id=m.sourceId
        LEFT JOIN user_channels u ON u.sourceKey=m.sourceKey
        WHERE m.kind IN ('MOVIE','SERIES','EPISODE') AND s.enabled=1 AND COALESCE(u.hidden,0)=0$mSourceFilter
    """
    }

    fun item(key: String) = SimpleSQLiteQuery("SELECT * FROM ($CATALOG) WHERE sourceKey=? LIMIT 1", arrayOf(key))

    fun resumeItems(keys: List<String>): SimpleSQLiteQuery {
        val bounded = keys.distinct().take(100)
        return SimpleSQLiteQuery("SELECT * FROM ($CATALOG) WHERE sourceKey IN " +
            "(${bounded.joinToString(",") { "?" }.ifEmpty { "NULL" }}) LIMIT 100", bounded.toTypedArray())
    }

    fun build(sourceId: Long, filter: VodFilter, keys: List<String> = emptyList(),
        offset: Int = 0, limit: Int = 60, count: Boolean = false, categories: Boolean = false): SimpleSQLiteQuery {
        val args = mutableListOf<Any>()
        val subquery = catalogSubquery(sourceId, args)
        val where = StringBuilder("1=1")
        if (filter.parentKey != null) {
            where.append(" AND parentKey=?"); args += filter.parentKey
            filter.season?.let { where.append(" AND seasonNumber=?"); args += it }
        } else {
            where.append(when {
                filter.view == "CONTINUE" -> " AND kind IN ('MOVIE','EPISODE')"
                filter.section == "SERIES" -> " AND kind IN ('SERIES','EPISODE')"
                filter.section == "ALL" -> " AND kind IN ('MOVIE','SERIES','EPISODE')"
                else -> " AND kind='MOVIE'"
            })
            if (filter.view == "ALL") where.append(" AND (kind!='EPISODE' OR parentKey IS NULL)")
        }
        if (!categories && filter.category != null && !(filter.searchWholeSource && filter.query.isNotBlank())) {
            where.append(" AND category=?"); args += filter.category
        }
        if (filter.query.isNotBlank() && !categories) {
            where.append(" AND name LIKE ? ESCAPE '\\'")
            args += "%${filter.query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%"
        }
        if (!categories && filter.view == "FAVORITES") where.append(" AND favorite=1")
        if (!categories && filter.view in listOf("RECENT", "CONTINUE")) {
            if (keys.isEmpty()) where.append(" AND 0") else {
                where.append(" AND sourceKey IN (${keys.joinToString(",") { "?" }})"); args.addAll(keys)
            }
        }
        val select = when { count -> "COUNT(*)"; categories -> "DISTINCT category"; else -> "*" }
        val sql = StringBuilder("SELECT $select FROM ($subquery) WHERE $where")
        if (categories) sql.append(" AND category IS NOT NULL AND TRIM(category)!='' ORDER BY category COLLATE NOCASE")
        else if (!count) {
            sql.append(" ORDER BY ")
            if (filter.view in listOf("RECENT", "CONTINUE") && keys.isNotEmpty()) {
                sql.append("CASE sourceKey ")
                keys.forEachIndexed { i, key -> sql.append("WHEN ? THEN $i "); args += key }
                sql.append("ELSE ${keys.size} END,")
            }
            val orderClause = when (filter.order) {
                "NAME" -> "name COLLATE NOCASE ASC, sourceKey"
                "NAME_DESC" -> "name COLLATE NOCASE DESC, sourceKey"
                "RECENT", "ORDINAL_DESC" -> "ordinal DESC, sourceKey"
                else -> "ordinal ASC, sourceKey"
            }
            sql.append(orderClause)
            sql.append(" LIMIT ? OFFSET ?"); args += limit.coerceIn(1, 60); args += offset.coerceAtLeast(0)
        }
        return SimpleSQLiteQuery(sql.toString(), args.toTypedArray())
    }
}
