package com.kai.assistant.uiagent.planner

import com.kai.assistant.uiagent.ActionResult
import com.kai.assistant.uiagent.HistoryEntry
import com.kai.assistant.uiagent.PlannerDecision
import com.kai.assistant.uiagent.UiAgentAction
import com.kai.assistant.uiagent.UiAgentMode
import com.kai.assistant.uiagent.UiAgentRunLog
import com.kai.assistant.uiagent.UiAgentRunRequest
import com.kai.assistant.uiagent.UiAgentRunStatus
import com.kai.assistant.uiagent.UiTreeJson
import com.kai.assistant.uiagent.safety.SafetyGate
import com.kai.assistant.uiagent.service.UiTreeSerializer
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.UUID

fun interface UiAgentRunRecorder {
    fun recordRun(log: UiAgentRunLog)
}

/**
 * Closed-loop UI agent: observe → plan → SafetyGate → act.
 * maxSteps=15, 15s per step, stuck guard, rolling history of 6.
 */
class UiAgentOrchestrator(
    private val recorder: UiAgentRunRecorder,
    private val planner: Planner,
    private val captureTree: () -> UiTreeJson,
    private val execute: suspend (UiAgentAction) -> ActionResult,
    private val confirmSensitive: suspend (String) -> Boolean = { false },
    private val shouldStop: () -> Boolean = { false },
    private val onStatus: (String) -> Unit = {},
) {
    fun interface Planner {
        fun plan(
            goal: String,
            mode: UiAgentMode,
            tree: UiTreeJson,
            history: List<HistoryEntry>,
        ): PlannerDecision
    }

    data class RunResult(
        val status: UiAgentRunStatus,
        val summary: String,
        val steps: Int,
        val log: UiAgentRunLog,
    )

    suspend fun run(request: UiAgentRunRequest): RunResult {
        val started = System.currentTimeMillis()
        val runId = UUID.randomUUID().toString().take(8)
        val history = ArrayDeque<HistoryEntry>()
        var steps = 0
        var lastHash: String? = null
        var sameHashCount = 0
        var summary = ""

        fun finish(status: UiAgentRunStatus, message: String): RunResult {
            val log = UiAgentRunLog(
                id = runId,
                goal = request.goal,
                mode = request.mode.name,
                status = status.name,
                steps = steps,
                summary = message,
                startedAtMs = started,
                endedAtMs = System.currentTimeMillis(),
            )
            recorder.recordRun(log)
            return RunResult(status, message, steps, log)
        }

        // Mode shortcuts that do not need a long planner loop.
        when (request.mode) {
            UiAgentMode.ReadAndSummarize -> {
                val tree = captureTree()
                val textSummary = summarizeTreeLocally(tree)
                val decision = runCatching {
                    planner.plan(request.goal, request.mode, tree, emptyList())
                }.getOrNull()
                summary = when (val action = decision?.action) {
                    is UiAgentAction.Done -> action.summary.ifBlank { textSummary }
                    is UiAgentAction.KaiInternal -> {
                        execute(action)
                        action.args["summary"] ?: action.args["text"] ?: textSummary
                    }
                    else -> textSummary
                }
                execute(UiAgentAction.KaiInternal("speak_summary", mapOf("summary" to summary)))
                steps = 1
                return finish(UiAgentRunStatus.Succeeded, summary)
            }
            UiAgentMode.ReelsVault -> {
                val tree = captureTree()
                val url = extractHttpUrl(tree.json).orEmpty()
                val title = extractLikelyTitle(tree)
                val result = execute(
                    UiAgentAction.KaiInternal(
                        "save_to_reels_vault",
                        mapOf("url" to url, "title" to title, "source" to (tree.packageName ?: "screen")),
                    ),
                )
                steps = 1
                return finish(
                    if (result.ok) UiAgentRunStatus.Succeeded else UiAgentRunStatus.Failed,
                    result.detail,
                )
            }
            UiAgentMode.General -> Unit
        }

        while (steps < MAX_STEPS) {
            if (shouldStop()) return finish(UiAgentRunStatus.Stopped, "Stopped by user")
            onStatus("Step ${steps + 1}/$MAX_STEPS")
            val tree = captureTree()
            if (tree.contentHash == lastHash) {
                sameHashCount++
                if (sameHashCount >= STUCK_LIMIT) {
                    return finish(UiAgentRunStatus.Failed, "Stuck on the same screen")
                }
            } else {
                sameHashCount = 0
                lastHash = tree.contentHash
            }

            val decision = withTimeoutOrNull(STEP_TIMEOUT_MS) {
                planner.plan(request.goal, request.mode, tree, history.toList())
            } ?: return finish(UiAgentRunStatus.TimedOut, "Planner timed out")

            val action = decision.action
            if (action is UiAgentAction.Done) {
                steps++
                return finish(UiAgentRunStatus.Succeeded, action.summary.ifBlank { decision.thought })
            }
            if (action is UiAgentAction.Fail) {
                steps++
                return finish(UiAgentRunStatus.Failed, action.reason)
            }

            val label = when (action) {
                is UiAgentAction.Click -> action.label
                else -> ""
            }
            when (val gate = SafetyGate.evaluate(action, label, tree.json)) {
                is SafetyGate.Decision.Block -> {
                    steps++
                    pushHistory(history, steps, action, gate.reason)
                    return finish(UiAgentRunStatus.Failed, gate.reason)
                }
                is SafetyGate.Decision.RequireConfirm -> {
                    onStatus("Waiting for approval")
                    val ok = confirmSensitive(gate.reason)
                    if (!ok) {
                        steps++
                        pushHistory(history, steps, action, "User cancelled")
                        return finish(UiAgentRunStatus.Stopped, "Cancelled at safety gate")
                    }
                }
                SafetyGate.Decision.Allow -> Unit
            }

            if (shouldStop()) return finish(UiAgentRunStatus.Stopped, "Stopped by user")

            val result = withTimeoutOrNull(STEP_TIMEOUT_MS) {
                execute(action)
            } ?: return finish(UiAgentRunStatus.TimedOut, "Action timed out")

            steps++
            pushHistory(history, steps, action, result.detail)
            summary = result.detail
            if (!result.ok && action !is UiAgentAction.Wait) {
                // Keep going a bit; planner may recover. Hard-fail after repeated issues via stuck guard.
            }
        }
        return finish(UiAgentRunStatus.Failed, "Reached max steps ($MAX_STEPS)")
    }

    private fun pushHistory(
        history: ArrayDeque<HistoryEntry>,
        step: Int,
        action: UiAgentAction,
        result: String,
    ) {
        history.addLast(HistoryEntry(step, action.toShortString(), result.take(160)))
        while (history.size > HISTORY_SIZE) history.removeFirst()
    }

    companion object {
        const val MAX_STEPS = 15
        const val STEP_TIMEOUT_MS = 15_000L
        const val HISTORY_SIZE = 6
        const val STUCK_LIMIT = 3

        fun summarizeTreeLocally(tree: UiTreeJson): String {
            if (tree.nodeCount == 0) return "I can't read a window right now."
            val texts = Regex(""""(?:text|desc)":"([^"]+)"""")
                .findAll(tree.json)
                .map { it.groupValues[1] }
                .filter { it.isNotBlank() && !it.startsWith("[REDACTED") }
                .distinct()
                .take(8)
                .toList()
            val app = tree.appLabel ?: tree.packageName ?: "the screen"
            return if (texts.isEmpty()) {
                "On $app I see ${tree.nodeCount} controls."
            } else {
                "On $app: " + texts.joinToString("; ")
            }
        }

        fun extractHttpUrl(json: String): String? =
            Regex("""https?://[^\s"\\]+""").find(json)?.value

        fun extractLikelyTitle(tree: UiTreeJson): String {
            val texts = Regex(""""text":"([^"]+)"""")
                .findAll(tree.json)
                .map { it.groupValues[1] }
                .filter { it.length in 3..80 && !it.startsWith("[REDACTED") }
                .toList()
            return texts.firstOrNull().orEmpty()
        }
    }
}

private fun UiAgentAction.toShortString(): String = when (this) {
    is UiAgentAction.Click -> "click:${label.ifBlank { nodeId }}"
    is UiAgentAction.Type -> "type:$nodeId"
    is UiAgentAction.Scroll -> "scroll:$direction"
    UiAgentAction.Back -> "back"
    UiAgentAction.Home -> "home"
    UiAgentAction.Recents -> "recents"
    is UiAgentAction.Wait -> "wait"
    is UiAgentAction.OpenApp -> "open:$appName"
    is UiAgentAction.KaiInternal -> "kai:$name"
    is UiAgentAction.Done -> "done"
    is UiAgentAction.Fail -> "fail"
}

/** Convenience adapter from [GeminiUiPlannerClient]. */
fun GeminiUiPlannerClient.asPlanner(): UiAgentOrchestrator.Planner =
    UiAgentOrchestrator.Planner { goal, mode, tree, history -> plan(goal, mode, tree, history) }

fun emptyTree(): UiTreeJson = UiTreeSerializer.serialize(null)
