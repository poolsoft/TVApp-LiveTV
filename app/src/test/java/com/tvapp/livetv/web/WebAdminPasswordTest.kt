package com.tvapp.livetv.web

import com.tvapp.livetv.settings.WebAdminPreferencesStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL

class WebAdminPasswordTest {

    @Test
    fun hashPassword_isDeterministicAndSaltSensitive() {
        val h1 = WebAdminPreferencesStore.hashPassword("salt1", "secret123")
        val h2 = WebAdminPreferencesStore.hashPassword("salt1", "secret123")
        val h3 = WebAdminPreferencesStore.hashPassword("salt2", "secret123")
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
    }

    @Test
    fun serverPair_acceptsBothAutoPairingCodeAndSecondaryPassword() {
        val server = IptvWebServer(
            address = InetAddress.getLoopbackAddress(),
            page = "<html></html>",
            secondaryCodeVerifier = { it == "kalici-sifre" },
            api = { _, _ -> WebReply(200) },
        )
        server.start()
        try {
            fun pair(code: String): Pair<Int, String> {
                val conn = (URL("${server.url}/pair").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
                conn.outputStream.use {
                    it.write(JSONObject().put("code", code).toString().toByteArray(Charsets.UTF_8))
                }
                val status = conn.responseCode
                val body = (if (status < 400) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                conn.disconnect()
                return status to body
            }

            val (autoStatus, autoBody) = pair(server.pairingCode)
            assertEquals(200, autoStatus)
            assertTrue(JSONObject(autoBody).getString("token").isNotBlank())

            val (permStatus, permBody) = pair("kalici-sifre")
            assertEquals(200, permStatus)
            assertTrue(JSONObject(permBody).getString("token").isNotBlank())

            val (badStatus, _) = pair("yanlis")
            assertEquals(401, badStatus)
        } finally {
            server.close()
        }
    }
}
