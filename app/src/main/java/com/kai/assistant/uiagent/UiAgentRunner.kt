package com.kai.assistant.uiagent

import android.content.Context
import com.kai.assistant.uiagent.planner.GeminiUiPlannerClient
import com.kai.assistant.uiagent.planner.UiAgentOrchestrator
import com.kai.assistant.uiagent.planner.asPlanner
import com.kai.assistant.uiagent.prefs.UiAgentPrefs
import com.kai.assistant.uiagent.safety.SafetyConfirmOverlay
import com.kai.assistant.uiagent.safety.UiAgentStatusPill
import com.kai.assistant.uiagent.service.KaiAccessibilityService
import com.kai.assistant.uiagent.service.KaiUiAgentAccess
import com.kai.assistant.uiagent.service.UiActionExecutor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Facade used by LocalTools / AssistantTurnProcessor to start a UI Agent run.
 */
class UiAgentRunner(
    private val context: Context,
    private val prefs: UiAgentPrefs = UiAgentPrefs(context),
    private val speak: (String) -> Unit = {},
) {
    suspend fun run(request: UiAgentRunRequest): UiAgentOrchestrator.RunResult = withContext(Dispatchers.Default) {
        if (!KaiUiAgentAccess.isEnabled(context)) {
            val now = System.currentTimeMillis()
            val log = UiAgentRunLog(
                id = "off",
                goal = request.goal,
                mode = request.mode.name,
                status = UiAgentRunStatus.Failed.name,
                steps = 0,
                summary = "Turn on Phone-Wide UI Agent in Accessibility settings",
                startedAtMs = now,
                endedAtMs = now,
            )
            return@withContext UiAgentOrchestrator.RunResult(
                status = UiAgentRunStatus.Failed,
                summary = log.summary,
                steps = 0,
                log = log,
            )
        }
        UiAgentStatusPill.show(context)
        try {
            val executor = UiActionExecutor(context, speak = speak)
            val client = GeminiUiPlannerClient(prefs)
            val orchestrator = UiAgentOrchestrator(
                recorder = com.kai.assistant.uiagent.planner.UiAgentRunRecorder { log -> prefs.recordRun(log) },
                planner = client.asPlanner(),
                captureTree = {
                    KaiAccessibilityService.instance?.captureTree()
                        ?: com.kai.assistant.uiagent.planner.emptyTree()
                },
                execute = { action -> executor.execute(action) },
                confirmSensitive = { reason ->
                    SafetyConfirmOverlay.awaitApproval(context, reason)
                },
                shouldStop = { UiAgentStatusPill.stopRequested },
            )

            // Compound Driving + Reels: enable driving first, then vault.
            val matchModes = UiAgentIntent.match(request.goal)?.compoundParts.orEmpty()
            if (matchModes.size >= 2 && matchModes.contains(UiAgentMode.ReelsVault)) {
                val driveResult = executor.execute(UiAgentAction.KaiInternal("enable_driving_mode"))
                val vault = orchestrator.run(
                    UiAgentRunRequest(request.goal, UiAgentMode.ReelsVault),
                )
                val summary = listOf(driveResult.detail, vault.summary).joinToString(" · ")
                val status = when {
                    driveResult.ok && vault.status == UiAgentRunStatus.Succeeded -> UiAgentRunStatus.Succeeded
                    vault.status == UiAgentRunStatus.Stopped -> UiAgentRunStatus.Stopped
                    else -> UiAgentRunStatus.Failed
                }
                val log = vault.log.copy(
                    summary = summary,
                    status = status.name,
                    steps = 1 + vault.steps,
                )
                prefs.recordRun(log)
                return@withContext UiAgentOrchestrator.RunResult(
                    status = status,
                    summary = summary,
                    steps = 1 + vault.steps,
                    log = log,
                )
            }

            if (request.goal.equals("enable_driving_mode", ignoreCase = true)) {
                val result = executor.execute(
                    UiAgentAction.KaiInternal("enable_driving_mode"),
                )
                val now = System.currentTimeMillis()
                val status = if (result.ok) UiAgentRunStatus.Succeeded else UiAgentRunStatus.Failed
                val log = UiAgentRunLog(
                    id = "drive",
                    goal = request.goal,
                    mode = request.mode.name,
                    status = status.name,
                    steps = 1,
                    summary = result.detail,
                    startedAtMs = now,
                    endedAtMs = System.currentTimeMillis(),
                )
                prefs.recordRun(log)
                return@withContext UiAgentOrchestrator.RunResult(status, result.detail, 1, log)
            }

            orchestrator.run(request)
        } finally {
            UiAgentStatusPill.hide(context)
        }
    }
}
