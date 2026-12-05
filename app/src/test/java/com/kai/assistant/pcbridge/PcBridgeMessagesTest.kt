package com.kai.assistant.pcbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcBridgeMessagesTest {

    @Test
    fun stripsSystemRoleForPcChatApi() {
        val filtered = bridgeCompatibleMessages(
            listOf(
                "system" to "You are KAI.",
                "user" to "What is KGN?",
                "assistant" to "KGN Furniture.",
                "user" to "Say OK",
                "tool" to "ignore me",
                "SYSTEM" to "also ignore",
            ),
        )
        assertEquals(
            listOf(
                "user" to "What is KGN?",
                "assistant" to "KGN Furniture.",
                "user" to "Say OK",
            ),
            filtered,
        )
    }

    @Test
    fun dropsBlankAndTruncates() {
        val filtered = bridgeCompatibleMessages(
            listOf(
                "user" to "   ",
                "user" to "x".repeat(25_000),
            ),
            maxContent = 100,
        )
        assertEquals(1, filtered.size)
        assertEquals(100, filtered[0].second.length)
    }

    @Test
    fun jsonOnlyRoleAndContent() {
        val json = bridgeCompatibleMessagesJson(
            listOf("system" to "nope", "user" to "hi"),
        )
        assertEquals(1, json.length())
        val obj = json.getJSONObject(0)
        assertEquals("user", obj.getString("role"))
        assertEquals("hi", obj.getString("content"))
        assertEquals(2, obj.length())
        assertTrue(obj.keys().asSequence().toSet() == setOf("role", "content"))
    }
}
