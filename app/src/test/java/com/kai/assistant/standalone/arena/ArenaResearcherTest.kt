package com.kai.assistant.standalone.arena

import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.BrainResponse
import com.kai.assistant.standalone.LlmBrain
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaResearcherTest {
    @Test
    fun detectModeRoutesKeywords() {
        assertEquals(PhoneArenaMode.VIDEO, ArenaResearcher.detectMode("make a cinematic clip"))
        assertEquals(PhoneArenaMode.IMAGE, ArenaResearcher.detectMode("edit image of a sofa"))
        assertEquals(PhoneArenaMode.APP, ArenaResearcher.detectMode("interactive puzzle game"))
        assertEquals(PhoneArenaMode.TEXT, ArenaResearcher.detectMode("explain tidal forces"))
    }

    @Test
    fun slugifySanitizes() {
        assertEquals("hello-world", ArenaResearcher.slugify("Hello World!!!"))
        assertEquals("project", ArenaResearcher.slugify("@@@"))
    }

    @Test
    fun offlineResearchWithoutBrain() = runBlocking {
        val result = ArenaResearcher(brain = null).research("sliding puzzle game")
        assertEquals(PhoneArenaMode.APP, result.detectedMode)
        assertEquals("zip", result.expectedArtifactType)
        assertFalse(result.grounded)
        assertTrue(result.arenaPrompt.contains("sliding puzzle"))
        assertTrue(result.toJsonObject().has("research_summary"))
    }

    @Test
    fun groundedResearchUsesBrain() = runBlocking {
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                assertTrue(request.enableGoogleSearch)
                return BrainResponse(text = "Use large tiles and offline assets.", ok = true, grounded = true)
            }
        }
        val result = ArenaResearcher(brain).research("puzzle game")
        assertTrue(result.grounded)
        assertTrue(result.researchSummary.contains("large tiles"))
    }

    @Test
    fun parseStructuredJson() {
        val raw = """
            {"detected_mode":"text","project_slug":"moon","research_summary":"x",
             "arena_prompt":"p","expected_artifact_type":"md","grounded":true}
        """.trimIndent()
        val parsed = ArenaResearcher.parseStructured(raw)!!
        assertEquals(PhoneArenaMode.TEXT, parsed.detectedMode)
        assertEquals("moon", parsed.projectSlug)
        assertTrue(parsed.grounded)
    }
}
