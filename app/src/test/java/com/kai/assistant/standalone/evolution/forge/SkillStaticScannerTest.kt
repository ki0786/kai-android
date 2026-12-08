package com.kai.assistant.standalone.evolution.forge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkillStaticScannerTest {
    @Test
    fun cleanSeedPasses() {
        val scan = SkillStaticScanner.scan(SeedSkills.unitEmiCalculator())
        assertTrue(scan.summary, scan.ok)
    }

    @Test
    fun rejectsEval() {
        val pkg = SeedSkills.unitEmiCalculator().copy(
            scriptJs = "function run(input){ return eval(input.code); }",
        )
        val scan = SkillStaticScanner.scan(pkg)
        assertFalse(scan.ok)
    }

    @Test
    fun rejectsBizBooksReferenceInScript() {
        val pkg = SeedSkills.jsonCsvSummarizer().copy(
            scriptJs = SeedSkills.jsonCsvSummarizer().scriptJs + "\n// kai_books.json\n",
        )
        val scan = SkillStaticScanner.scan(pkg)
        assertFalse(scan.ok)
    }

    @Test
    fun rejectsSecretLikeToken() {
        val pkg = SeedSkills.unitEmiCalculator().copy(
            testJs = """var cases=[]; var api_key="sk-abcdefghijklmnopqrstuvwxyz";""",
        )
        val scan = SkillStaticScanner.scan(pkg)
        assertFalse(scan.ok)
    }
}
