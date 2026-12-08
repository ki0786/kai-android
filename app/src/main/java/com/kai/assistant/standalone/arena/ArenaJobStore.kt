package com.kai.assistant.standalone.arena

import android.content.Context
import com.kai.assistant.standalone.personal.ArenaJobEntity
import com.kai.assistant.standalone.personal.KaiPersonalDatabase
import java.io.File
import java.util.UUID

/**
 * Personal arena job files under filesDir/arena_jobs/ + Room arena_jobs rows.
 */
class ArenaJobStore(
    private val rootDir: File,
    private val db: KaiPersonalDatabase? = null,
) {
    init {
        rootDir.mkdirs()
    }

    fun root(): File = rootDir

    fun newJobKey(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun jobDir(jobKey: String, slug: String = "job"): File {
        require(jobKey.matches(Regex("^[a-zA-Z0-9_-]{4,64}$"))) { "invalid job key" }
        val safeSlug = ArenaResearcher.slugify(slug)
        val dir = File(rootDir, "${jobKey}_$safeSlug")
        require(dir.canonicalFile.parentFile == rootDir.canonicalFile) { "job path escape" }
        dir.mkdirs()
        return dir
    }

    suspend fun upsert(job: PhoneArenaJob) {
        db?.arenaJobs()?.upsert(
            ArenaJobEntity(
                jobKey = job.jobKey,
                title = job.title,
                status = job.status.apiValue,
                modality = job.modality.apiValue,
                reportMd = job.reportMd,
                localPath = job.localPath,
                previewUrl = job.previewRelative,
                createdAtMs = job.createdAtMs,
                updatedAtMs = job.updatedAtMs,
            ),
        )
        val path = job.localPath
        if (path.isBlank()) return
        val dir = File(path)
        dir.mkdirs()
        File(dir, "job.json").writeText(
            org.json.JSONObject()
                .put("jobKey", job.jobKey)
                .put("title", job.title)
                .put("idea", job.idea)
                .put("modality", job.modality.apiValue)
                .put("execution", job.execution.apiValue)
                .put("status", job.status.apiValue)
                .put("reportMd", job.reportMd)
                .put("localPath", job.localPath)
                .put("previewRelative", job.previewRelative)
                .put("arenaUrl", job.arenaUrl)
                .put("error", job.error)
                .put("researchJson", job.researchJson)
                .put("createdAtMs", job.createdAtMs)
                .put("updatedAtMs", job.updatedAtMs)
                .toString(2),
            Charsets.UTF_8,
        )
    }

    suspend fun listRecent(limit: Int = 20): List<PhoneArenaJob> {
        val fromDb = db?.arenaJobs()?.all()?.take(limit).orEmpty()
        if (fromDb.isNotEmpty()) {
            return fromDb.mapNotNull { entity ->
                val path = entity.localPath
                if (path.isBlank()) return@mapNotNull null
                readJobJson(File(path)) ?: PhoneArenaJob(
                    jobKey = entity.jobKey,
                    title = entity.title,
                    idea = entity.title,
                    modality = PhoneArenaMode.fromApi(entity.modality),
                    execution = PhoneArenaExecution.DIRECT_API,
                    status = statusFrom(entity.status),
                    reportMd = entity.reportMd,
                    localPath = entity.localPath,
                    previewRelative = entity.previewUrl,
                    createdAtMs = entity.createdAtMs,
                    updatedAtMs = entity.updatedAtMs,
                )
            }
        }
        return rootDir.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            ?.take(limit)
            ?.mapNotNull { readJobJson(it) }
            .orEmpty()
    }

    fun readJobJson(dir: File): PhoneArenaJob? {
        val meta = File(dir, "job.json")
        if (!meta.isFile) return null
        return try {
            val o = org.json.JSONObject(meta.readText(Charsets.UTF_8))
            PhoneArenaJob(
                jobKey = o.getString("jobKey"),
                title = o.optString("title"),
                idea = o.optString("idea"),
                modality = PhoneArenaMode.fromApi(o.optString("modality")),
                execution = when (o.optString("execution")) {
                    PhoneArenaExecution.WEBVIEW_ARENA.apiValue -> PhoneArenaExecution.WEBVIEW_ARENA
                    else -> PhoneArenaExecution.DIRECT_API
                },
                status = statusFrom(o.optString("status")),
                reportMd = o.optString("reportMd"),
                localPath = o.optString("localPath").ifBlank { dir.absolutePath },
                previewRelative = o.optString("previewRelative"),
                arenaUrl = o.optString("arenaUrl"),
                error = o.optString("error").takeIf { it.isNotBlank() },
                researchJson = o.optString("researchJson"),
                createdAtMs = o.optLong("createdAtMs"),
                updatedAtMs = o.optLong("updatedAtMs"),
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun statusFrom(raw: String): PhoneArenaStatus =
        PhoneArenaStatus.entries.firstOrNull { it.apiValue == raw } ?: PhoneArenaStatus.QUEUED

    companion object {
        fun create(context: Context): ArenaJobStore {
            val root = File(context.applicationContext.filesDir, "arena_jobs").apply { mkdirs() }
            return ArenaJobStore(root, KaiPersonalDatabase.get(context))
        }
    }
}
