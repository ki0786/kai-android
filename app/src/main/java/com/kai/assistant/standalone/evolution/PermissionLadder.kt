package com.kai.assistant.standalone.evolution

/**
 * Permission ladder: deny > ask > notify > auto.
 * Pure policy helpers are unit-testable; [PermissionLadder] persists via Room.
 */
enum class PermissionLevel {
    DENY,
    ASK,
    NOTIFY,
    AUTO,
}

/** Lower rank = higher priority (deny wins). */
fun PermissionLevel.rank(): Int = when (this) {
    PermissionLevel.DENY -> 0
    PermissionLevel.ASK -> 1
    PermissionLevel.NOTIFY -> 2
    PermissionLevel.AUTO -> 3
}

fun stricter(a: PermissionLevel, b: PermissionLevel): PermissionLevel =
    if (a.rank() <= b.rank()) a else b

fun parsePermissionLevel(raw: String?): PermissionLevel? =
    raw?.trim()?.lowercase()?.let {
        when (it) {
            "deny" -> PermissionLevel.DENY
            "ask" -> PermissionLevel.ASK
            "notify" -> PermissionLevel.NOTIFY
            "auto", "allow", "allow_once" -> PermissionLevel.AUTO
            else -> null
        }
    }

sealed class LadderVerdict {
    data object Allowed : LadderVerdict()
    data object Denied : LadderVerdict()
    data class NeedsAsk(
        val actionKey: String,
        val prompt: String,
        val expiresAtMs: Long,
    ) : LadderVerdict()
    data class AllowedWithNotify(
        val actionKey: String,
        val notice: String,
    ) : LadderVerdict()
}

object PermissionLadderPolicy {
    const val ASK_TTL_MS = 10 * 60 * 1000L

    /**
     * Resolve effective level from a sticky policy row + any short-lived grant/deny.
     * Explicit DENY always wins. Active allow_once elevates to AUTO until expiry.
     */
    fun resolveLevel(
        stickyPolicy: PermissionLevel?,
        activeDecision: String?,
        defaultLevel: PermissionLevel = PermissionLevel.ASK,
    ): PermissionLevel {
        val active = parsePermissionLevel(activeDecision)
        if (active == PermissionLevel.DENY) return PermissionLevel.DENY
        val sticky = stickyPolicy ?: defaultLevel
        return when (active) {
            PermissionLevel.AUTO -> PermissionLevel.AUTO
            PermissionLevel.ASK -> stricter(sticky, PermissionLevel.ASK)
            PermissionLevel.NOTIFY -> stricter(sticky, PermissionLevel.NOTIFY)
            PermissionLevel.DENY -> PermissionLevel.DENY
            null -> sticky
        }
    }

    fun verdictFor(
        actionKey: String,
        level: PermissionLevel,
        prompt: String,
        nowMs: Long,
    ): LadderVerdict = when (level) {
        PermissionLevel.DENY -> LadderVerdict.Denied
        PermissionLevel.ASK -> LadderVerdict.NeedsAsk(
            actionKey = actionKey,
            prompt = prompt.ifBlank { "Allow \"$actionKey\"?" },
            expiresAtMs = nowMs + ASK_TTL_MS,
        )
        PermissionLevel.NOTIFY -> LadderVerdict.AllowedWithNotify(
            actionKey = actionKey,
            notice = "Allowed with notice: $actionKey",
        )
        PermissionLevel.AUTO -> LadderVerdict.Allowed
    }
}

/**
 * In-memory / injectable store contract so JVM unit tests need no Room.
 */
interface LadderStore {
    suspend fun stickyPolicy(actionKey: String): PermissionLevel?
    suspend fun setStickyPolicy(actionKey: String, level: PermissionLevel, prompt: String = "")
    suspend fun activeDecision(actionKey: String, nowMs: Long): String?
    suspend fun insertAsk(actionKey: String, prompt: String, expiresAtMs: Long): Long
    suspend fun resolveAsk(id: Long, allow: Boolean, nowMs: Long)
    suspend fun pendingAsks(nowMs: Long): List<PendingAsk>
    suspend fun audit(action: String, level: String, detail: String, outcome: String)
}

data class PendingAsk(
    val id: Long,
    val actionKey: String,
    val prompt: String,
    val expiresAtMs: Long?,
)

class PermissionLadder(
    private val store: LadderStore,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun evaluate(
        actionKey: String,
        prompt: String = "",
        defaultLevel: PermissionLevel = PermissionLevel.ASK,
    ): LadderVerdict {
        val now = clock()
        val level = PermissionLadderPolicy.resolveLevel(
            stickyPolicy = store.stickyPolicy(actionKey),
            activeDecision = store.activeDecision(actionKey, now),
            defaultLevel = defaultLevel,
        )
        val verdict = PermissionLadderPolicy.verdictFor(actionKey, level, prompt, now)
        when (verdict) {
            is LadderVerdict.Denied -> store.audit(actionKey, "deny", prompt, "denied")
            is LadderVerdict.NeedsAsk -> {
                val existing = store.pendingAsks(now).firstOrNull { it.actionKey == actionKey }
                if (existing == null) {
                    store.insertAsk(actionKey, verdict.prompt, verdict.expiresAtMs)
                    store.audit(actionKey, "ask", verdict.prompt, "pending_ask")
                } else {
                    store.audit(actionKey, "ask", existing.prompt, "ask_reuse")
                    return LadderVerdict.NeedsAsk(
                        actionKey = actionKey,
                        prompt = existing.prompt.ifBlank { verdict.prompt },
                        expiresAtMs = existing.expiresAtMs ?: verdict.expiresAtMs,
                    )
                }
            }
            is LadderVerdict.AllowedWithNotify ->
                store.audit(actionKey, "notify", verdict.notice, "allowed_notify")
            LadderVerdict.Allowed ->
                store.audit(actionKey, "auto", prompt, "allowed")
        }
        return verdict
    }

    suspend fun setPolicy(actionKey: String, level: PermissionLevel, prompt: String = "") {
        store.setStickyPolicy(actionKey, level, prompt)
        store.audit(actionKey, level.name.lowercase(), prompt, "policy_set")
    }

    suspend fun approve(id: Long) {
        store.resolveAsk(id, allow = true, nowMs = clock())
        store.audit("approval:$id", "auto", "user_approved", "allow_once")
    }

    suspend fun deny(id: Long) {
        store.resolveAsk(id, allow = false, nowMs = clock())
        store.audit("approval:$id", "deny", "user_denied", "denied")
    }

    suspend fun pending(): List<PendingAsk> = store.pendingAsks(clock())
}
