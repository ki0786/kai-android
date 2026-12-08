package com.kai.assistant.voice.turn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VadBargeInTest {
    @Test
    fun rmsZeroForSilence() {
        val samples = ShortArray(320) { 0 }
        assertEquals(0.0, VadBargeIn.rms(samples), 0.001)
    }

    @Test
    fun rmsDetectsEnergy() {
        val samples = ShortArray(320) { 10_000 }
        assertTrue(VadBargeIn.rms(samples) > 1_000)
    }

    @Test
    fun hangoverKeepsSpeechBriefly() {
        val (speech, hang) = VadBargeIn.isSpeech(5_000.0, threshold = 1_800.0, hangoverLeft = 0)
        assertTrue(speech)
        assertEquals(VadBargeIn.DEFAULT_HANGOVER_FRAMES, hang)
        val (still, hang2) = VadBargeIn.isSpeech(0.0, threshold = 1_800.0, hangoverLeft = hang)
        assertTrue(still)
        assertEquals(hang - 1, hang2)
    }

    @Test
    fun shouldInterruptRequiresSpeakingAndVad() {
        assertFalse(VadBargeIn.shouldInterrupt(speaking = false, vadSpeech = true, sttBargeOk = true))
        assertFalse(VadBargeIn.shouldInterrupt(speaking = true, vadSpeech = false, sttBargeOk = true))
        assertTrue(VadBargeIn.shouldInterrupt(speaking = true, vadSpeech = true, sttBargeOk = true))
        assertTrue(
            VadBargeIn.shouldInterrupt(
                speaking = true,
                vadSpeech = true,
                sttBargeOk = false,
                forceEnergyOnly = true,
            ),
        )
        assertFalse(
            VadBargeIn.shouldInterrupt(
                speaking = true,
                vadSpeech = true,
                sttBargeOk = false,
                forceEnergyOnly = false,
            ),
        )
    }

    @Test
    fun trackerUpdates() {
        val tracker = VadTracker(threshold = 100.0)
        val loud = ShortArray(64) { 5_000 }
        assertTrue(tracker.onPcm16(loud))
        assertTrue(tracker.speech)
        val quiet = ShortArray(64) { 0 }
        // hangover may keep speech true for a few frames
        repeat(VadBargeIn.DEFAULT_HANGOVER_FRAMES + 2) { tracker.onPcm16(quiet) }
        assertFalse(tracker.speech)
    }
}
