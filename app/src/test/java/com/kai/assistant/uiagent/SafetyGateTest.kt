package com.kai.assistant.uiagent

import com.kai.assistant.uiagent.safety.SafetyGate
import org.junit.Assert.assertTrue
import org.junit.Test

class SafetyGateTest {
    @Test
    fun allowsOrdinaryClick() {
        val decision = SafetyGate.evaluate(
            UiAgentAction.Click(nodeId = "n3", label = "Open chat"),
            targetLabel = "Open chat",
            screenText = "Inbox",
        )
        assertTrue(decision is SafetyGate.Decision.Allow)
    }

    @Test
    fun requiresConfirmForPay() {
        val decision = SafetyGate.evaluate(
            UiAgentAction.Click(nodeId = "n9", label = "Pay now"),
            targetLabel = "Pay now",
            screenText = "Confirm payment to merchant",
        )
        assertTrue(decision is SafetyGate.Decision.RequireConfirm)
    }

    @Test
    fun blocksTypingPin() {
        val decision = SafetyGate.evaluate(
            UiAgentAction.Type(nodeId = "n1", text = "4821"),
            targetLabel = "PIN",
            screenText = "Enter UPI PIN",
        )
        assertTrue(decision is SafetyGate.Decision.Block)
    }

    @Test
    fun blocksFactoryReset() {
        val decision = SafetyGate.evaluate(
            UiAgentAction.Click(nodeId = "n2", label = "Erase all data"),
            targetLabel = "Erase all data",
            screenText = "Factory reset",
        )
        assertTrue(decision is SafetyGate.Decision.Block)
    }

    @Test
    fun allowsKaiInternalDrivingAndReels() {
        assertTrue(
            SafetyGate.evaluate(UiAgentAction.KaiInternal("enable_driving_mode"))
                is SafetyGate.Decision.Allow,
        )
        assertTrue(
            SafetyGate.evaluate(UiAgentAction.KaiInternal("save_to_reels_vault"))
                is SafetyGate.Decision.Allow,
        )
    }

    @Test
    fun checkpointOnConfirmButton() {
        val decision = SafetyGate.evaluate(
            UiAgentAction.Click(nodeId = "n5", label = "Confirm"),
            targetLabel = "Confirm",
            screenText = "Are you sure?",
        )
        assertTrue(decision is SafetyGate.Decision.RequireConfirm)
    }
}
