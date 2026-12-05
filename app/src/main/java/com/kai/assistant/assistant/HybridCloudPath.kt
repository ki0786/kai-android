package com.kai.assistant.assistant

import com.kai.assistant.tools.BRAIN_OFFLINE

/**
 * Chooses PC Tailscale bridge vs LAN kai-backend for unmatched chat.
 * Bridge wins whenever configured — LAN :8000 health must not block it.
 */
internal data class HybridChatOutcome(
    val reply: String,
    val offline: Boolean,
    val viaBridge: Boolean,
)

internal suspend fun resolveHybridChat(
    bridgeConfigured: Boolean,
    bridgeChat: suspend () -> BridgeChatResult,
    lanHealthy: suspend () -> Boolean,
    lanChat: suspend () -> LanChatResult,
): HybridChatOutcome {
    if (bridgeConfigured) {
        val pc = bridgeChat()
        if (pc.ok && pc.reply.isNotBlank()) {
            return HybridChatOutcome(reply = pc.reply, offline = false, viaBridge = true)
        }
        // Bridge configured but unreachable — fall through to LAN, then offline.
    }
    if (!lanHealthy()) {
        return HybridChatOutcome(reply = BRAIN_OFFLINE, offline = true, viaBridge = false)
    }
    val lan = lanChat()
    return HybridChatOutcome(
        reply = lan.reply,
        offline = lan.offline || !lan.ok,
        viaBridge = false,
    )
}

internal data class BridgeChatResult(val ok: Boolean, val reply: String)
internal data class LanChatResult(val ok: Boolean, val reply: String, val offline: Boolean)
