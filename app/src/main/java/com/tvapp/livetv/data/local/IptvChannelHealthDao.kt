package com.tvapp.livetv.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface IptvChannelHealthDao {
    @Query("SELECT * FROM iptv_channel_health")
    suspend fun getAll(): List<IptvChannelHealthEntity>

    @Upsert
    suspend fun upsert(entity: IptvChannelHealthEntity)

    @Upsert
    suspend fun upsertAll(entities: List<IptvChannelHealthEntity>)

    @Query("DELETE FROM iptv_channel_health WHERE sourceKey IN (:sourceKeys)")
    suspend fun deleteByKeys(sourceKeys: List<String>)
}
