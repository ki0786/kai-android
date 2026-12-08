package com.kai.assistant.standalone.evolution

import android.content.Context
import com.kai.assistant.standalone.personal.EvoPreferenceEntity
import com.kai.assistant.standalone.personal.KaiPersonalDatabase

class RoomTemporalMemoryGateway(
    context: Context,
) : TemporalMemoryGateway {
    private val db = KaiPersonalDatabase.get(context.applicationContext)

    override suspend fun all(): List<MemoryEntry> =
        db.preferences().all().map {
            MemoryEntry(
                key = it.key,
                value = it.value,
                category = it.category,
                invalidateNeverDelete = it.invalidateNeverDelete,
                tokenEstimate = it.tokenEstimate,
                updatedAtMs = it.updatedAtMs,
            )
        }

    override suspend fun upsert(entry: MemoryEntry) {
        db.preferences().upsert(
            EvoPreferenceEntity(
                key = entry.key,
                value = entry.value,
                category = entry.category,
                invalidateNeverDelete = entry.invalidateNeverDelete,
                updatedAtMs = entry.updatedAtMs.coerceAtLeast(System.currentTimeMillis()),
                tokenEstimate = entry.tokenEstimate,
            ),
        )
    }

    override suspend fun deleteIfAllowed(key: String): Boolean =
        db.preferences().deleteIfAllowed(key) > 0
}

fun temporalMemoryStore(context: Context): TemporalMemoryStore =
    TemporalMemoryStore(RoomTemporalMemoryGateway(context))
