package com.kai.assistant.voice.turn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MutatingCallGuardTest {
    @Test
    fun disallowInterruptionsBlocksUntilComplete() {
        val guard = MutatingCallGuard(clockMs = { 1_000L })
        val req = MutatingCallRequest(actionKey = "call", disallowInterruptions = true, idempotencyKey = "abc")
        assertTrue(guard.begin(req).ok)
        assertFalse(guard.interruptionsAllowed())
        guard.complete("abc", Unit)
        assertTrue(guard.interruptionsAllowed())
    }

    @Test
    fun idempotencyKeyDedupes() {
        val guard = MutatingCallGuard(clockMs = { 1_000L })
        val key = "same-key"
        assertTrue(guard.begin(MutatingCallRequest("a", idempotencyKey = key)).ok)
        val dupInFlight = guard.begin(MutatingCallRequest("a", idempotencyKey = key))
        assertFalse(dupInFlight.ok)
        assertTrue(dupInFlight.duplicate)
        guard.complete(key, "done")
        val dupDone = guard.begin(MutatingCallRequest("a", idempotencyKey = key))
        assertFalse(dupDone.ok)
        assertTrue(dupDone.duplicate)
    }

    @Test
    fun failReleasesInterruptionLock() {
        val guard = MutatingCallGuard(clockMs = { 1_000L })
        val key = "fail-key"
        guard.begin(MutatingCallRequest("x", idempotencyKey = key))
        assertFalse(guard.interruptionsAllowed())
        guard.fail(key, "boom")
        assertTrue(guard.interruptionsAllowed())
    }
}
