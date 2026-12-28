package dev.hearth

import kotlin.test.Test
import kotlin.test.assertEquals

class HearthConfigTest {
    @Test
    fun `websocket url is derived from the base url`() {
        assertEquals("ws://ha.local:8123/api/websocket", HearthConfig("http://ha.local:8123/", "t").websocketUrl)
        assertEquals("wss://ha.example.com/api/websocket", HearthConfig("https://ha.example.com", "t").websocketUrl)
    }
}
