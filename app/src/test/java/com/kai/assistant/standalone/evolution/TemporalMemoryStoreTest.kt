package com.kai.assistant.standalone.evolution

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeMemoryGateway : TemporalMemoryGateway {
    val rows = linkedMapOf<String, MemoryEntry>()

    override suspend fun all(): List<MemoryEntry> = rows.values.toList()

    override suspend fun upsert(entry: MemoryEntry) {
        rows[entry.key] = entry
    }

    override suspend fun deleteIfAllowed(key: String): Boolean {
        val entry = rows[key] ?: return false
        if (entry.invalidateNeverDelete) return false
        rows.remove(key)
        return true
    }
}

class TemporalMemoryStoreTest {

    @Test
    fun estimateTokensRoughlyCharsOverFour() {
        assertEquals(0, TemporalMemoryPolicy.estimateTokens(""))
        assertEquals(1, TemporalMemoryPolicy.estimateTokens("abcd"))
        assertEquals(3, TemporalMemoryPolicy.estimateTokens("abcdefghijk"))
    }

    @Test
    fun coreProfileRespectsBudgetAndKeepsNeverDelete() {
        val never = listOf(
            MemoryEntry("name", "Kaif", invalidateNeverDelete = true, tokenEstimate = 400),
            MemoryEntry("city", "Bengaluru", invalidateNeverDelete = true, tokenEstimate = 400),
        )
        val others = listOf(
            MemoryEntry("temp1", "x".repeat(2000), invalidateNeverDelete = false, tokenEstimate = 800),
            MemoryEntry("temp2", "y".repeat(2000), invalidateNeverDelete = false, tokenEstimate = 800),
        )
        val packed = TemporalMemoryPolicy.packCoreProfile(never, others, budget = 1500)
        assertTrue(packed.includedKeys.contains("name"))
        assertTrue(packed.includedKeys.contains("city"))
        assertTrue(packed.tokenCount <= 1500 || packed.truncated)
        // With 800+800 extras, at least one optional should be dropped under 1500 after 800 never-delete.
        assertTrue(packed.truncated || packed.includedKeys.size < 4)
    }

    @Test
    fun invalidateNeverDeletesProtectedRows() {
        val result = MemoryConsolidator.consolidate(
            entries = listOf(
                MemoryEntry("core_name", "Kaif", invalidateNeverDelete = true, category = "core"),
                MemoryEntry("scratch", "tmp", invalidateNeverDelete = false, category = "scratch"),
            ),
            staleKeys = setOf("core_name", "scratch"),
        )
        assertTrue(result.invalidatedKeys.contains("core_name"))
        assertTrue(result.skippedNeverDelete.contains("core_name"))
        assertTrue(result.deletedKeys.contains("scratch"))
        assertFalse(result.deletedKeys.contains("core_name"))
        assertTrue(result.packed.text.contains("[invalidated] Kaif"))
    }

    @Test
    fun storeRememberAndCoreProfile() = runBlocking {
        val gw = FakeMemoryGateway()
        val store = TemporalMemoryStore(gw)
        store.remember("name", "Kaif", neverDelete = true)
        store.remember("note", "hello", category = "scratch", neverDelete = false)
        val profile = store.coreProfile()
        assertTrue(profile.text.contains("name: Kaif"))
        assertTrue(profile.tokenCount <= TemporalMemoryPolicy.CORE_TOKEN_BUDGET || profile.truncated)
    }

    @Test
    fun storeInvalidateSoftOnNeverDelete() = runBlocking {
        val gw = FakeMemoryGateway()
        val store = TemporalMemoryStore(gw)
        store.remember("name", "Kaif", neverDelete = true)
        store.invalidate("name")
        assertTrue(gw.rows.containsKey("name"))
        assertTrue(TemporalMemoryPolicy.isInvalidated(gw.rows.getValue("name").value))
    }

    @Test
    fun storeInvalidateHardDeletesDisposable() = runBlocking {
        val gw = FakeMemoryGateway()
        val store = TemporalMemoryStore(gw)
        store.remember("tmp", "x", category = "scratch", neverDelete = false)
        store.invalidate("tmp")
        assertFalse(gw.rows.containsKey("tmp"))
    }
}
