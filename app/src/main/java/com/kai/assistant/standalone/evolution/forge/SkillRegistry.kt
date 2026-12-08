package com.kai.assistant.standalone.evolution.forge

import android.content.Context
import com.kai.assistant.standalone.personal.EvoSkillEntity
import com.kai.assistant.standalone.personal.KaiPersonalDatabase
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Hot-loadable registry of promoted skills from filesDir/kai_skills/.
 */
class SkillRegistry(
    private val disk: SkillDiskStore,
    private val persist: SkillPersist? = null,
    private val sandbox: JavaScriptSandbox = JavaScriptSandbox(),
) {
    private val cache = ConcurrentHashMap<String, SkillPackage>()

    fun reloadAll(): List<SkillPackage> {
        cache.clear()
        val loaded = disk.listPackages().filter { it.status == SkillPackage.STATUS_PROMOTED }
        loaded.forEach { cache[it.slug] = it }
        return loaded
    }

    fun hotLoad(pkg: SkillPackage): SkillPackage {
        require(pkg.status == SkillPackage.STATUS_PROMOTED) { "only promoted skills hot-load" }
        disk.write(pkg)
        cache[pkg.slug] = pkg
        return pkg
    }

    fun get(slug: String): SkillPackage? = cache[slug] ?: disk.read(slug)?.also {
        if (it.status == SkillPackage.STATUS_PROMOTED) cache[slug] = it
    }

    fun listPromoted(): List<SkillPackage> {
        if (cache.isEmpty()) reloadAll()
        return cache.values.sortedBy { it.slug }
    }

    fun indexForPrompt(maxTokensPerSkill: Int = 100): String {
        return listPromoted().joinToString("\n") { pkg ->
            val body = pkg.skillMd.lineSequence()
                .filterNot { it.startsWith("---") || it.startsWith("name:") }
                .joinToString(" ")
                .trim()
                .take(maxTokensPerSkill * 4)
            "${pkg.slug}: $body"
        }
    }

    fun run(slug: String, inputJson: String): SkillRunResult {
        val pkg = get(slug) ?: return SkillRunResult(ok = false, error = "skill not found: $slug")
        if (pkg.status != SkillPackage.STATUS_PROMOTED) {
            return SkillRunResult(ok = false, error = "skill not promoted: $slug")
        }
        return sandbox.runScript(pkg.scriptJs, inputJson)
    }

    suspend fun seedIfMissing() {
        for (seed in SeedSkills.ALL) {
            if (!disk.exists(seed.slug)) {
                disk.write(seed)
                cache[seed.slug] = seed
                persist?.upsert(seed)
            } else {
                val existing = disk.read(seed.slug)
                if (existing != null) {
                    cache[existing.slug] = existing
                }
            }
        }
    }

    companion object {
        fun skillsRoot(context: Context): File =
            File(context.applicationContext.filesDir, "kai_skills").apply { mkdirs() }

        fun create(context: Context): SkillRegistry {
            val disk = SkillDiskStore(skillsRoot(context))
            val db = KaiPersonalDatabase.get(context)
            val persist = RoomSkillPersist(db)
            return SkillRegistry(disk, persist)
        }
    }
}

interface SkillPersist {
    suspend fun upsert(pkg: SkillPackage)
    suspend fun all(): List<SkillPackage>
}

class RoomSkillPersist(
    private val db: KaiPersonalDatabase,
) : SkillPersist {
    override suspend fun upsert(pkg: SkillPackage) {
        val existing = db.skills().bySlug(pkg.slug)
        val now = System.currentTimeMillis()
        val entity = EvoSkillEntity(
            id = existing?.id ?: 0,
            slug = pkg.slug,
            name = pkg.name,
            status = pkg.status,
            skillMd = pkg.skillMd,
            scriptJs = pkg.scriptJs,
            testJs = pkg.testJs,
            version = pkg.version,
            createdAtMs = existing?.createdAtMs ?: now,
            updatedAtMs = now,
            promotedAtMs = if (pkg.status == SkillPackage.STATUS_PROMOTED) {
                existing?.promotedAtMs ?: now
            } else {
                existing?.promotedAtMs
            },
        )
        if (existing == null) db.skills().upsert(entity) else db.skills().update(entity)
    }

    override suspend fun all(): List<SkillPackage> =
        db.skills().all().map {
            SkillPackage(
                slug = it.slug,
                name = it.name,
                skillMd = it.skillMd,
                scriptJs = it.scriptJs,
                testJs = it.testJs,
                version = it.version,
                status = it.status,
            )
        }
}

/** In-memory persist for unit tests. */
class MemorySkillPersist : SkillPersist {
    private val rows = LinkedHashMap<String, SkillPackage>()
    override suspend fun upsert(pkg: SkillPackage) {
        rows[pkg.slug] = pkg
    }

    override suspend fun all(): List<SkillPackage> = rows.values.toList()
    fun get(slug: String): SkillPackage? = rows[slug]
}
