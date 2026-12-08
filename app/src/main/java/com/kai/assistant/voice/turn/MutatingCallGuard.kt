package com.kai.assistant.voice.turn

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Guards mutating voice/tool calls:
 * - [disallowInterruptions] freezes barge-in until the call settles
 * - [idempotencyKey] dedupes retries of the same mutating action
 */
data class MutatingCallRequest(
    val actionKey: String,
    val disallowInterruptions: Boolean = true,
    val idempotencyKey: String = newIdempotencyKey(),
) {
    companion object {
        fun newIdempotencyKey(): String =
            UUID.randomUUID().toString().replace("-", "").take(24)
    }
}

data class MutatingCallResult<T>(
    val ok: Boolean,
    val value: T? = null,
    val duplicate: Boolean = false,
    val error: String? = null,
    val idempotencyKey: String = "",
)

class MutatingCallGuard(
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private val inFlight = ConcurrentHashMap<String, Long>()
    private val completed = ConcurrentHashMap<String, Long>()
    @Volatile
    private var interruptionsBlocked: Boolean = false
    @Volatile
    private var blockUntilMs: Long = 0L

    fun interruptionsAllowed(): Boolean {
        if (!interruptionsBlocked) return true
        if (clockMs() >= blockUntilMs) {
            interruptionsBlocked = false
            return true
        }
        return false
    }

    fun begin(request: MutatingCallRequest): MutatingCallResult<Unit> {
        purgeExpired()
        val key = request.idempotencyKey
        if (key.isBlank()) {
            return MutatingCallResult(ok = false, error = "idempotencyKey required")
        }
        if (completed.containsKey(key)) {
            return MutatingCallResult(ok = false, duplicate = true, error = "duplicate idempotencyKey", idempotencyKey = key)
        }
        if (inFlight.putIfAbsent(key, clockMs()) != null) {
            return MutatingCallResult(ok = false, duplicate = true, error = "call already in flight", idempotencyKey = key)
        }
        if (request.disallowInterruptions) {
            interruptionsBlocked = true
            blockUntilMs = clockMs() + ttlMs
        }
        return MutatingCallResult(ok = true, idempotencyKey = key)
    }

    fun <T> complete(idempotencyKey: String, value: T): MutatingCallResult<T> {
        inFlight.remove(idempotencyKey)
        completed[idempotencyKey] = clockMs()
        interruptionsBlocked = false
        return MutatingCallResult(ok = true, value = value, idempotencyKey = idempotencyKey)
    }

    fun fail(idempotencyKey: String, error: String): MutatingCallResult<Nothing> {
        inFlight.remove(idempotencyKey)
        interruptionsBlocked = false
        return MutatingCallResult(ok = false, error = error, idempotencyKey = idempotencyKey)
    }

    fun clear() {
        inFlight.clear()
        completed.clear()
        interruptionsBlocked = false
        blockUntilMs = 0L
    }

    private fun purgeExpired() {
        val now = clockMs()
        val expireBefore = now - ttlMs
        inFlight.entries.removeIf { it.value < expireBefore }
        completed.entries.removeIf { it.value < expireBefore }
    }

    companion object {
        const val DEFAULT_TTL_MS = 120_000L
    }
}
