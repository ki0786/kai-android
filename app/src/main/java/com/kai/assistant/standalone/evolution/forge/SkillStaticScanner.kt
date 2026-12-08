package com.kai.assistant.standalone.evolution.forge

/**
 * Static scan before any skill script runs. Rejects Java escape, network, secrets,
 * and business-ledger references.
 */
object SkillStaticScanner {
    private val SLUG = SkillPackage.SLUG_PATTERN

    private val BANNED_CODE = listOf(
        Regex("""\beval\s*\("""),
        Regex("""\bFunction\s*\("""),
        Regex("""\bimportPackage\s*\("""),
        Regex("""\bPackages\b"""),
        Regex("""\bJava\s*\."""),
        Regex("""\bjava\s*\."""),
        Regex("""\bjavax\s*\."""),
        Regex("""\bandroid\s*\."""),
        Regex("""\brequire\s*\("""),
        Regex("""\bfetch\s*\("""),
        Regex("""\bXMLHttpRequest\b"""),
        Regex("""\bWebSocket\b"""),
        Regex("""\bprocess\s*\."""),
        Regex("""\bchild_process\b"""),
        Regex("""\bfs\s*\."""),
        Regex("""\b__proto__\b"""),
        Regex("""\bconstructor\s*\[\s*['"]return['"]"""),
        // Code must never touch business ledgers.
        Regex("""kai_books""", RegexOption.IGNORE_CASE),
        Regex("""\bbiz_"""),
        Regex("""(?i)(?:api[_-]?key|access[_-]?token|password|secret|authorization)\s*[:=]\s*["']?[^\s"']{8,}"""),
        Regex("""\b(?:sk-[A-Za-z0-9_-]{16,}|AIza[A-Za-z0-9_-]{30,}|ghp_[A-Za-z0-9]{20,})"""),
        Regex("""-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"""),
    )

    private val BANNED_DOCS = listOf(
        Regex("""(?i)(?:api[_-]?key|access[_-]?token|password|secret|authorization)\s*[:=]\s*["']?[^\s"']{8,}"""),
        Regex("""\b(?:sk-[A-Za-z0-9_-]{16,}|AIza[A-Za-z0-9_-]{30,}|ghp_[A-Za-z0-9]{20,})"""),
        Regex("""-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"""),
    )

    fun scan(pkg: SkillPackage): StaticScanResult {
        val findings = mutableListOf<String>()
        if (!SkillPackage.isValidSlug(pkg.slug)) {
            findings += "invalid slug"
        }
        if (pkg.name.isBlank()) findings += "empty name"
        if (pkg.skillMd.isBlank()) findings += "empty SKILL.md"
        if (pkg.scriptJs.isBlank()) findings += "empty script.js"
        if (pkg.testJs.isBlank()) findings += "empty test.js"
        if (pkg.scriptJs.length > 40_000) findings += "script.js too large"
        if (pkg.testJs.length > 40_000) findings += "test.js too large"
        if (pkg.skillMd.length > 20_000) findings += "SKILL.md too large"
        if ('\u0000' in pkg.scriptJs || '\u0000' in pkg.testJs || '\u0000' in pkg.skillMd) {
            findings += "nul byte present"
        }
        for (rule in BANNED_DOCS) {
            if (rule.containsMatchIn(pkg.skillMd)) {
                findings += "${SkillPackage.SKILL_MD} matches banned pattern: ${rule.pattern.take(48)}"
            }
        }
        for ((label, text) in listOf(
            SkillPackage.SCRIPT_JS to pkg.scriptJs,
            SkillPackage.TEST_JS to pkg.testJs,
        )) {
            for (rule in BANNED_CODE) {
                if (rule.containsMatchIn(text)) {
                    findings += "$label matches banned pattern: ${rule.pattern.take(48)}"
                }
            }
        }
        if (!pkg.scriptJs.contains(Regex("""\bfunction\s+run\s*\(""")) &&
            !pkg.scriptJs.contains(Regex("""\brun\s*=\s*function\s*\("""))
        ) {
            findings += "script.js missing function run(input)"
        }
        if (!pkg.testJs.contains(Regex("""\bcases\b"""))) {
            findings += "test.js missing cases array"
        }
        return StaticScanResult(ok = findings.isEmpty(), findings = findings.distinct())
    }

    fun scanSources(skillMd: String, scriptJs: String, testJs: String, slug: String = "tmp"): StaticScanResult {
        return scan(
            SkillPackage(
                slug = if (SLUG.matches(slug)) slug else "tmp-skill",
                name = slug,
                skillMd = skillMd,
                scriptJs = scriptJs,
                testJs = testJs,
            ),
        )
    }
}
