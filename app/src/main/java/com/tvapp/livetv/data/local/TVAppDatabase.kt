package com.tvapp.livetv.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.concurrent.Executor
import java.util.concurrent.Executors

@Database(
    entities = [
        UserChannelEntity::class,
        ChannelGroupEntity::class,
        IptvSourceEntity::class,
        IptvChannelEntity::class,
        IptvChannelStagingEntity::class,
        IptvChannelSearchEntity::class,
        XmlTvProgramEntity::class,
        XmlTvSourceEntity::class,
        XtreamEpgProgramEntity::class,
        VodMetadataEntity::class,
        VodTmdbEntity::class,
        IptvChannelHealthEntity::class,
    ],
    version = 34,
    exportSchema = true,
)
abstract class TVAppDatabase : RoomDatabase() {
    abstract fun channelDao(): ChannelDao
    abstract fun iptvDao(): IptvDao
    abstract fun xmlTvDao(): XmlTvDao
    abstract fun xtreamEpgDao(): XtreamEpgDao
    abstract fun vodDao(): VodDao
    abstract fun vodTmdbDao(): VodTmdbDao
    abstract fun iptvChannelHealthDao(): IptvChannelHealthDao

    companion object {
        @Volatile
        private var instance: TVAppDatabase? = null

        /**
         * Okuma sorgulari varsayilan olarak yazma transaction'lariyla ayni paylasilan
         * havuza düser (Room 2.8 `Builder.build()`: `queryExecutor` ayrica verilmemisse
         * `transactionExecutor` ile birlikte `ArchTaskExecutor.getIOThreadExecutor()`
         * kullaniyor). Uzun ice aktarma transaction'lari (saha loglarinda XMLTV kaynagi
         * basina 6-19 sn) o havuzda saniyelerce iplik tutuyor, siraya giren EPG ve kanal
         * listesi okumalari da bekliyordu.
         *
         * WAL acik oldugu icin okumalar yazma kilidini beklemeden ayri ipliklerde
         * calisabilir; bu yuzden okumalar kucuk bir ayri havuza alindi. Yazma
         * transaction'lari bilincli olarak varsayilan sirali executor'da biraki
         * (yazmalar sirali kalir, SQLITE_BUSY riski eklenmez).
         */
        private val roomReadExecutor: Executor by lazy {
            Executors.newFixedThreadPool(READ_EXECUTOR_THREADS) { runnable ->
                Thread(runnable, "TVApp-room-read").apply { isDaemon = true }
            }
        }

        /** EPG simdilik/sonraki ve kanal listesi okumalari icin ayrik okuma iplik sayisi. */
        private const val READ_EXECUTOR_THREADS = 2

        fun getInstance(context: Context): TVAppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                TVAppDatabase::class.java,
                "tv-app.db",
            ).addMigrations(
                MIGRATION_1_2,
                MIGRATION_2_3,
                MIGRATION_3_4,
                MIGRATION_4_5,
                MIGRATION_5_6,
                MIGRATION_6_7,
                MIGRATION_7_8,
                MIGRATION_8_9,
                MIGRATION_9_10,
                MIGRATION_10_11,
                MIGRATION_11_12,
                MIGRATION_12_13,
                MIGRATION_13_14,
                MIGRATION_14_15,
                MIGRATION_15_16,
                MIGRATION_16_17,
                MIGRATION_17_18,
                MIGRATION_18_19,
                MIGRATION_19_20,
                MIGRATION_20_21,
                MIGRATION_21_22,
                MIGRATION_22_23,
                MIGRATION_23_24,
                MIGRATION_25_24,
                MIGRATION_24_26,
                MIGRATION_25_26,
                MIGRATION_26_27,
                MIGRATION_27_28,
                MIGRATION_28_29,
                MIGRATION_29_30,
                MIGRATION_30_31,
                MIGRATION_31_32,
                MIGRATION_32_33,
                MIGRATION_33_34,
            )
                .addCallback(IPTV_SEARCH_CALLBACK)
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .setQueryExecutor(roomReadExecutor)
                .build()
                .also { instance = it }
        }

        internal val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `iptv_channel_health` (" +
                        "`sourceKey` TEXT NOT NULL, " +
                        "`status` INTEGER NOT NULL, " +
                        "`detail` TEXT NOT NULL, " +
                        "`checkedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sourceKey`)" +
                        ")",
                )
            }
        }

        internal val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_channel_staging ADD COLUMN alternativeStreamsJson TEXT")
                db.execSQL("ALTER TABLE iptv_channels ADD COLUMN alternativeStreamsJson TEXT")
            }
        }

        internal val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `vod_tmdb_cache` (" +
                        "`sourceKey` TEXT NOT NULL, " +
                        "`tmdbId` INTEGER NOT NULL, " +
                        "`title` TEXT NOT NULL, " +
                        "`originalTitle` TEXT, " +
                        "`overview` TEXT, " +
                        "`posterUrl` TEXT, " +
                        "`backdropUrl` TEXT, " +
                        "`rating` REAL NOT NULL, " +
                        "`releaseYear` TEXT, " +
                        "`genres` TEXT, " +
                        "`updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sourceKey`)" +
                        ")"
                )
            }
        }

        internal val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_channels ADD COLUMN removeLiveOverlap INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_channels ADD COLUMN origin TEXT")
                db.execSQL("ALTER TABLE iptv_channel_staging ADD COLUMN origin TEXT")
                for (column in listOf("defaultUserAgent", "defaultReferrer", "defaultOrigin")) {
                    db.execSQL("ALTER TABLE iptv_sources ADD COLUMN $column TEXT")
                }
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN maximumConnections INTEGER")
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN reportedMaximumConnections INTEGER")
            }
        }

        internal val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN liveReconnectLeadMillis INTEGER NOT NULL DEFAULT 3000")
            }
        }

        internal val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN continuousLiveReconnect INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS vod_metadata (sourceKey TEXT NOT NULL PRIMARY KEY, sourceId INTEGER NOT NULL, kind TEXT NOT NULL, providerId TEXT NOT NULL, parentKey TEXT, seasonNumber INTEGER, episodeNumber INTEGER, name TEXT NOT NULL, logoUrl TEXT, category TEXT, description TEXT, durationMillis INTEGER, streamUrl TEXT, updatedAt INTEGER NOT NULL, FOREIGN KEY(sourceId) REFERENCES iptv_sources(id) ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_vod_metadata_sourceId_kind_name ON vod_metadata(sourceId,kind,name)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_vod_metadata_parentKey_seasonNumber_episodeNumber ON vod_metadata(parentKey,seasonNumber,episodeNumber)")
            }
        }

        internal val MIGRATION_24_26 = object : Migration(24, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN liveBufferSeconds INTEGER")
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN vodBufferSeconds INTEGER")
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN maximumVideoHeight INTEGER")
                db.execSQL("ALTER TABLE iptv_sources ADD COLUMN automaticRecovery INTEGER")
            }
        }

        // Version 25 belonged to the removed remote-editor experiment, not playback profiles.
        internal val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MIGRATION_25_24.migrate(db)
                MIGRATION_24_26.migrate(db)
            }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `iptv_sources` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `location` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `enabled` INTEGER NOT NULL, " +
                        "`lastUpdatedAt` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_iptv_sources_location` " +
                        "ON `iptv_sources` (`location`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `iptv_channels` (" +
                        "`sourceKey` TEXT NOT NULL, `sourceId` INTEGER NOT NULL, " +
                        "`tvgId` TEXT, `tvgName` TEXT, `displayName` TEXT NOT NULL, " +
                        "`streamUrl` TEXT NOT NULL, `logoUrl` TEXT, `groupTitle` TEXT, " +
                        "`userAgent` TEXT, `referrer` TEXT, `originalIndex` INTEGER NOT NULL, " +
                        "`lastSeenAt` INTEGER NOT NULL, PRIMARY KEY(`sourceKey`), " +
                        "FOREIGN KEY(`sourceId`) REFERENCES `iptv_sources`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_sourceId` " +
                        "ON `iptv_channels` (`sourceId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_originalIndex` " +
                        "ON `iptv_channels` (`originalIndex`)",
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `iptv_channels` " +
                        "ADD COLUMN `selected` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_selected` " +
                        "ON `iptv_channels` (`selected`)",
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_sourceId_originalIndex` " +
                        "ON `iptv_channels` (`sourceId`, `originalIndex`)",
                )
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `iptv_channels` " +
                        "ADD COLUMN `contentType` TEXT NOT NULL DEFAULT 'LIVE'",
                )
                db.execSQL(
                    "UPDATE `iptv_channels` SET `contentType` = 'VOD' WHERE " +
                        "LOWER(`streamUrl` || ' ' || COALESCE(`groupTitle`, '')) LIKE '%.mp4%' OR " +
                        "LOWER(`streamUrl` || ' ' || COALESCE(`groupTitle`, '')) LIKE '%.mkv%' OR " +
                        "LOWER(`streamUrl` || ' ' || COALESCE(`groupTitle`, '')) LIKE '%/movie/%' OR " +
                        "LOWER(`streamUrl` || ' ' || COALESCE(`groupTitle`, '')) LIKE '%/series/%' OR " +
                        "LOWER(`streamUrl` || ' ' || COALESCE(`groupTitle`, '')) LIKE '%/vod/%'",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_sourceId_contentType_originalIndex` " +
                        "ON `iptv_channels` (`sourceId`, `contentType`, `originalIndex`)",
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `xmltv_programs` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`channelId` TEXT NOT NULL, `channelName` TEXT NOT NULL, " +
                        "`normalizedChannelId` TEXT NOT NULL, " +
                        "`normalizedChannelName` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`startTimeMillis` INTEGER NOT NULL, `endTimeMillis` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_xmltv_programs_normalizedChannelId_startTimeMillis_endTimeMillis` " +
                        "ON `xmltv_programs` (`normalizedChannelId`, `startTimeMillis`, `endTimeMillis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_xmltv_programs_normalizedChannelName_startTimeMillis_endTimeMillis` " +
                        "ON `xmltv_programs` (`normalizedChannelName`, `startTimeMillis`, `endTimeMillis`)",
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `xmltv_programs` " +
                        "ADD COLUMN `description` TEXT NOT NULL DEFAULT ''",
                )
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `iptv_channels` ADD COLUMN `subtitleUrl` TEXT",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_contentType_groupTitle_originalIndex` " +
                        "ON `iptv_channels` (`sourceId`, `contentType`, `groupTitle`, `originalIndex`)",
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `iptv_sources` ADD COLUMN `serverUrl` TEXT")
                db.execSQL("ALTER TABLE `iptv_sources` ADD COLUMN `username` TEXT")
                db.execSQL("ALTER TABLE `iptv_sources` ADD COLUMN `password` TEXT")
                db.execSQL("ALTER TABLE `iptv_sources` ADD COLUMN `macAddress` TEXT")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `xtream_epg_programs` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`channelId` TEXT NOT NULL, `channelName` TEXT NOT NULL, " +
                        "`normalizedChannelId` TEXT NOT NULL, " +
                        "`normalizedChannelName` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                        "`description` TEXT NOT NULL, " +
                        "`startTimeMillis` INTEGER NOT NULL, `endTimeMillis` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_xtream_epg_programs_normalizedChannelId_startTimeMillis_endTimeMillis` " +
                        "ON `xtream_epg_programs` " +
                        "(`normalizedChannelId`, `startTimeMillis`, `endTimeMillis`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_xtream_epg_programs_normalizedChannelName_startTimeMillis_endTimeMillis` " +
                        "ON `xtream_epg_programs` " +
                        "(`normalizedChannelName`, `startTimeMillis`, `endTimeMillis`)",
                )
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `xmltv_sources` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`name` TEXT NOT NULL, `location` TEXT NOT NULL, " +
                        "`kind` TEXT NOT NULL, `lastUpdatedAt` INTEGER NOT NULL)",
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_xmltv_sources_location` " +
                        "ON `xmltv_sources` (`location`)",
                )
                db.execSQL(
                    "ALTER TABLE `xmltv_programs` ADD COLUMN `sourceId` INTEGER NOT NULL DEFAULT 0",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_xmltv_programs_sourceId` " +
                        "ON `xmltv_programs` (`sourceId`)",
                )
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `user_channels` ADD COLUMN `epgIdOverride` TEXT")
                db.execSQL("ALTER TABLE `user_channels` ADD COLUMN `epgSourceIdOverride` INTEGER")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `xmltv_sources` " +
                        "ADD COLUMN `enabled` INTEGER NOT NULL DEFAULT 1",
                )
                db.execSQL("ALTER TABLE `xmltv_sources` ADD COLUMN `lastError` TEXT")
            }
        }

        internal val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `iptv_channel_search` USING FTS4(" +
                        "`sourceKey` TEXT NOT NULL, `displayName` TEXT NOT NULL, " +
                        "`tvgName` TEXT NOT NULL, `groupTitle` TEXT NOT NULL, " +
                        "tokenize=unicode61 `remove_diacritics=2`, notindexed=`sourceKey`)",
                )
                db.execSQL(
                    "INSERT INTO `iptv_channel_search` " +
                        "(`sourceKey`, `displayName`, `tvgName`, `groupTitle`) " +
                        "SELECT `sourceKey`, `displayName`, COALESCE(`tvgName`, ''), " +
                        "COALESCE(`groupTitle`, '') FROM `iptv_channels`",
                )
                createIptvSearchTriggers(db)
            }
        }

        internal val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `iptv_channels` " +
                        "ADD COLUMN `matchKey` TEXT NOT NULL DEFAULT ''",
                )
                db.execSQL(
                    "UPDATE `iptv_channels` SET `matchKey` = " +
                        "LOWER(TRIM(COALESCE(`groupTitle`, ''))) || '|' || " +
                        "LOWER(TRIM(`displayName`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_sourceId_matchKey` " +
                        "ON `iptv_channels` (`sourceId`, `matchKey`)",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `iptv_channel_staging` (" +
                        "`sessionId` TEXT NOT NULL, `originalIndex` INTEGER NOT NULL, " +
                        "`identityHash` TEXT NOT NULL, `resolvedSourceKey` TEXT, " +
                        "`tvgId` TEXT, `tvgName` TEXT, " +
                        "`displayName` TEXT NOT NULL, `streamUrl` TEXT NOT NULL, " +
                        "`logoUrl` TEXT, `groupTitle` TEXT, `userAgent` TEXT, " +
                        "`referrer` TEXT, `subtitleUrl` TEXT, `contentType` TEXT NOT NULL, " +
                        "`matchKey` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sessionId`, `originalIndex`))",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channel_staging_sessionId` " +
                        "ON `iptv_channel_staging` (`sessionId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channel_staging_createdAt` " +
                        "ON `iptv_channel_staging` (`createdAt`)",
                )
            }
        }

        internal val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `iptv_channels` ADD COLUMN `catchUpMode` TEXT")
                db.execSQL("ALTER TABLE `iptv_channels` ADD COLUMN `catchUpSource` TEXT")
                db.execSQL("ALTER TABLE `iptv_channels` ADD COLUMN `catchUpDays` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `iptv_channel_staging` ADD COLUMN `catchUpMode` TEXT")
                db.execSQL("ALTER TABLE `iptv_channel_staging` ADD COLUMN `catchUpSource` TEXT")
                db.execSQL("ALTER TABLE `iptv_channel_staging` ADD COLUMN `catchUpDays` INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channel_staging_sessionId_resolvedSourceKey` " +
                        "ON `iptv_channel_staging` (`sessionId`, `resolvedSourceKey`)",
                )
            }
        }

        internal val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_iptv_channels_sourceId_tvgId` " +
                        "ON `iptv_channels` (`sourceId`, `tvgId`)",
                )
            }
        }

        internal val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channels_sourceId`")
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channels_originalIndex`")
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channels_sourceId_originalIndex`")
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channel_staging_sessionId`")
                db.execSQL("DROP INDEX IF EXISTS `index_xmltv_programs_sourceId`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_originalIndex_sourceKey` " +
                        "ON `iptv_channels` (`sourceId`, `originalIndex`, `sourceKey`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_selected_originalIndex_sourceKey` " +
                        "ON `iptv_channels` " +
                        "(`sourceId`, `selected`, `originalIndex`, `sourceKey`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_groupTitle_originalIndex_sourceKey` " +
                        "ON `iptv_channels` " +
                        "(`sourceId`, `groupTitle`, `originalIndex`, `sourceKey`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_xmltv_programs_sourceId_channelId_channelName` " +
                        "ON `xmltv_programs` (`sourceId`, `channelId`, `channelName`)",
                )
            }
        }

        internal val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `user_channels` " +
                        "ADD COLUMN `playbackEngineOverride` TEXT",
                )
            }
        }

        internal val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE `iptv_channel_staging` " +
                        "ADD COLUMN `selected` INTEGER NOT NULL DEFAULT 0",
                )
            }
        }

        internal val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                dropIptvSearchTriggers(db)
                db.execSQL("DELETE FROM `iptv_channel_search`")
                db.execSQL(
                    "INSERT INTO `iptv_channel_search` " +
                        "(`rowid`, `sourceKey`, `displayName`, `tvgName`, `groupTitle`) " +
                        "SELECT `rowid`, `sourceKey`, `displayName`, COALESCE(`tvgName`, ''), " +
                        "COALESCE(`groupTitle`, '') FROM `iptv_channels`",
                )
                createIptvSearchTriggers(db)
            }
        }

        internal val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Covers the VOD home queries that filter by contentType and sort
                // by displayName / groupTitle: turns full table scans into
                // index searches on large (15k+) catalogs.
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_contentType_displayName` " +
                        "ON `iptv_channels` (`contentType`, `displayName`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_contentType_groupTitle` " +
                        "ON `iptv_channels` (`contentType`, `groupTitle`)",
                )
            }
        }

        /** Rollback of the REMOTEEDIT experiment (DB v25 → v24): drops the
         *  paired_devices registry and the user_channels.revision column.
         *  Non-destructive: all user data (custom order/number/name, favorite,
         *  hidden, groups, IPTV sources) survives the downgrade via the
         *  table-rebuild dance SQLite requires for DROP COLUMN. */
        internal val MIGRATION_25_24 = object : Migration(25, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_paired_devices_tokenHash`")
                db.execSQL("DROP TABLE IF EXISTS `paired_devices`")
                db.execSQL(
                    "CREATE TABLE `_new_user_channels` (" +
                        "`sourceKey` TEXT NOT NULL, " +
                        "`sourceType` TEXT NOT NULL, " +
                        "`originalDisplayNumber` TEXT NOT NULL, " +
                        "`lastKnownName` TEXT NOT NULL, " +
                        "`customNumber` INTEGER, " +
                        "`customName` TEXT, " +
                        "`sortOrder` INTEGER NOT NULL, " +
                        "`favorite` INTEGER NOT NULL, " +
                        "`hidden` INTEGER NOT NULL, " +
                        "`groupId` INTEGER, " +
                        "`epgIdOverride` TEXT, " +
                        "`epgSourceIdOverride` INTEGER, " +
                        "`playbackEngineOverride` TEXT, " +
                        "`lastSeenAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`sourceKey`), " +
                        "FOREIGN KEY(`groupId`) REFERENCES `channel_groups`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE SET NULL )",
                )
                db.execSQL(
                    "INSERT INTO `_new_user_channels` (" +
                        "`sourceKey`, `sourceType`, `originalDisplayNumber`, `lastKnownName`, " +
                        "`customNumber`, `customName`, `sortOrder`, `favorite`, `hidden`, " +
                        "`groupId`, `epgIdOverride`, `epgSourceIdOverride`, " +
                        "`playbackEngineOverride`, `lastSeenAt`) " +
                        "SELECT `sourceKey`, `sourceType`, `originalDisplayNumber`, `lastKnownName`, " +
                        "`customNumber`, `customName`, `sortOrder`, `favorite`, `hidden`, " +
                        "`groupId`, `epgIdOverride`, `epgSourceIdOverride`, " +
                        "`playbackEngineOverride`, `lastSeenAt` FROM `user_channels`",
                )
                db.execSQL("DROP TABLE `user_channels`")
                db.execSQL("ALTER TABLE `_new_user_channels` RENAME TO `user_channels`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_channels_groupId` " +
                        "ON `user_channels` (`groupId`)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_user_channels_sortOrder` " +
                        "ON `user_channels` (`sortOrder`)",
                )
            }
        }

        internal val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channels_sourceId_tvgId`")
                db.execSQL("DROP INDEX IF EXISTS `index_iptv_channels_sourceId_matchKey`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_tvgId_selected_originalIndex` " +
                        "ON `iptv_channels` " +
                        "(`sourceId`, `tvgId`, `selected` DESC, `originalIndex` ASC)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channels_sourceId_matchKey_selected_originalIndex` " +
                        "ON `iptv_channels` " +
                        "(`sourceId`, `matchKey`, `selected` DESC, `originalIndex` ASC)",
                )
                db.execSQL(
                    "DROP INDEX IF EXISTS " +
                        "`index_iptv_channel_staging_sessionId_resolvedSourceKey`",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS " +
                        "`index_iptv_channel_staging_sessionId_resolvedSourceKey_originalIndex` " +
                        "ON `iptv_channel_staging` " +
                        "(`sessionId`, `resolvedSourceKey`, `originalIndex`)",
                )
            }
        }

        internal val IPTV_SEARCH_CALLBACK = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                createIptvSearchTriggers(db)
            }

            override fun onOpen(db: SupportSQLiteDatabase) {
                createIptvSearchTriggers(db)
            }
        }

        private fun createIptvSearchTriggers(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `iptv_channel_search_insert` " +
                    "AFTER INSERT ON `iptv_channels` BEGIN " +
                    "INSERT INTO `iptv_channel_search` " +
                    "(`rowid`, `sourceKey`, `displayName`, `tvgName`, `groupTitle`) VALUES " +
                    "(new.`rowid`, new.`sourceKey`, new.`displayName`, COALESCE(new.`tvgName`, ''), " +
                    "COALESCE(new.`groupTitle`, '')); END",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `iptv_channel_search_delete` " +
                    "AFTER DELETE ON `iptv_channels` BEGIN " +
                    "DELETE FROM `iptv_channel_search` WHERE `rowid` = old.`rowid`; END",
            )
            db.execSQL(
                "CREATE TRIGGER IF NOT EXISTS `iptv_channel_search_update` " +
                    "AFTER UPDATE OF `sourceKey`, `displayName`, `tvgName`, `groupTitle` " +
                    "ON `iptv_channels` BEGIN " +
                    "DELETE FROM `iptv_channel_search` WHERE `rowid` = old.`rowid`; " +
                    "INSERT INTO `iptv_channel_search` " +
                    "(`rowid`, `sourceKey`, `displayName`, `tvgName`, `groupTitle`) VALUES " +
                    "(new.`rowid`, new.`sourceKey`, new.`displayName`, COALESCE(new.`tvgName`, ''), " +
                    "COALESCE(new.`groupTitle`, '')); END",
            )
        }

        private fun dropIptvSearchTriggers(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TRIGGER IF EXISTS `iptv_channel_search_insert`")
            db.execSQL("DROP TRIGGER IF EXISTS `iptv_channel_search_delete`")
            db.execSQL("DROP TRIGGER IF EXISTS `iptv_channel_search_update`")
        }
    }
}
