package com.kai.assistant.standalone.evolution.forge

import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.BrainResponse
import com.kai.assistant.standalone.LlmBrain
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SkillForgeTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun parsePackageFromFencedJson() {
        val raw = """
            Sure.
            ```json
            {
              "slug": "hello-skill",
              "name": "Hello",
              "skillMd": "# Hello",
              "scriptJs": "function run(input){ return {ok:true}; }",
              "testJs": "var cases=[{input:{}, expected:{ok:true}}];",
              "version": 1
            }
            ```
        """.trimIndent()
        val pkg = SkillForge.parsePackage(raw)
        assertEquals("hello-skill", pkg?.slug)
        assertTrue(pkg!!.scriptJs.contains("function run"))
    }

    @Test
    fun forgeSynthesizeScanTestPromote() = runBlocking {
        val seed = SeedSkills.unitEmiCalculator()
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                val body = JSONObject()
                    .put("slug", seed.slug)
                    .put("name", seed.name)
                    .put("skillMd", seed.skillMd)
                    .put("scriptJs", seed.scriptJs)
                    .put("testJs", seed.testJs)
                    .put("version", 1)
                    .toString()
                return BrainResponse(text = body, ok = true)
            }
        }
        val disk = SkillDiskStore(tmp.newFolder("skills"))
        val persist = MemorySkillPersist()
        val registry = SkillRegistry(disk, persist)
        val forge = SkillForge(brain, registry, persist = persist)
        val result = forge.forge(ForgeRequest(goal = "EMI calculator", slug = seed.slug))
        assertTrue(result.error ?: "ok", result.ok)
        assertEquals(0, result.repairAttempts)
        assertTrue(result.stages.any { it.name == "static_scan" && it.ok })
        assertTrue(result.stages.any { it.name == "test" && it.ok })
        assertTrue(result.stages.any { it.name == "promote" && it.ok })
        assertEquals(SkillPackage.STATUS_PROMOTED, persist.get(seed.slug)?.status)
        assertTrue(registry.listPromoted().any { it.slug == seed.slug })
    }

    @Test
    fun forgeRepairsUpToThreeThenFails() = runBlocking {
        var calls = 0
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                calls++
                // Always return a package that fails static scan (eval).
                val body = JSONObject()
                    .put("slug", "bad-skill")
                    .put("name", "Bad")
                    .put("skillMd", "---\nname: bad-skill\ndescription: x\n---\nbody")
                    .put("scriptJs", "function run(input){ return eval('1'); }")
                    .put("testJs", "var cases=[{input:{}, expected:1}];")
                    .put("version", 1)
                    .toString()
                return BrainResponse(text = body, ok = true)
            }
        }
        val disk = SkillDiskStore(tmp.newFolder("skills-bad"))
        val registry = SkillRegistry(disk, MemorySkillPersist())
        val forge = SkillForge(brain, registry, maxRepairs = 3)
        val result = forge.forge(ForgeRequest(goal = "break things", slug = "bad-skill"))
        assertFalse(result.ok)
        assertEquals(3, result.repairAttempts)
        assertTrue(calls >= 4) // 1 synthesize + 3 repairs
    }

    @Test
    fun forgeRepairsThenSucceeds() = runBlocking {
        val good = SeedSkills.jsonCsvSummarizer()
        var calls = 0
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                calls++
                val pkg = if (calls == 1) {
                    good.copy(scriptJs = "function run(input){ return eval('1'); }")
                } else {
                    good
                }
                val body = JSONObject()
                    .put("slug", pkg.slug)
                    .put("name", pkg.name)
                    .put("skillMd", pkg.skillMd)
                    .put("scriptJs", pkg.scriptJs)
                    .put("testJs", pkg.testJs)
                    .put("version", 1)
                    .toString()
                return BrainResponse(text = body, ok = true)
            }
        }
        val disk = SkillDiskStore(tmp.newFolder("skills-fix"))
        val persist = MemorySkillPersist()
        val registry = SkillRegistry(disk, persist)
        val forge = SkillForge(brain, registry, persist = persist)
        val result = forge.forge(ForgeRequest(goal = "summarizer", slug = good.slug))
        assertTrue(result.error ?: "ok", result.ok)
        assertEquals(1, result.repairAttempts)
        assertTrue(calls >= 2)
    }
}
