package io.github.qin_guan.hearth

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class HearthConfigTest {
    @Test
    fun `websocket url is derived from the base url`() {
        assertEquals("ws://ha.local:8123/api/websocket", HearthConfig("http://ha.local:8123/", "t").websocketUrl)
        assertEquals("wss://ha.example.com/api/websocket", HearthConfig("https://ha.example.com", "t").websocketUrl)
    }

    @Test
    fun `token is not printed`() {
        assertFalse("secret" in HearthConfig("http://ha.local", "secret").toString())
    }

    @Test
    fun `builder requires a token and unique app names`() {
        assertFailsWith<IllegalArgumentException> { hearth {} }
        assertFailsWith<IllegalArgumentException> {
            hearth {
                token = "t"
                app("a") {}
                app("a") {}
            }
        }
    }
}
