package com.kai.assistant.standalone.evolution.forge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.Rule
import java.io.File

class SeedSkillsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun bothSeedsDefined() {
        assertEquals(2, SeedSkills.ALL.size)
        assertTrue(SeedSkills.ALL.any { it.slug == "unit-emi-calculator" })
        assertTrue(SeedSkills.ALL.any { it.slug == "json-csv-summarizer" })
    }

    @Test
    fun seedScriptsPassSandboxTests() {
        val sandbox = JavaScriptSandbox()
        for (seed in SeedSkills.ALL) {
            val scan = SkillStaticScanner.scan(seed)
            assertTrue("${seed.slug} scan: ${scan.summary}", scan.ok)
            val results = sandbox.runTests(seed.scriptJs, seed.testJs)
            assertTrue("${seed.slug} has cases", results.isNotEmpty())
            assertTrue(
                "${seed.slug} failures: ${results.filterNot { it.passed }}",
                results.all { it.passed },
            )
        }
    }

    @Test
    fun diskStoreRoundTripAndSeedIfMissing() {
        val root = tmp.newFolder("kai_skills")
        val disk = SkillDiskStore(root)
        val persist = MemorySkillPersist()
        val registry = SkillRegistry(disk, persist)
        kotlinx.coroutines.runBlocking {
            registry.seedIfMissing()
        }
        assertTrue(disk.exists("unit-emi-calculator"))
        assertTrue(disk.exists("json-csv-summarizer"))
        val reloaded = registry.reloadAll()
        assertEquals(2, reloaded.size)

        val emi = registry.run(
            "unit-emi-calculator",
            """{"principal":120000,"annualRatePercent":0,"months":12}""",
        )
        assertTrue(emi.ok)
        assertTrue(emi.outputJson.contains("10000"))
    }

    @Test
    fun forgeLocalPromotesSeed() {
        val root = tmp.newFolder("kai_skills2")
        val disk = SkillDiskStore(root)
        val persist = MemorySkillPersist()
        val registry = SkillRegistry(disk, persist)
        val forge = SkillForge(
            brain = object : com.kai.assistant.standalone.LlmBrain {
                override val id = "noop"
                override suspend fun generate(request: com.kai.assistant.standalone.BrainRequest) =
                    com.kai.assistant.standalone.BrainResponse("", false, "unused")
            },
            registry = registry,
            persist = persist,
        )
        val result = kotlinx.coroutines.runBlocking {
            forge.forgeLocal(SeedSkills.jsonCsvSummarizer())
        }
        assertTrue(result.error ?: "ok", result.ok)
        assertEquals(SkillPackage.STATUS_PROMOTED, result.skill?.status)
        assertTrue(File(root, "json-csv-summarizer/script.js").isFile)
    }
}
