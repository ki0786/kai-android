package com.kai.assistant.standalone.evolution

/**
 * Temporal personal memory for standalone brain.
 * Core profile is capped at [CORE_TOKEN_BUDGET] tokens.
 * Preferences marked invalidate-never-delete are never removed by consolidation.
 */
object TemporalMemoryPolicy {
    const val CORE_TOKEN_BUDGET = 1500
    const val CATEGORY_CORE = "core"
    const val INVALIDATED_PREFIX = "[invalidated] "

    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return (text.length + 3) / 4
    }

    /**
     * Pack entries newest-first until the budget is exhausted.
     * Never drops [neverDelete] entries from the candidate set when rebuilding —
     * callers must pass never-delete entries first, then fill with the rest.
     */
    fun packCoreProfile(
        neverDeleteEntries: List<MemoryEntry>,
        otherEntries: List<MemoryEntry>,
        budget: Int = CORE_TOKEN_BUDGET,
    ): PackedProfile {
        val included = mutableListOf<MemoryEntry>()
        var used = 0
        var truncated = false

        fun take(entry: MemoryEntry, force: Boolean): Boolean {
            val cost = entry.tokenEstimate.coerceAtLeast(estimateTokens(entry.value))
            if (!force && used + cost > budget) {
                truncated = true
                return false
            }
            if (force && used + cost > budget && included.isNotEmpty() && !entry.invalidateNeverDelete) {
                truncated = true
                return false
            }
            included += entry
            used += cost
            return true
        }

        for (entry in neverDeleteEntries) {
            // Never-delete core facts always attempt inclusion; if over budget, still keep them
            // and mark truncated so consolidation can shrink *other* entries next pass.
            take(entry, force = true)
        }
        for (entry in otherEntries) {
            if (!take(entry, force = false)) break
        }

        val text = included.joinToString("\n") { "${it.key}: ${it.value}" }
        return PackedProfile(
            text = text,
            tokenCount = used.coerceAtMost(budget.coerceAtLeast(used)),
            includedKeys = included.map { it.key },
            truncated = truncated || used > budget,
        )
    }

    /**
     * Invalidate a preference value in place. Never deletes when [invalidateNeverDelete] is true.
     */
    fun invalidateValue(current: String): String {
        val stripped = current.removePrefix(INVALIDATED_PREFIX)
        return INVALIDATED_PREFIX + stripped
    }

    fun isInvalidated(value: String): Boolean = value.startsWith(INVALIDATED_PREFIX)

    fun canHardDelete(invalidateNeverDelete: Boolean): Boolean = !invalidateNeverDelete
}

data class MemoryEntry(
    val key: String,
    val value: String,
    val category: String = TemporalMemoryPolicy.CATEGORY_CORE,
    val invalidateNeverDelete: Boolean = true,
    val tokenEstimate: Int = TemporalMemoryPolicy.estimateTokens(value),
    val updatedAtMs: Long = 0L,
)

data class PackedProfile(
    val text: String,
    val tokenCount: Int,
    val includedKeys: List<String>,
    val truncated: Boolean,
)

data class ConsolidationResult(
    val packed: PackedProfile,
    val invalidatedKeys: List<String>,
    val deletedKeys: List<String>,
    val skippedNeverDelete: List<String>,
)

/**
 * Pure consolidation step used by sleep-time WorkManager and unit tests.
 */
object MemoryConsolidator {
    fun consolidate(
        entries: List<MemoryEntry>,
        staleKeys: Set<String> = emptySet(),
        budget: Int = TemporalMemoryPolicy.CORE_TOKEN_BUDGET,
    ): ConsolidationResult {
        val invalidated = mutableListOf<String>()
        val deleted = mutableListOf<String>()
        val skipped = mutableListOf<String>()

        val afterInvalidate = entries.map { entry ->
            if (entry.key in staleKeys) {
                if (TemporalMemoryPolicy.canHardDelete(entry.invalidateNeverDelete)) {
                    deleted += entry.key
                    null
                } else {
                    invalidated += entry.key
                    skipped += entry.key
                    entry.copy(value = TemporalMemoryPolicy.invalidateValue(entry.value))
                }
            } else {
                entry
            }
        }.filterNotNull()

        val neverDelete = afterInvalidate
            .filter { it.invalidateNeverDelete || it.category == TemporalMemoryPolicy.CATEGORY_CORE }
            .sortedByDescending { it.updatedAtMs }
        val others = afterInvalidate
            .filterNot { it in neverDelete }
            .sortedByDescending { it.updatedAtMs }

        val packed = TemporalMemoryPolicy.packCoreProfile(neverDelete, others, budget)
        return ConsolidationResult(
            packed = packed,
            invalidatedKeys = invalidated,
            deletedKeys = deleted,
            skippedNeverDelete = skipped,
        )
    }
}

interface TemporalMemoryGateway {
    suspend fun all(): List<MemoryEntry>
    suspend fun upsert(entry: MemoryEntry)
    suspend fun deleteIfAllowed(key: String): Boolean
}

class TemporalMemoryStore(
    private val gateway: TemporalMemoryGateway,
) {
    suspend fun remember(
        key: String,
        value: String,
        category: String = TemporalMemoryPolicy.CATEGORY_CORE,
        neverDelete: Boolean = true,
    ) {
        gateway.upsert(
            MemoryEntry(
                key = key,
                value = value,
                category = category,
                invalidateNeverDelete = neverDelete,
                tokenEstimate = TemporalMemoryPolicy.estimateTokens(value),
                updatedAtMs = System.currentTimeMillis(),
            ),
        )
    }

    suspend fun invalidate(key: String) {
        val entry = gateway.all().firstOrNull { it.key == key } ?: return
        if (TemporalMemoryPolicy.canHardDelete(entry.invalidateNeverDelete)) {
            gateway.deleteIfAllowed(key)
        } else {
            gateway.upsert(
                entry.copy(
                    value = TemporalMemoryPolicy.invalidateValue(entry.value),
                    tokenEstimate = TemporalMemoryPolicy.estimateTokens(
                        TemporalMemoryPolicy.invalidateValue(entry.value),
                    ),
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun coreProfile(budget: Int = TemporalMemoryPolicy.CORE_TOKEN_BUDGET): PackedProfile {
        val all = gateway.all()
        val neverDelete = all.filter {
            it.invalidateNeverDelete || it.category == TemporalMemoryPolicy.CATEGORY_CORE
        }
        val others = all.filterNot { it in neverDelete }
        return TemporalMemoryPolicy.packCoreProfile(neverDelete, others, budget)
    }

    suspend fun runConsolidation(staleKeys: Set<String> = emptySet()): ConsolidationResult {
        val result = MemoryConsolidator.consolidate(gateway.all(), staleKeys)
        for (key in result.deletedKeys) {
            gateway.deleteIfAllowed(key)
        }
        for (key in result.invalidatedKeys) {
            val entry = gateway.all().firstOrNull { it.key == key } ?: continue
            gateway.upsert(
                entry.copy(
                    value = TemporalMemoryPolicy.invalidateValue(
                        entry.value.removePrefix(TemporalMemoryPolicy.INVALIDATED_PREFIX),
                    ),
                    updatedAtMs = System.currentTimeMillis(),
                ),
            )
        }
        return result
    }
}
