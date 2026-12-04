package com.tvapp.livetv.main

import com.tvapp.livetv.model.LiveChannel
import com.tvapp.livetv.settings.ChannelSourceFilter
import com.tvapp.livetv.settings.NormalListFilterOptions
import org.junit.Assert.assertEquals
import org.junit.Test

class NormalListFilterRulesTest {
    private fun channel(
        key: String,
        name: String,
        source: LiveChannel.Source = LiveChannel.Source.TIF,
        serviceType: String? = "SERVICE_TYPE_AUDIO_VIDEO",
        encrypted: Boolean = false,
        locked: Boolean = false,
    ) = LiveChannel(
        id = key.hashCode().toLong(),
        sourceKey = key,
        inputId = if (source == LiveChannel.Source.IPTV) "iptv:1" else "tif:1",
        displayNumber = "1",
        displayName = name,
        uri = "http://example.com/$key",
        serviceType = serviceType,
        locked = locked,
        encrypted = encrypted,
        source = source,
        inMainList = true,
    )

    private val sample = listOf(
        channel("sat-free", "TRT 1"),
        channel("sat-enc", "Belgesel HD", encrypted = true),
        channel("sat-radio", "TRT FM", serviceType = "SERVICE_TYPE_AUDIO"),
        channel("iptv-ok", "IPTV Haber", source = LiveChannel.Source.IPTV),
        channel("iptv-broken", "IPTV Bozuk", source = LiveChannel.Source.IPTV),
        channel("sat-locked", "Kilitli Kanal", locked = true),
    )

    @Test
    fun `hideRadio hides radio in ALL mode but keeps RADIO mode intact`() {
        val allFiltered = ChannelListRules.normalPanelChannels(
            channels = sample,
            sourceFilter = ChannelSourceFilter.ALL,
            favoriteFilter = false,
            normalizedQuery = "",
            alphabetLetter = null,
            options = NormalListFilterOptions(hideRadio = true),
        )
        assertEquals(listOf("sat-free", "sat-enc", "iptv-ok", "iptv-broken", "sat-locked"), allFiltered.map { it.sourceKey })

        val radioMode = ChannelListRules.normalPanelChannels(
            channels = sample,
            sourceFilter = ChannelSourceFilter.RADIO,
            favoriteFilter = false,
            normalizedQuery = "",
            alphabetLetter = null,
            options = NormalListFilterOptions(hideRadio = true),
        )
        assertEquals(listOf("sat-radio"), radioMode.map { it.sourceKey })
    }

    @Test
    fun `onlyFree and onlyEncrypted filter by encryption state`() {
        val freeOnly = ChannelListRules.normalPanelChannels(
            channels = sample,
            sourceFilter = ChannelSourceFilter.ALL,
            favoriteFilter = false,
            normalizedQuery = "",
            alphabetLetter = null,
            options = NormalListFilterOptions(onlyFree = true),
        )
        assertEquals(listOf("sat-free", "sat-radio", "iptv-ok", "iptv-broken", "sat-locked"), freeOnly.map { it.sourceKey })

        val encryptedOnly = ChannelListRules.normalPanelChannels(
            channels = sample,
            sourceFilter = ChannelSourceFilter.ALL,
            favoriteFilter = false,
            normalizedQuery = "",
            alphabetLetter = null,
            options = NormalListFilterOptions(onlyEncrypted = true),
        )
        assertEquals(listOf("sat-enc"), encryptedOnly.map { it.sourceKey })
    }

    @Test
    fun `hideBrokenIptv and hideLocked filter broken IPTV and locked channels`() {
        val filtered = ChannelListRules.normalPanelChannels(
            channels = sample,
            sourceFilter = ChannelSourceFilter.ALL,
            favoriteFilter = false,
            normalizedQuery = "",
            alphabetLetter = null,
            options = NormalListFilterOptions(hideBrokenIptv = true, hideLocked = true),
            brokenKeys = setOf("iptv-broken"),
            lockedKeys = setOf("sat-enc"),
        )
        assertEquals(listOf("sat-free", "sat-radio", "iptv-ok"), filtered.map { it.sourceKey })
    }
}
