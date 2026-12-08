package com.kai.assistant.uiagent

import com.kai.assistant.uiagent.planner.UiAgentOrchestrator
import com.kai.assistant.uiagent.planner.UiAgentRunRecorder
import com.kai.assistant.uiagent.service.UiTreeSerializer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAgentOrchestratorTest {
    @Test
    fun readAndSummarizeDoesNotNeedPlannerLoop() = runBlocking {
        val recorder = mutableListOf<UiAgentRunLog>()
        val tree = UiTreeSerializer.serialize(
            UiNodeSnapshot(
                id = "n0",
                className = "android.widget.TextView",
                text = "Hello from screen",
                packageName = "com.example.app",
            ),
            appLabel = "Demo",
            packageName = "com.example.app",
        )
        val spoken = mutableListOf<String>()
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { recorder += it },
            planner = UiAgentOrchestrator.Planner { _, _, _, _ ->
                PlannerDecision("summarize", UiAgentAction.Done("Hello from screen"))
            },
            captureTree = { tree },
            execute = { action ->
                if (action is UiAgentAction.KaiInternal && action.name == "speak_summary") {
                    spoken += action.args["summary"].orEmpty()
                }
                ActionResult(true, "ok")
            },
        )
        val result = orchestrator.run(UiAgentRunRequest("summarize", UiAgentMode.ReadAndSummarize))
        assertEquals(UiAgentRunStatus.Succeeded, result.status)
        assertTrue(result.summary.contains("Hello") || spoken.isNotEmpty())
        assertEquals(1, result.steps)
        assertEquals(1, recorder.size)
    }

    @Test
    fun stuckGuardStopsSameScreen() = runBlocking {
        val recorder = mutableListOf<UiAgentRunLog>()
        val tree = UiTreeSerializer.serialize(
            UiNodeSnapshot(id = "n0", text = "Same", clickable = true),
            packageName = "com.example",
        )
        var plans = 0
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { recorder += it },
            planner = UiAgentOrchestrator.Planner { _, _, _, _ ->
                plans++
                PlannerDecision("tap", UiAgentAction.Click("n0", "Same"))
            },
            captureTree = { tree },
            execute = { ActionResult(true, "clicked") },
        )
        val result = orchestrator.run(UiAgentRunRequest("do something", UiAgentMode.General))
        assertEquals(UiAgentRunStatus.Failed, result.status)
        assertTrue(result.summary.contains("Stuck"))
        assertTrue(plans >= UiAgentOrchestrator.STUCK_LIMIT)
    }

    @Test
    fun safetyCancelStopsBeforeExecute() = runBlocking {
        val recorder = mutableListOf<UiAgentRunLog>()
        val executed = mutableListOf<UiAgentAction>()
        val tree = UiTreeSerializer.serialize(
            UiNodeSnapshot(id = "n0", text = "Pay now", clickable = true),
            packageName = "com.bank",
        )
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { recorder += it },
            planner = UiAgentOrchestrator.Planner { _, _, _, _ ->
                PlannerDecision("pay", UiAgentAction.Click("n0", "Pay now"))
            },
            captureTree = { tree },
            execute = { action ->
                executed += action
                ActionResult(true, "should not run")
            },
            confirmSensitive = { false },
        )
        val result = orchestrator.run(UiAgentRunRequest("pay the bill", UiAgentMode.General))
        assertEquals(UiAgentRunStatus.Stopped, result.status)
        assertTrue(executed.isEmpty())
    }

    @Test
    fun reelsVaultModeSavesViaKaiInternal() = runBlocking {
        val recorder = mutableListOf<UiAgentRunLog>()
        val tree = UiTreeSerializer.serialize(
            UiNodeSnapshot(
                id = "n0",
                text = "https://instagram.com/reel/abc",
                clickable = true,
            ),
            packageName = "com.instagram.android",
        )
        var saved = false
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { recorder += it },
            planner = UiAgentOrchestrator.Planner { _, _, _, _ -> error("unused") },
            captureTree = { tree },
            execute = { action ->
                if (action is UiAgentAction.KaiInternal && action.name == "save_to_reels_vault") {
                    saved = true
                    ActionResult(true, "Saved to Reels Vault (test)")
                } else {
                    ActionResult(false, "unexpected")
                }
            },
        )
        val result = orchestrator.run(UiAgentRunRequest("save reel", UiAgentMode.ReelsVault))
        assertEquals(UiAgentRunStatus.Succeeded, result.status)
        assertTrue(saved)
    }

    @Test
    fun maxStepsHonored() = runBlocking {
        val recorder = mutableListOf<UiAgentRunLog>()
        var n = 0
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { recorder += it },
            planner = UiAgentOrchestrator.Planner { _, _, _, _ ->
                n++
                PlannerDecision("wait", UiAgentAction.Wait(1))
            },
            captureTree = {
                UiTreeSerializer.serialize(
                    UiNodeSnapshot(id = "n$n", text = "step-$n", clickable = true),
                    packageName = "com.example",
                )
            },
            execute = { ActionResult(true, "waited") },
        )
        val result = orchestrator.run(UiAgentRunRequest("wander", UiAgentMode.General))
        assertEquals(UiAgentRunStatus.Failed, result.status)
        assertTrue(result.summary.contains("max steps"))
        assertEquals(UiAgentOrchestrator.MAX_STEPS, result.steps)
    }

    @Test
    fun historyRollsAtSix() = runBlocking {
        val histories = mutableListOf<List<HistoryEntry>>()
        var step = 0
        val orchestrator = UiAgentOrchestrator(
            recorder = UiAgentRunRecorder { },
            planner = UiAgentOrchestrator.Planner { _, _, _, history ->
                histories += history
                step++
                if (step >= 8) {
                    PlannerDecision("done", UiAgentAction.Done("ok"))
                } else {
                    PlannerDecision("wait", UiAgentAction.Wait(1))
                }
            },
            captureTree = {
                UiTreeSerializer.serialize(
                    UiNodeSnapshot(id = "n$step", text = "v$step", clickable = true),
                    packageName = "com.example",
                )
            },
            execute = { ActionResult(true, "ok") },
        )
        val result = orchestrator.run(UiAgentRunRequest("roll", UiAgentMode.General))
        assertEquals(UiAgentRunStatus.Succeeded, result.status)
        assertTrue(histories.any { it.size == UiAgentOrchestrator.HISTORY_SIZE })
        assertTrue(histories.all { it.size <= UiAgentOrchestrator.HISTORY_SIZE })
    }
}
