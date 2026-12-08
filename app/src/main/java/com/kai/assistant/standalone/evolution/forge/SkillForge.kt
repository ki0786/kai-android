package com.kai.assistant.standalone.evolution.forge

import com.kai.assistant.standalone.BrainMessage
import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.LlmBrain
import org.json.JSONObject

/**
 * Skill Forge pipeline: synthesize → static scan → test → ≤3 repair → promote + hot-load.
 */
class SkillForge(
    private val brain: LlmBrain,
    private val registry: SkillRegistry,
    private val sandbox: JavaScriptSandbox = JavaScriptSandbox(),
    private val persist: SkillPersist? = null,
    private val maxRepairs: Int = MAX_REPAIRS,
) {
    suspend fun forge(request: ForgeRequest): ForgeResult {
        val stages = mutableListOf<ForgeStage>()
        var repairs = 0

        val synthesized = synthesize(request)
        if (synthesized == null) {
            stages += ForgeStage("synthesize", false, "model returned unusable skill package")
            return ForgeResult(ok = false, stages = stages, error = "synthesize failed")
        }
        stages += ForgeStage("synthesize", true, synthesized.slug)

        var pkg = synthesized.copy(status = SkillPackage.STATUS_TESTING)
        persist?.upsert(pkg)

        while (true) {
            val scan = SkillStaticScanner.scan(pkg)
            if (!scan.ok) {
                stages += ForgeStage("static_scan", false, scan.summary)
                if (repairs >= maxRepairs) {
                    val failed = pkg.copy(status = SkillPackage.STATUS_FAILED)
                    persist?.upsert(failed)
                    return ForgeResult(
                        ok = false,
                        skill = failed,
                        stages = stages,
                        repairAttempts = repairs,
                        error = "static scan failed after $repairs repairs: ${scan.summary}",
                    )
                }
                val repaired = repair(pkg, "Static scan findings:\n${scan.findings.joinToString("\n")}")
                if (repaired == null) {
                    return ForgeResult(
                        ok = false,
                        skill = pkg,
                        stages = stages + ForgeStage("repair", false, "repair synthesize failed"),
                        repairAttempts = repairs,
                        error = "repair failed",
                    )
                }
                repairs++
                stages += ForgeStage("repair", true, "scan-repair #$repairs")
                pkg = repaired.copy(status = SkillPackage.STATUS_TESTING, version = pkg.version)
                persist?.upsert(pkg)
                continue
            }
            stages += ForgeStage("static_scan", true, "clean")

            val tests = sandbox.runTests(pkg.scriptJs, pkg.testJs)
            val failed = tests.filterNot { it.passed }
            if (failed.isEmpty()) {
                stages += ForgeStage("test", true, "${tests.size} passed")
                val promoted = promote(pkg)
                persist?.upsert(promoted)
                stages += ForgeStage("promote", true, promoted.slug)
                return ForgeResult(
                    ok = true,
                    skill = promoted,
                    stages = stages,
                    repairAttempts = repairs,
                )
            }

            val detail = failed.joinToString("\n") { "${it.caseName}: ${it.detail}" }
            stages += ForgeStage("test", false, detail)
            if (repairs >= maxRepairs) {
                val failedPkg = pkg.copy(status = SkillPackage.STATUS_FAILED)
                persist?.upsert(failedPkg)
                return ForgeResult(
                    ok = false,
                    skill = failedPkg,
                    stages = stages,
                    repairAttempts = repairs,
                    error = "tests failed after $repairs repairs",
                )
            }
            val repaired = repair(pkg, "Test failures:\n$detail")
            if (repaired == null) {
                return ForgeResult(
                    ok = false,
                    skill = pkg,
                    stages = stages + ForgeStage("repair", false, "repair synthesize failed"),
                    repairAttempts = repairs,
                    error = "repair failed",
                )
            }
            repairs++
            stages += ForgeStage("repair", true, "test-repair #$repairs")
            pkg = repaired.copy(status = SkillPackage.STATUS_TESTING, version = pkg.version)
            persist?.upsert(pkg)
        }
    }

    /**
     * Validate + promote an already-authored package (e.g. seeds) without LLM.
     */
    suspend fun forgeLocal(pkg: SkillPackage): ForgeResult {
        val stages = mutableListOf<ForgeStage>()
        stages += ForgeStage("synthesize", true, "local")
        val scan = SkillStaticScanner.scan(pkg)
        if (!scan.ok) {
            stages += ForgeStage("static_scan", false, scan.summary)
            return ForgeResult(ok = false, skill = pkg, stages = stages, error = scan.summary)
        }
        stages += ForgeStage("static_scan", true, "clean")
        val tests = sandbox.runTests(pkg.scriptJs, pkg.testJs)
        val failed = tests.filterNot { it.passed }
        if (failed.isNotEmpty()) {
            val detail = failed.joinToString("\n") { "${it.caseName}: ${it.detail}" }
            stages += ForgeStage("test", false, detail)
            return ForgeResult(ok = false, skill = pkg, stages = stages, error = detail)
        }
        stages += ForgeStage("test", true, "${tests.size} passed")
        val promoted = promote(pkg)
        persist?.upsert(promoted)
        stages += ForgeStage("promote", true, promoted.slug)
        return ForgeResult(ok = true, skill = promoted, stages = stages)
    }

    private fun promote(pkg: SkillPackage): SkillPackage {
        val promoted = pkg.copy(status = SkillPackage.STATUS_PROMOTED)
        registry.hotLoad(promoted)
        return promoted
    }

    private suspend fun synthesize(request: ForgeRequest): SkillPackage? {
        val prompt = buildString {
            appendLine("Create a KAI phone skill as JSON only with keys:")
            appendLine("slug, name, skillMd, scriptJs, testJs, version")
            appendLine("script.js MUST define function run(input).")
            appendLine("test.js MUST define var cases = [{name, input, expected}, ...].")
            appendLine("No eval, Java, network, secrets, or kai_books/biz_ access.")
            if (!request.slug.isNullOrBlank()) appendLine("slug must be: ${request.slug}")
            appendLine("Goal: ${request.goal}")
            if (request.hints.isNotBlank()) appendLine("Hints: ${request.hints}")
        }
        val response = brain.generate(
            BrainRequest(
                messages = listOf(BrainMessage("user", prompt)),
                systemInstruction = SYNTH_SYSTEM,
                temperature = 0.2,
                maxOutputTokens = 4096,
            ),
        )
        if (!response.ok) return null
        return parsePackage(response.text, preferredSlug = request.slug)
    }

    private suspend fun repair(pkg: SkillPackage, feedback: String): SkillPackage? {
        val prompt = buildString {
            appendLine("Repair this skill. Return JSON only with keys slug,name,skillMd,scriptJs,testJs,version.")
            appendLine("Keep slug=${pkg.slug}. Fix the issues below.")
            appendLine(feedback)
            appendLine("--- SKILL.md ---")
            appendLine(pkg.skillMd)
            appendLine("--- script.js ---")
            appendLine(pkg.scriptJs)
            appendLine("--- test.js ---")
            appendLine(pkg.testJs)
        }
        val response = brain.generate(
            BrainRequest(
                messages = listOf(BrainMessage("user", prompt)),
                systemInstruction = SYNTH_SYSTEM,
                temperature = 0.1,
                maxOutputTokens = 4096,
            ),
        )
        if (!response.ok) return null
        return parsePackage(response.text, preferredSlug = pkg.slug)
    }

    companion object {
        const val MAX_REPAIRS = 3

        private const val SYNTH_SYSTEM =
            "You author safe personal utility JS skills for KAI. Reply with a single JSON object only."

        fun parsePackage(raw: String, preferredSlug: String? = null): SkillPackage? {
            val jsonText = extractJsonObject(raw) ?: return null
            return try {
                val o = JSONObject(jsonText)
                val slug = (preferredSlug?.takeIf { it.isNotBlank() } ?: o.optString("slug"))
                    .trim()
                    .lowercase()
                if (!SkillPackage.isValidSlug(slug)) return null
                val name = o.optString("name").ifBlank { slug }
                val skillMd = o.optString("skillMd").ifBlank { o.optString("skill_md") }
                val scriptJs = o.optString("scriptJs").ifBlank { o.optString("script_js") }
                val testJs = o.optString("testJs").ifBlank { o.optString("test_js") }
                val version = o.optInt("version", 1).coerceAtLeast(1)
                if (skillMd.isBlank() || scriptJs.isBlank() || testJs.isBlank()) return null
                SkillPackage(
                    slug = slug,
                    name = name,
                    skillMd = skillMd,
                    scriptJs = scriptJs,
                    testJs = testJs,
                    version = version,
                    status = SkillPackage.STATUS_DRAFT,
                )
            } catch (_: Throwable) {
                null
            }
        }

        fun extractJsonObject(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
            val fence = Regex("""```(?:json)?\s*(\{[\s\S]*?})\s*```""", RegexOption.IGNORE_CASE)
            fence.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it.trim() }
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
            return null
        }
    }
}

data class ForgeRequest(
    val goal: String,
    val slug: String? = null,
    val hints: String = "",
)

data class ForgeResult(
    val ok: Boolean,
    val skill: SkillPackage? = null,
    val stages: List<ForgeStage> = emptyList(),
    val repairAttempts: Int = 0,
    val error: String? = null,
)
