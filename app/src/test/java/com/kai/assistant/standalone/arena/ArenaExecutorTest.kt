package com.kai.assistant.standalone.arena

import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.BrainResponse
import com.kai.assistant.standalone.LlmBrain
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ArenaExecutorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun store() = ArenaJobStore(tmp.newFolder("arena_jobs"), db = null)

    @Test
    fun directApiFailsClearlyWithoutKey() = runBlocking {
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest) =
                BrainResponse("should not call", ok = true)
        }
        val executor = ArenaExecutor(
            brain = brain,
            store = store(),
            researcher = ArenaResearcher(null),
            apiKeyProvider = { "" },
        )
        val result = executor.run("write a short essay about rain", PhoneArenaMode.TEXT)
        assertFalse(result.ok)
        assertTrue(result.error!!.contains("API key", ignoreCase = true))
        assertEquals(PhoneArenaStatus.FAILED, result.job?.status)
    }

    @Test
    fun directApiRejectsFakeImagePlaceholder() = runBlocking {
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest) =
                BrainResponse("ignored", ok = true)
        }
        val executor = ArenaExecutor(
            brain = brain,
            store = store(),
            researcher = ArenaResearcher(null),
            apiKeyProvider = { "test-key-not-real" },
        )
        val result = executor.run("generate a photo of a cat", PhoneArenaMode.IMAGE)
        assertFalse(result.ok)
        assertTrue(result.error!!.contains("does not generate", ignoreCase = true))
    }

    @Test
    fun directApiWritesHtmlAppPackage() = runBlocking {
        val html = """
            <!doctype html><html><head><meta charset="utf-8"/><title>P</title></head>
            <body><div id="board">play</div><button>Restart</button></body></html>
        """.trimIndent()
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                // Research call may enable grounding; execute call returns HTML.
                return if (request.enableGoogleSearch) {
                    BrainResponse("research notes", ok = true, grounded = true)
                } else {
                    BrainResponse(html, ok = true)
                }
            }
        }
        // Use researcher with null brain so mode detection is local; executor brain for Mode B.
        val executor = ArenaExecutor(
            brain = brain,
            store = store(),
            researcher = ArenaResearcher(null),
            apiKeyProvider = { "present" },
        )
        val result = executor.run("make a puzzle game", PhoneArenaMode.APP)
        assertTrue(result.error ?: "ok", result.ok)
        assertEquals(PhoneArenaStatus.COMPLETED, result.job?.status)
        val dir = File(result.job!!.localPath)
        assertTrue(File(dir, "preview/index.html").isFile)
        assertTrue(File(dir, "package.zip").isFile)
        assertTrue(File(dir, "preview/index.html").readText().contains("board"))
    }

    @Test
    fun modeAPreparesArenaUrlAndLanding() = runBlocking {
        val brain = object : LlmBrain {
            override val id = "noop"
            override suspend fun generate(request: BrainRequest) =
                BrainResponse("", false, "unused")
        }
        val executor = ArenaExecutor(
            brain = brain,
            store = store(),
            researcher = ArenaResearcher(null),
            apiKeyProvider = { "" },
        )
        val result = executor.run(
            "interactive tool",
            PhoneArenaMode.APP,
            PhoneArenaExecution.WEBVIEW_ARENA,
        )
        assertTrue(result.ok)
        assertEquals(PhoneArenaStatus.NEEDS_CAPTCHA, result.job?.status)
        assertEquals("https://arena.ai/agent", result.job?.arenaUrl)
        assertTrue(File(result.job!!.localPath, "preview/index.html").isFile)
        assertTrue(File(result.job!!.localPath, "arena_prompt.txt").isFile)
    }

    @Test
    fun stripFencesAndLooksLikeHtml() {
        val fenced = "```html\n<html><body>x</body></html>\n```"
        assertTrue(ArenaExecutor.looksLikeHtml(ArenaExecutor.stripFences(fenced)))
        assertFalse(ArenaExecutor.looksLikeHtml("just text"))
    }

    @Test
    fun badGeminiKeySurfacesSanitizedError() = runBlocking {
        val brain = object : LlmBrain {
            override val id = "fake"
            override suspend fun generate(request: BrainRequest): BrainResponse {
                if (request.enableGoogleSearch) {
                    return BrainResponse("notes", ok = true)
                }
                return BrainResponse(
                    "",
                    ok = false,
                    error = "HTTP 400 key=AIzaSyDummyKeyValue1234567890",
                )
            }
        }
        val executor = ArenaExecutor(
            brain = brain,
            store = store(),
            researcher = ArenaResearcher(null),
            apiKeyProvider = { "present" },
        )
        val result = executor.run("explain gravity", PhoneArenaMode.TEXT)
        assertFalse(result.ok)
        assertFalse(result.error!!.contains("AIzaSyDummy"))
        assertTrue(result.error!!.contains("AIza***") || result.error!!.contains("key=***"))
    }
}
