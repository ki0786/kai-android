package com.kai.assistant.standalone.evolution

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLadderStore : LadderStore {
    val sticky = mutableMapOf<String, PermissionLevel>()
    val active = mutableMapOf<String, Pair<String, Long?>>()
    val asks = mutableListOf<PendingAsk>()
    val audits = mutableListOf<String>()
    private var nextId = 1L

    override suspend fun stickyPolicy(actionKey: String): PermissionLevel? = sticky[actionKey]

    override suspend fun setStickyPolicy(actionKey: String, level: PermissionLevel, prompt: String) {
        sticky[actionKey] = level
    }

    override suspend fun activeDecision(actionKey: String, nowMs: Long): String? {
        val row = active[actionKey] ?: return null
        val exp = row.second
        if (exp != null && exp <= nowMs) {
            active.remove(actionKey)
            return null
        }
        return row.first
    }

    override suspend fun insertAsk(actionKey: String, prompt: String, expiresAtMs: Long): Long {
        val id = nextId++
        asks += PendingAsk(id, actionKey, prompt, expiresAtMs)
        active[actionKey] = "ask" to expiresAtMs
        return id
    }

    override suspend fun resolveAsk(id: Long, allow: Boolean, nowMs: Long) {
        val ask = asks.firstOrNull { it.id == id } ?: return
        asks.removeAll { it.id == id }
        active[ask.actionKey] = if (allow) {
            "allow_once" to (nowMs + PermissionLadderPolicy.ASK_TTL_MS)
        } else {
            "deny" to nowMs
        }
    }

    override suspend fun pendingAsks(nowMs: Long): List<PendingAsk> =
        asks.filter { it.expiresAtMs == null || it.expiresAtMs!! > nowMs }

    override suspend fun audit(action: String, level: String, detail: String, outcome: String) {
        audits += "$level:$outcome:$action"
    }
}

class PermissionLadderTest {

    @Test
    fun denyOutranksAskNotifyAuto() {
        assertEquals(
            PermissionLevel.DENY,
            stricter(PermissionLevel.DENY, PermissionLevel.AUTO),
        )
        assertEquals(
            PermissionLevel.ASK,
            stricter(PermissionLevel.ASK, PermissionLevel.NOTIFY),
        )
        assertEquals(
            PermissionLevel.NOTIFY,
            stricter(PermissionLevel.NOTIFY, PermissionLevel.AUTO),
        )
    }

    @Test
    fun resolveLevelDenyWinsEvenWithAllowOnceStickyAsk() {
        val level = PermissionLadderPolicy.resolveLevel(
            stickyPolicy = PermissionLevel.ASK,
            activeDecision = "deny",
            defaultLevel = PermissionLevel.AUTO,
        )
        assertEquals(PermissionLevel.DENY, level)
    }

    @Test
    fun allowOnceElevatesToAuto() {
        val level = PermissionLadderPolicy.resolveLevel(
            stickyPolicy = PermissionLevel.ASK,
            activeDecision = "allow_once",
            defaultLevel = PermissionLevel.ASK,
        )
        assertEquals(PermissionLevel.AUTO, level)
    }

    @Test
    fun askCreatesTenMinutePending() = runBlocking {
        val store = FakeLadderStore()
        var now = 1_000_000L
        val ladder = PermissionLadder(store) { now }
        store.sticky["send_sms"] = PermissionLevel.ASK
        val verdict = ladder.evaluate("send_sms", prompt = "Send SMS?")
        assertTrue(verdict is LadderVerdict.NeedsAsk)
        val ask = verdict as LadderVerdict.NeedsAsk
        assertEquals(now + PermissionLadderPolicy.ASK_TTL_MS, ask.expiresAtMs)
        assertEquals(1, store.asks.size)
        assertTrue(store.audits.any { it.startsWith("ask:pending_ask") })
    }

    @Test
    fun approveThenAllowsWithoutNewAsk() = runBlocking {
        val store = FakeLadderStore()
        var now = 5_000L
        val ladder = PermissionLadder(store) { now }
        store.sticky["open_url"] = PermissionLevel.ASK
        val first = ladder.evaluate("open_url") as LadderVerdict.NeedsAsk
        val id = store.asks.single().id
        ladder.approve(id)
        now += 1_000L
        val second = ladder.evaluate("open_url")
        assertEquals(LadderVerdict.Allowed, second)
    }

    @Test
    fun autoAllowsAndAudits() = runBlocking {
        val store = FakeLadderStore()
        val ladder = PermissionLadder(store) { 10L }
        store.sticky["flashlight"] = PermissionLevel.AUTO
        assertEquals(LadderVerdict.Allowed, ladder.evaluate("flashlight"))
        assertTrue(store.audits.any { it.contains("auto:allowed") })
    }

    @Test
    fun notifyAllowsWithNotice() = runBlocking {
        val store = FakeLadderStore()
        val ladder = PermissionLadder(store) { 10L }
        store.sticky["brightness"] = PermissionLevel.NOTIFY
        val v = ladder.evaluate("brightness")
        assertTrue(v is LadderVerdict.AllowedWithNotify)
    }
}
