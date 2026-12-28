package io.github.qin_guan.hearth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class EnvironmentTest {
    private fun configure(vararg env: Pair<String, String>): HearthBuilder =
        HearthBuilder().apply { fromEnvironment(mapOf(*env)) }

    private fun HearthBuilder.websocketUrl() = HearthConfig(url, token, websocketPath, insecureTls).websocketUrl

    @Test
    fun `the supervisor token wins and selects the proxy`() {
        val builder = configure("SUPERVISOR_TOKEN" to "s", "HA_URL" to "http://other", "HA_TOKEN" to "t")
        assertEquals("s", builder.token)
        assertEquals("http://supervisor/core", builder.url)
        assertEquals("ws://supervisor/core/websocket", builder.websocketUrl())
    }

    @Test
    fun `hearth variables take precedence over generic and NetDaemon ones`() {
        val builder = configure(
            "HEARTH_URL" to "https://ha.example.com",
            "HA_URL" to "http://ignored",
            "HA_TOKEN" to "ha",
            "HEARTH_TOKEN" to "hearth",
            "HomeAssistant__Host" to "ignored",
            "HomeAssistant__Token" to "ignored",
        )
        assertEquals("hearth", builder.token)
        assertEquals("wss://ha.example.com/api/websocket", builder.websocketUrl())
    }

    @Test
    fun `NetDaemon variables build the url`() {
        val builder = configure(
            "HomeAssistant__Host" to "ha.local",
            "HomeAssistant__Port" to "443",
            "HomeAssistant__Ssl" to "True",
            "HomeAssistant__Token" to "nd",
            "HomeAssistant__WebsocketPath" to "core/websocket",
            "HomeAssistant__InsecureBypassCertificateErrors" to "true",
        )
        assertEquals("nd", builder.token)
        assertEquals("https://ha.local:443", builder.url)
        assertEquals("/core/websocket", builder.websocketPath)
        assertEquals(true, builder.insecureTls)
    }

    @Test
    fun `NetDaemon defaults fill the gaps`() {
        assertEquals("http://localhost:8124", configure("HomeAssistant__Port" to "8124").url)
        assertEquals("http://[fe80::1]:8123", configure("HomeAssistant__Host" to "fe80::1").url)
    }

    @Test
    fun `unset and blank variables leave the builder alone`() {
        val builder = configure("HA_TOKEN" to "", "SUPERVISOR_TOKEN" to " ")
        assertEquals("http://homeassistant.local:8123", builder.url)
        assertEquals("", builder.token)
        assertEquals("/api/websocket", builder.websocketPath)
        assertFalse(builder.insecureTls)
    }

    @Test
    fun `a port that is not a number is rejected`() {
        assertFailsWith<IllegalArgumentException> { configure("HomeAssistant__Port" to "x") }
    }
}
