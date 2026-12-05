package com.kai.assistant.assistant

import com.kai.assistant.tools.BRAIN_OFFLINE
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * When the PC Tailscale bridge is configured, chat must not hard-fail on a down
 * LAN kai-backend (:8000) with BRAIN_OFFLINE before trying the bridge.
 */
class HybridCloudPathTest {

    @Test
    fun bridgePreferredEvenWhenLanBrainDown() = runBlocking {
        var lanPinged = false
        var lanChatted = false
        val outcome = resolveHybridChat(
            bridgeConfigured = true,
            bridgeChat = { BridgeChatResult(ok = true, reply = "PC says KGN books are on the phone") },
            lanHealthy = {
                lanPinged = true
                false
            },
            lanChat = {
                lanChatted = true
                LanChatResult(ok = false, reply = "should not run", offline = true)
            },
        )
        assertTrue(outcome.viaBridge)
        assertFalse(outcome.offline)
        assertEquals("PC says KGN books are on the phone", outcome.reply)
        assertFalse("LAN health must not gate a configured bridge", lanPinged)
        assertFalse(lanChatted)
    }

    @Test
    fun lanOfflineMessageOnlyWhenBridgeMissing() = runBlocking {
        val outcome = resolveHybridChat(
            bridgeConfigured = false,
            bridgeChat = { BridgeChatResult(ok = false, reply = "") },
            lanHealthy = { false },
            lanChat = { LanChatResult(ok = false, reply = "no", offline = true) },
        )
        assertFalse(outcome.viaBridge)
        assertTrue(outcome.offline)
        assertEquals(BRAIN_OFFLINE, outcome.reply)
        assertTrue(BRAIN_OFFLINE.contains("brain is offline"))
    }

    @Test
    fun bridgeFailureFallsBackToLan() = runBlocking {
        val outcome = resolveHybridChat(
            bridgeConfigured = true,
            bridgeChat = { BridgeChatResult(ok = false, reply = "unreachable") },
            lanHealthy = { true },
            lanChat = { LanChatResult(ok = true, reply = "LAN reply", offline = false) },
        )
        assertFalse(outcome.viaBridge)
        assertFalse(outcome.offline)
        assertEquals("LAN reply", outcome.reply)
    }

    @Test
    fun bridgeFailureAndLanDownYieldsOffline() = runBlocking {
        val outcome = resolveHybridChat(
            bridgeConfigured = true,
            bridgeChat = { BridgeChatResult(ok = false, reply = "") },
            lanHealthy = { false },
            lanChat = { error("lan must not chat") },
        )
        assertTrue(outcome.offline)
        assertEquals(BRAIN_OFFLINE, outcome.reply)
    }
}
