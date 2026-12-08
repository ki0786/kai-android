package com.kai.assistant.standalone

/**
 * Routes everyday work to local LiteRT and escalates cloud-only capabilities to Gemini.
 * Pure logic — unit-tested with fake brains; no Android dependency.
 */
object HybridBrainRouter {

    fun decide(
        mode: BrainRouteMode,
        capability: BrainCapability,
        localReady: Boolean,
        cloudReady: Boolean,
        networkOnline: Boolean,
    ): BrainRouteDecision {
        when (mode) {
            BrainRouteMode.LOCAL_ONLY -> {
                return BrainRouteDecision(
                    useLocal = localReady,
                    useCloud = false,
                    offlineBadge = true,
                    reason = if (localReady) "local_only" else "local_only_unavailable",
                )
            }
            BrainRouteMode.CLOUD_FIRST -> {
                if (cloudReady && networkOnline) {
                    return BrainRouteDecision(
                        useLocal = false,
                        useCloud = true,
                        offlineBadge = false,
                        reason = "cloud_first",
                    )
                }
                return BrainRouteDecision(
                    useLocal = localReady,
                    useCloud = false,
                    offlineBadge = true,
                    reason = if (localReady) "cloud_first_offline_local" else "cloud_first_unavailable",
                )
            }
            BrainRouteMode.AUTO_HYBRID -> {
                if (requiresCloud(capability)) {
                    if (cloudReady && networkOnline) {
                        return BrainRouteDecision(
                            useLocal = false,
                            useCloud = true,
                            offlineBadge = false,
                            reason = "auto_escalate_cloud",
                        )
                    }
                    return BrainRouteDecision(
                        useLocal = localReady,
                        useCloud = false,
                        offlineBadge = true,
                        reason = if (localReady) "auto_cloud_offline_local" else "auto_cloud_unavailable",
                    )
                }
                if (localReady) {
                    return BrainRouteDecision(
                        useLocal = true,
                        useCloud = false,
                        offlineBadge = !networkOnline,
                        reason = "auto_local",
                    )
                }
                if (cloudReady && networkOnline) {
                    return BrainRouteDecision(
                        useLocal = false,
                        useCloud = true,
                        offlineBadge = false,
                        reason = "auto_local_missing_cloud",
                    )
                }
                return BrainRouteDecision(
                    useLocal = false,
                    useCloud = false,
                    offlineBadge = true,
                    reason = "auto_unavailable",
                )
            }
        }
    }

    fun requiresCloud(capability: BrainCapability): Boolean = when (capability) {
        BrainCapability.ARENA_BUILD,
        BrainCapability.SKILL_FORGE,
        BrainCapability.GROUNDING_SEARCH,
        BrainCapability.LIVE_EYE,
        BrainCapability.COMPLEX_UI_AGENT,
        -> true
        BrainCapability.EVERYDAY_CHAT,
        BrainCapability.WAKE_OR_PHONE_ACTION,
        BrainCapability.MEMORY,
        BrainCapability.LOCAL_SKILL,
        BrainCapability.OFFLINE_CAMERA,
        -> false
    }

    suspend fun generate(
        mode: BrainRouteMode,
        capability: BrainCapability,
        request: BrainRequest,
        local: LlmBrain?,
        cloud: LlmBrain?,
        networkOnline: Boolean,
    ): BrainResponse {
        val decision = decide(
            mode = mode,
            capability = capability,
            localReady = local != null,
            cloudReady = cloud != null,
            networkOnline = networkOnline,
        )
        if (decision.useLocal && local != null) {
            val response = local.generate(request)
            return response.copy(offlineBadge = decision.offlineBadge || response.offlineBadge)
        }
        if (decision.useCloud && cloud != null) {
            return cloud.generate(request)
        }
        return BrainResponse(
            text = "",
            ok = false,
            error = when {
                mode == BrainRouteMode.LOCAL_ONLY -> "Local model not ready."
                !networkOnline -> "Offline · Local AI unavailable."
                else -> "No AI brain available. Set a Gemini key or download a local model."
            },
            offlineBadge = true,
        )
    }
}
