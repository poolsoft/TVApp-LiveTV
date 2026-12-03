package com.tvapp.livetv.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "iptv_channel_health")
data class IptvChannelHealthEntity(
    @PrimaryKey val sourceKey: String,
    val status: Int,
    val detail: String = "",
    val checkedAt: Long = 0L,
) {
    companion object {
        const val STATUS_UNKNOWN = 0
        const val STATUS_WORKING = 1
        const val STATUS_BROKEN = 2
        const val STATUS_TIMEOUT = 3
    }
}
