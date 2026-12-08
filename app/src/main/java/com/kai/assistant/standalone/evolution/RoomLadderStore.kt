package com.kai.assistant.standalone.evolution

import android.content.Context
import com.kai.assistant.standalone.personal.EvoApprovalEntity
import com.kai.assistant.standalone.personal.EvoAuditLogEntity
import com.kai.assistant.standalone.personal.KaiPersonalDatabase

/**
 * Room-backed ladder store. Personal DB only — never touches kai_books / biz_*.
 *
 * Sticky policies use decision values deny|ask|notify|auto with null expiry.
 * Short-lived grants use allow_once / deny with expiresAtMs.
 */
class RoomLadderStore(
    context: Context,
) : LadderStore {
    private val db = KaiPersonalDatabase.get(context.applicationContext)

    override suspend fun stickyPolicy(actionKey: String): PermissionLevel? {
        return parsePermissionLevel(db.approvals().sticky(actionKey)?.decision)
    }

    override suspend fun setStickyPolicy(actionKey: String, level: PermissionLevel, prompt: String) {
        db.approvals().insert(
            EvoApprovalEntity(
                actionKey = actionKey,
                decision = level.name.lowercase(),
                prompt = prompt,
                expiresAtMs = null,
            ),
        )
    }

    override suspend fun activeDecision(actionKey: String, nowMs: Long): String? {
        db.approvals().purgeExpired(nowMs)
        return db.approvals().active(actionKey, nowMs)?.decision
    }

    override suspend fun insertAsk(actionKey: String, prompt: String, expiresAtMs: Long): Long {
        return db.approvals().insert(
            EvoApprovalEntity(
                actionKey = actionKey,
                decision = "ask",
                prompt = prompt,
                expiresAtMs = expiresAtMs,
            ),
        )
    }

    override suspend fun resolveAsk(id: Long, allow: Boolean, nowMs: Long) {
        val expires = if (allow) nowMs + PermissionLadderPolicy.ASK_TTL_MS else nowMs
        db.approvals().updateDecision(
            id = id,
            decision = if (allow) "allow_once" else "deny",
            expiresAtMs = expires,
        )
    }

    override suspend fun pendingAsks(nowMs: Long): List<PendingAsk> {
        db.approvals().purgeExpired(nowMs)
        return db.approvals().pendingAsks(nowMs).map {
            PendingAsk(
                id = it.id,
                actionKey = it.actionKey,
                prompt = it.prompt,
                expiresAtMs = it.expiresAtMs,
            )
        }
    }

    override suspend fun audit(action: String, level: String, detail: String, outcome: String) {
        db.auditLog().insert(
            EvoAuditLogEntity(
                action = action,
                level = level,
                detail = detail,
                outcome = outcome,
            ),
        )
    }
}

fun permissionLadder(context: Context): PermissionLadder =
    PermissionLadder(RoomLadderStore(context))
