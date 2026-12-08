package com.kai.assistant.standalone.evolution.forge

/**
 * On-disk / in-memory skill layout: SKILL.md + script.js + test.js.
 * Personal only — never touches kai_books / biz_*.
 */
data class SkillPackage(
    val slug: String,
    val name: String,
    val skillMd: String,
    val scriptJs: String,
    val testJs: String,
    val version: Int = 1,
    val status: String = STATUS_DRAFT,
) {
    fun files(): Map<String, String> = mapOf(
        SKILL_MD to skillMd,
        SCRIPT_JS to scriptJs,
        TEST_JS to testJs,
    )

    companion object {
        const val SKILL_MD = "SKILL.md"
        const val SCRIPT_JS = "script.js"
        const val TEST_JS = "test.js"

        const val STATUS_DRAFT = "draft"
        const val STATUS_TESTING = "testing"
        const val STATUS_PROMOTED = "promoted"
        const val STATUS_DISABLED = "disabled"
        const val STATUS_FAILED = "failed"

        val SLUG_PATTERN = Regex("^[a-z][a-z0-9-]{0,62}[a-z0-9]$|^[a-z]$")

        fun isValidSlug(slug: String): Boolean =
            slug.isNotBlank() &&
                SLUG_PATTERN.matches(slug) &&
                !slug.contains("--") &&
                !slug.startsWith("-") &&
                !slug.endsWith("-")
    }
}

data class SkillTestCase(
    val name: String,
    val inputJson: String,
    val expectedJson: String,
)

data class SkillTestResult(
    val passed: Boolean,
    val caseName: String,
    val detail: String = "",
    val actualJson: String? = null,
)

data class SkillRunResult(
    val ok: Boolean,
    val outputJson: String = "",
    val error: String? = null,
)

data class StaticScanResult(
    val ok: Boolean,
    val findings: List<String> = emptyList(),
) {
    val summary: String
        get() = if (ok) "clean" else findings.joinToString("; ")
}

data class ForgeStage(
    val name: String,
    val ok: Boolean,
    val detail: String = "",
)
