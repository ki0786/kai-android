package com.kai.assistant.standalone.evolution.forge

import java.io.File

/**
 * Personal skill files under filesDir/kai_skills/<slug>/{SKILL.md,script.js,test.js}.
 * Path-safe: rejects traversal and invalid slugs.
 */
class SkillDiskStore(
    private val rootDir: File,
) {
    init {
        rootDir.mkdirs()
    }

    fun root(): File = rootDir

    fun skillDir(slug: String): File {
        require(SkillPackage.isValidSlug(slug)) { "invalid skill slug" }
        require(!slug.contains('/') && !slug.contains('\\') && !slug.contains("..")) { "skill path escape" }
        val root = rootDir.canonicalFile
        root.mkdirs()
        val dir = File(root, slug)
        require(dir.canonicalFile.parentFile == root) { "skill path escape" }
        return dir
    }

    fun exists(slug: String): Boolean {
        if (!SkillPackage.isValidSlug(slug)) return false
        val dir = skillDir(slug)
        return dir.resolve(SkillPackage.SKILL_MD).isFile &&
            dir.resolve(SkillPackage.SCRIPT_JS).isFile &&
            dir.resolve(SkillPackage.TEST_JS).isFile
    }

    fun write(pkg: SkillPackage) {
        require(SkillPackage.isValidSlug(pkg.slug)) { "invalid skill slug" }
        val dir = skillDir(pkg.slug)
        dir.mkdirs()
        for ((name, content) in pkg.files()) {
            require(name == SkillPackage.SKILL_MD || name == SkillPackage.SCRIPT_JS || name == SkillPackage.TEST_JS) {
                "invalid skill file"
            }
            val target = File(dir, name)
            val tmp = File(dir, ".$name.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
                tmp.delete()
            }
        }
        dir.resolve("meta.status").writeText(pkg.status, Charsets.UTF_8)
        dir.resolve("meta.version").writeText(pkg.version.toString(), Charsets.UTF_8)
        dir.resolve("meta.name").writeText(pkg.name, Charsets.UTF_8)
    }

    fun read(slug: String): SkillPackage? {
        if (!exists(slug)) return null
        val dir = skillDir(slug)
        val status = dir.resolve("meta.status").takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
            ?: SkillPackage.STATUS_DRAFT
        val version = dir.resolve("meta.version").takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()?.toIntOrNull()
            ?: 1
        val name = dir.resolve("meta.name").takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: slug
        return SkillPackage(
            slug = slug,
            name = name,
            skillMd = dir.resolve(SkillPackage.SKILL_MD).readText(Charsets.UTF_8),
            scriptJs = dir.resolve(SkillPackage.SCRIPT_JS).readText(Charsets.UTF_8),
            testJs = dir.resolve(SkillPackage.TEST_JS).readText(Charsets.UTF_8),
            version = version,
            status = status,
        )
    }

    fun listSlugs(): List<String> {
        if (!rootDir.isDirectory) return emptyList()
        return rootDir.listFiles()
            ?.filter { it.isDirectory && SkillPackage.isValidSlug(it.name) && exists(it.name) }
            ?.map { it.name }
            ?.sorted()
            .orEmpty()
    }

    fun listPackages(): List<SkillPackage> = listSlugs().mapNotNull { read(it) }

    fun delete(slug: String): Boolean {
        if (!SkillPackage.isValidSlug(slug)) return false
        val dir = skillDir(slug)
        if (!dir.exists()) return false
        return dir.deleteRecursively()
    }
}
