package com.kai.assistant.uiagent.safety

import com.kai.assistant.uiagent.UiAgentAction

/**
 * Deterministic Kotlin gate that runs before any gesture.
 * Prompt-only safety is never enough — this blocks or demands explicit approval.
 */
object SafetyGate {
    /** Labels / texts that always require a human Approve tap. */
    val sensitiveKeywords: Set<String> = setOf(
        "pay", "payment", "pay now", "send money", "transfer", "upi", "gpay", "phonepe",
        "paytm", "confirm payment", "confirm transfer", "buy now", "place order",
        "delete", "uninstall", "erase", "factory reset", "wipe", "remove account",
        "logout", "log out", "sign out", "revoke", "allow access", "grant access",
        "install", "update", "permissions", "pin", "password", "otp", "cvv",
        "submit", "confirm", "approve", "authorize", "send", "share location",
    )

    /** Phrases that mean "checkpoint — ask the user before continuing". */
    val checkpointPhrases: Set<String> = setOf(
        "confirm",
        "are you sure",
        "continue?",
        "proceed?",
        "send this",
        "pay now",
        "place order",
        "delete forever",
        "this action cannot be undone",
    )

    sealed class Decision {
        data object Allow : Decision()
        data class RequireConfirm(val reason: String) : Decision()
        data class Block(val reason: String) : Decision()
    }

    fun evaluate(action: UiAgentAction, targetLabel: String = "", screenText: String = ""): Decision {
        val haystack = listOf(targetLabel, screenText, actionLabel(action))
            .joinToString(" ")
            .lowercase()

        if (action is UiAgentAction.KaiInternal) {
            when (action.name.lowercase()) {
                "enable_driving_mode", "disable_driving_mode",
                "save_to_reels_vault", "speak_summary",
                -> return Decision.Allow
            }
        }

        if (action is UiAgentAction.Done || action is UiAgentAction.Fail || action is UiAgentAction.Wait) {
            return Decision.Allow
        }

        if (containsAny(haystack, listOf("factory reset", "wipe data", "erase all data", "format phone"))) {
            return Decision.Block("Blocked destructive system action")
        }

        if (action is UiAgentAction.Type) {
            val typed = action.text.lowercase()
            if (looksLikeSecret(typed) || containsAny(typed, listOf("pin", "password", "otp", "cvv"))) {
                return Decision.Block("Refusing to type secrets or PINs")
            }
        }

        val sensitiveHit = sensitiveKeywords.firstOrNull { keyword ->
            haystack.contains(keyword)
        }
        if (sensitiveHit != null) {
            return Decision.RequireConfirm("Sensitive control \"$sensitiveHit\" needs your approval")
        }

        val checkpointHit = checkpointPhrases.firstOrNull { phrase ->
            haystack.contains(phrase)
        }
        if (checkpointHit != null && action is UiAgentAction.Click) {
            return Decision.RequireConfirm("Checkpoint \"$checkpointHit\" — approve to continue")
        }

        return Decision.Allow
    }

    fun isSensitiveLabel(label: String): Boolean {
        val lower = label.lowercase()
        return sensitiveKeywords.any { lower.contains(it) } ||
            checkpointPhrases.any { lower.contains(it) }
    }

    private fun actionLabel(action: UiAgentAction): String = when (action) {
        is UiAgentAction.Click -> "click ${action.label} ${action.nodeId}"
        is UiAgentAction.Type -> "type ${action.text}"
        is UiAgentAction.Scroll -> "scroll ${action.direction}"
        UiAgentAction.Back -> "back"
        UiAgentAction.Home -> "home"
        UiAgentAction.Recents -> "recents"
        is UiAgentAction.Wait -> "wait"
        is UiAgentAction.OpenApp -> "open ${action.appName}"
        is UiAgentAction.KaiInternal -> "kai_internal ${action.name}"
        is UiAgentAction.Done -> "done"
        is UiAgentAction.Fail -> "fail"
    }

    private fun containsAny(haystack: String, needles: Collection<String>): Boolean =
        needles.any { haystack.contains(it) }

    private fun looksLikeSecret(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.length in 4..8 && trimmed.all { it.isDigit() }
    }
}
