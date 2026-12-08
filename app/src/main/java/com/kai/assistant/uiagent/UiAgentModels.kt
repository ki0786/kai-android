package com.kai.assistant.uiagent

/**
 * Shared UI-agent models. Pure data — safe for JVM unit tests.
 */
data class UiNodeSnapshot(
    val id: String,
    val className: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val viewId: String? = null,
    val packageName: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val password: Boolean = false,
    val checked: Boolean? = null,
    val enabled: Boolean = true,
    val bounds: String? = null,
    val children: List<UiNodeSnapshot> = emptyList(),
)

data class UiTreeJson(
    val packageName: String?,
    val appLabel: String?,
    val nodeCount: Int,
    val pruned: Int,
    val redacted: Int,
    val json: String,
    /** Stable hash used by the stuck guard. */
    val contentHash: String,
)

sealed class UiAgentAction {
    data class Click(val nodeId: String, val label: String = "") : UiAgentAction()
    data class Type(val nodeId: String, val text: String) : UiAgentAction()
    data class Scroll(val direction: String, val nodeId: String? = null) : UiAgentAction()
    data object Back : UiAgentAction()
    data object Home : UiAgentAction()
    data object Recents : UiAgentAction()
    data class Wait(val millis: Long = 800L) : UiAgentAction()
    data class OpenApp(val appName: String, val packageName: String? = null) : UiAgentAction()
    data class KaiInternal(val name: String, val args: Map<String, String> = emptyMap()) : UiAgentAction()
    data class Done(val summary: String = "") : UiAgentAction()
    data class Fail(val reason: String) : UiAgentAction()
}

data class PlannerDecision(
    val thought: String,
    val action: UiAgentAction,
)

data class ActionResult(
    val ok: Boolean,
    val detail: String,
    val requiresConfirm: Boolean = false,
)

enum class UiAgentMode {
    /** Cross-app goal pursuit via Gemini planner. */
    General,
    /** Read the current screen and speak/return a short summary. */
    ReadAndSummarize,
    /** Capture the current reel/link into the on-device Reels Vault. */
    ReelsVault,
}

data class UiAgentRunRequest(
    val goal: String,
    val mode: UiAgentMode = UiAgentMode.General,
)

enum class UiAgentRunStatus {
    Running,
    WaitingConfirm,
    Succeeded,
    Failed,
    Stopped,
    TimedOut,
}

data class UiAgentRunLog(
    val id: String,
    val goal: String,
    val mode: String,
    val status: String,
    val steps: Int,
    val summary: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
)

data class HistoryEntry(
    val step: Int,
    val action: String,
    val result: String,
)
