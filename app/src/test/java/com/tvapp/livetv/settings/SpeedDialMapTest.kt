package com.tvapp.livetv.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedDialMapTest {

    @Test
    fun assign_and_read_across_all_ten_digits() {
        val map = SpeedDialMap()
        SpeedDialMap.SLOT_ORDER.forEach { digit ->
            map.assign(digit, "key:$digit", "Channel $digit")
        }
        assertEquals(10, map.allEntries().size)
        assertEquals("Channel 0", map.entryFor(0)?.displayName)
        assertEquals(5, map.digitFor("key:5"))
    }

    @Test
    fun assign_same_channel_to_new_digit_clears_previous_digit() {
        val map = SpeedDialMap()
        map.assign(1, "iptv:10", "TRT 1")
        val cleared = map.assign(7, "iptv:10", "TRT 1")
        assertEquals(listOf(1), cleared)
        assertNull(map.entryFor(1))
        assertEquals("iptv:10", map.entryFor(7)?.sourceKey)
        assertEquals(7, map.digitFor("iptv:10"))
    }

    @Test
    fun invalid_digits_are_ignored_and_clear_removes_entry() {
        val map = SpeedDialMap()
        assertTrue(map.assign(-1, "iptv:1", "X").isEmpty())
        assertTrue(map.assign(10, "iptv:1", "X").isEmpty())
        assertTrue(map.allEntries().isEmpty())

        map.assign(3, "iptv:3", "ATV")
        assertTrue(map.clear(3))
        assertFalse(map.clear(3))
        assertNull(map.entryFor(3))
    }
}
