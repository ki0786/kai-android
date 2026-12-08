package com.kai.assistant.voice.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveEyeProtocolTest {
    @Test
    fun websocketUrlRequiresKey() {
        try {
            LiveEyeProtocol.websocketUrl("  ")
            org.junit.Assert.fail("expected")
        } catch (_: IllegalArgumentException) {
        }
        val url = LiveEyeProtocol.websocketUrl("test-key-value")
        assertTrue(url.startsWith("wss://"))
        assertTrue(url.contains("key=test-key-value"))
    }

    @Test
    fun setupMessageIncludesBargeInConfig() {
        val raw = LiveEyeProtocol.setupMessage("gemini-2.0-flash-live-001")
        assertTrue(raw.contains("\"setup\""))
        assertTrue(raw.contains("models/gemini-2.0-flash-live-001"))
        assertTrue(raw.contains("START_OF_ACTIVITY_INTERRUPTS"))
        assertFalse(raw.contains("AIza"))
    }

    @Test
    fun clientTextTurnShape() {
        val raw = LiveEyeProtocol.clientTextTurn("hello")
        assertTrue(raw.contains("clientContent"))
        assertTrue(raw.contains("hello"))
        assertTrue(raw.contains("turnComplete"))
    }

    @Test
    fun parseSetupCompleteAndServerContent() {
        assertEquals(
            LiveEyeServerEvent.SetupComplete,
            LiveEyeProtocol.parseServerEvent("""{"setupComplete":{}}"""),
        )
        val content = LiveEyeProtocol.parseServerEvent(
            """
            {"serverContent":{"modelTurn":{"parts":[{"text":"hi"}]},"interrupted":true,"turnComplete":false}}
            """.trimIndent(),
        )
        assertTrue(content is LiveEyeServerEvent.ServerContent)
        val sc = content as LiveEyeServerEvent.ServerContent
        assertEquals("hi", sc.text)
        assertTrue(sc.interrupted)
    }

    @Test
    fun sanitizeStripsKeyShapes() {
        val cleaned = LiveEyeProtocol.sanitize("fail key=AIzaSyDummyKeyValue1234567890 abc")
        assertFalse(cleaned.contains("AIzaSyDummy"))
        assertTrue(cleaned.contains("AIza***") || cleaned.contains("key=***"))
    }
}
