package com.kai.assistant.standalone

import kotlinx.coroutines.flow.Flow

/**
 * Shared brain contract for cloud Gemini and on-device LiteRT-LM.
 * Implementations must never log or return raw API keys.
 */
interface LlmBrain {
    val id: String

    suspend fun generate(request: BrainRequest): BrainResponse

    fun generateStream(request: BrainRequest): Flow<String> =
        kotlinx.coroutines.flow.flow { emit(generate(request).text) }

    suspend fun warmUp() {}

    suspend fun unload() {}

    fun isLoaded(): Boolean = true

    fun lastUsedMs(): Long = 0L
}

data class BrainMessage(
    val role: String,
    val text: String,
    val imageBase64: String? = null,
    val imageMime: String? = null,
)

data class BrainRequest(
    val messages: List<BrainMessage>,
    val model: String? = null,
    val systemInstruction: String? = null,
    val enableGoogleSearch: Boolean = false,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
)

data class BrainResponse(
    val text: String,
    val ok: Boolean,
    val error: String? = null,
    val model: String? = null,
    val grounded: Boolean = false,
    val offlineBadge: Boolean = false,
)

enum class BrainRouteMode {
    AUTO_HYBRID,
    LOCAL_ONLY,
    CLOUD_FIRST,
}

enum class BrainCapability {
    EVERYDAY_CHAT,
    WAKE_OR_PHONE_ACTION,
    MEMORY,
    LOCAL_SKILL,
    OFFLINE_CAMERA,
    ARENA_BUILD,
    SKILL_FORGE,
    GROUNDING_SEARCH,
    LIVE_EYE,
    COMPLEX_UI_AGENT,
}

data class BrainRouteDecision(
    val useLocal: Boolean,
    val useCloud: Boolean,
    val offlineBadge: Boolean,
    val reason: String,
)
