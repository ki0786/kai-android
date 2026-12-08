package com.kai.assistant.standalone.personal

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Personal evolution / arena tables for kai_personal.db.
 * Never store KGN business ledger data here.
 */
@Entity(
    tableName = "evo_skills",
    indices = [Index(value = ["slug"], unique = true)],
)
data class EvoSkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val slug: String,
    val name: String,
    val status: String = "draft", // draft | testing | promoted | disabled
    val skillMd: String = "",
    val scriptJs: String = "",
    val testJs: String = "",
    val version: Int = 1,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val promotedAtMs: Long? = null,
)

@Entity(tableName = "evo_preferences")
data class EvoPreferenceEntity(
    @PrimaryKey val key: String,
    val value: String,
    val category: String = "general",
    /** Preferences marked true must never be deleted by consolidation. */
    val invalidateNeverDelete: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val tokenEstimate: Int = 0,
)

@Entity(tableName = "evo_approvals")
data class EvoApprovalEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val actionKey: String,
    val decision: String, // deny | ask | notify | auto | allow_once
    val prompt: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val expiresAtMs: Long? = null,
)

@Entity(
    tableName = "evo_audit_log",
    indices = [Index(value = ["createdAtMs"])],
)
data class EvoAuditLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val action: String,
    val level: String = "info", // info | warn | deny | error
    val detail: String = "",
    val outcome: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "arena_jobs",
    indices = [Index(value = ["jobKey"], unique = true)],
)
data class ArenaJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobKey: String,
    val title: String,
    val status: String = "queued",
    val modality: String = "auto",
    val reportMd: String = "",
    val localPath: String = "",
    val previewUrl: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/** Schema contract constants used by unit tests (no Android Room runtime required). */
object KaiPersonalSchema {
    const val DATABASE_NAME = "kai_personal.db"
    const val VERSION = 1
    val TABLES = listOf(
        "evo_skills",
        "evo_preferences",
        "evo_approvals",
        "evo_audit_log",
        "arena_jobs",
    )
}
