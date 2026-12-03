package com.tvapp.livetv.web

import org.junit.Assert.assertEquals
import org.junit.Test

class IptvStreamHealthCheckerTest {
    @Test
    fun `classifyHttpProbeStatus treats 2xx responses as working and errors as broken`() {
        assertEquals(StreamHealthStatus.WORKING, classifyHttpProbeStatus(200))
        assertEquals(StreamHealthStatus.WORKING, classifyHttpProbeStatus(206))
        assertEquals(StreamHealthStatus.BROKEN, classifyHttpProbeStatus(403))
        assertEquals(StreamHealthStatus.BROKEN, classifyHttpProbeStatus(404))
        assertEquals(StreamHealthStatus.BROKEN, classifyHttpProbeStatus(500))
    }
}
