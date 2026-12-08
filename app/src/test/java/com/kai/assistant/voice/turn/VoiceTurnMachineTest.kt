package com.kai.assistant.voice.turn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTurnMachineTest {
    @Test
    fun happyPathIdleToSpeakingToIdle() {
        val m = VoiceTurnMachine()
        assertTrue(m.offer(TurnEvent.START_LISTEN).accepted)
        assertEquals(TurnState.LISTENING, m.state)
        assertTrue(m.offer(TurnEvent.SPEECH_FINAL).accepted)
        assertEquals(TurnState.THINKING, m.state)
        assertTrue(m.offer(TurnEvent.THINK_DONE).accepted)
        assertEquals(TurnState.SPEAKING, m.state)
        assertTrue(m.offer(TurnEvent.SPEAK_END).accepted)
        assertEquals(TurnState.IDLE, m.state)
    }

    @Test
    fun bargeInGoesInterruptingThenListening() {
        val m = VoiceTurnMachine()
        m.offer(TurnEvent.START_LISTEN)
        m.offer(TurnEvent.SPEECH_FINAL)
        m.offer(TurnEvent.THINK_DONE)
        assertEquals(TurnState.SPEAKING, m.state)
        assertTrue(m.offer(TurnEvent.BARGE_IN).accepted)
        assertEquals(TurnState.INTERRUPTING, m.state)
        assertTrue(m.offer(TurnEvent.INTERRUPT_DONE).accepted)
        assertEquals(TurnState.LISTENING, m.state)
    }

    @Test
    fun bargeInRejectedWhenIdle() {
        val m = VoiceTurnMachine()
        val t = m.offer(TurnEvent.BARGE_IN)
        assertFalse(t.accepted)
        assertEquals(TurnState.IDLE, m.state)
    }

    @Test
    fun cancelAlwaysIdles() {
        val m = VoiceTurnMachine()
        m.offer(TurnEvent.START_LISTEN)
        m.offer(TurnEvent.SPEECH_FINAL)
        assertTrue(m.offer(TurnEvent.CANCEL).accepted)
        assertEquals(TurnState.IDLE, m.state)
    }
}
