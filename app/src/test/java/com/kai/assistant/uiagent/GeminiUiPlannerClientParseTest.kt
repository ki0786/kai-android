package com.kai.assistant.uiagent

import com.kai.assistant.uiagent.planner.GeminiUiPlannerClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiUiPlannerClientParseTest {
    @Test
    fun parsesClickAndDone() {
        val click = GeminiUiPlannerClient.parseForTest(
            """{"thought":"tap","done":false,"action":{"type":"click","node_id":"n3","label":"OK"}}""",
        )
        assertTrue(click.action is UiAgentAction.Click)
        assertEquals("n3", (click.action as UiAgentAction.Click).nodeId)

        val done = GeminiUiPlannerClient.parseForTest(
            """{"thought":"finished","done":true,"summary":"All set"}""",
        )
        assertTrue(done.action is UiAgentAction.Done)
        assertEquals("All set", (done.action as UiAgentAction.Done).summary)
    }

    @Test
    fun parsesKaiInternal() {
        val decision = GeminiUiPlannerClient.parseForTest(
            """{"thought":"vault","done":false,"action":{"type":"kai_internal","name":"save_to_reels_vault","args":{"url":"https://x"}}}""",
        )
        val action = decision.action as UiAgentAction.KaiInternal
        assertEquals("save_to_reels_vault", action.name)
        assertEquals("https://x", action.args["url"])
    }
}
