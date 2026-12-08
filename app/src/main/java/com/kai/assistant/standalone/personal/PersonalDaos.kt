package com.kai.assistant.standalone.personal

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface EvoSkillDao {
    @Query("SELECT * FROM evo_skills ORDER BY updatedAtMs DESC")
    suspend fun all(): List<EvoSkillEntity>

    @Query("SELECT * FROM evo_skills WHERE slug = :slug LIMIT 1")
    suspend fun bySlug(slug: String): EvoSkillEntity?

    @Query("SELECT * FROM evo_skills WHERE status = :status ORDER BY updatedAtMs DESC")
    suspend fun byStatus(status: String): List<EvoSkillEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: EvoSkillEntity): Long

    @Update
    suspend fun update(entity: EvoSkillEntity)

    @Query("DELETE FROM evo_skills WHERE slug = :slug")
    suspend fun deleteBySlug(slug: String)
}

@Dao
interface EvoPreferenceDao {
    @Query("SELECT * FROM evo_preferences ORDER BY key ASC")
    suspend fun all(): List<EvoPreferenceEntity>

    @Query("SELECT * FROM evo_preferences WHERE `key` = :key LIMIT 1")
    suspend fun get(key: String): EvoPreferenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: EvoPreferenceEntity)

    @Query("DELETE FROM evo_preferences WHERE `key` = :key AND invalidateNeverDelete = 0")
    suspend fun deleteIfAllowed(key: String): Int

    @Query("SELECT COALESCE(SUM(tokenEstimate), 0) FROM evo_preferences")
    suspend fun totalTokenEstimate(): Int

    @Query("SELECT COALESCE(SUM(tokenEstimate), 0) FROM evo_preferences WHERE category = :category")
    suspend fun tokenEstimateForCategory(category: String): Int

    @Query("SELECT * FROM evo_preferences WHERE category = :category ORDER BY updatedAtMs DESC")
    suspend fun byCategory(category: String): List<EvoPreferenceEntity>

    @Query(
        """
        UPDATE evo_preferences
        SET value = :value, updatedAtMs = :updatedAtMs, tokenEstimate = :tokenEstimate
        WHERE `key` = :key
        """,
    )
    suspend fun updateValue(key: String, value: String, tokenEstimate: Int, updatedAtMs: Long): Int
}

@Dao
interface EvoApprovalDao {
    @Query("SELECT * FROM evo_approvals WHERE actionKey = :actionKey ORDER BY createdAtMs DESC LIMIT 1")
    suspend fun latest(actionKey: String): EvoApprovalEntity?

    @Query(
        """
        SELECT * FROM evo_approvals
        WHERE actionKey = :actionKey AND expiresAtMs IS NULL
        ORDER BY createdAtMs DESC LIMIT 1
        """,
    )
    suspend fun sticky(actionKey: String): EvoApprovalEntity?

    @Query(
        """
        SELECT * FROM evo_approvals
        WHERE actionKey = :actionKey
          AND (expiresAtMs IS NULL OR expiresAtMs > :nowMs)
        ORDER BY createdAtMs DESC LIMIT 1
        """,
    )
    suspend fun active(actionKey: String, nowMs: Long = System.currentTimeMillis()): EvoApprovalEntity?

    @Query(
        """
        SELECT * FROM evo_approvals
        WHERE decision = 'ask'
          AND (expiresAtMs IS NULL OR expiresAtMs > :nowMs)
        ORDER BY createdAtMs DESC
        """,
    )
    suspend fun pendingAsks(nowMs: Long = System.currentTimeMillis()): List<EvoApprovalEntity>

    @Query("SELECT * FROM evo_approvals WHERE decision = :decision ORDER BY createdAtMs DESC")
    suspend fun byDecision(decision: String): List<EvoApprovalEntity>

    @Insert
    suspend fun insert(entity: EvoApprovalEntity): Long

    @Query("UPDATE evo_approvals SET decision = :decision, expiresAtMs = :expiresAtMs WHERE id = :id")
    suspend fun updateDecision(id: Long, decision: String, expiresAtMs: Long?): Int

    @Query("DELETE FROM evo_approvals WHERE expiresAtMs IS NOT NULL AND expiresAtMs <= :nowMs")
    suspend fun purgeExpired(nowMs: Long = System.currentTimeMillis()): Int
}

@Dao
interface EvoAuditLogDao {
    @Insert
    suspend fun insert(entity: EvoAuditLogEntity): Long

    @Query("SELECT * FROM evo_audit_log ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun recent(limit: Int = 100): List<EvoAuditLogEntity>

    @Query("DELETE FROM evo_audit_log WHERE createdAtMs < :beforeMs")
    suspend fun purgeBefore(beforeMs: Long): Int
}

@Dao
interface ArenaJobDao {
    @Query("SELECT * FROM arena_jobs ORDER BY updatedAtMs DESC")
    suspend fun all(): List<ArenaJobEntity>

    @Query("SELECT * FROM arena_jobs WHERE jobKey = :jobKey LIMIT 1")
    suspend fun byKey(jobKey: String): ArenaJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ArenaJobEntity): Long

    @Query("DELETE FROM arena_jobs WHERE jobKey = :jobKey")
    suspend fun deleteByKey(jobKey: String)
}
