package com.kai.assistant.arenahub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArenaHubClientParseTest {

    @Test
    fun stageAliases() {
        assertEquals(ArenaStage.Researching, ArenaStage.fromApi("researching"))
        assertEquals(ArenaStage.PromptReady, ArenaStage.fromApi("prompt_ready"))
        assertEquals(ArenaStage.RunningArena, ArenaStage.fromApi("running-arena"))
        assertEquals(ArenaStage.NeedsCaptcha, ArenaStage.fromApi("needs_captcha"))
        assertEquals(ArenaStage.Downloading, ArenaStage.fromApi("downloading"))
        assertEquals(ArenaStage.Packaging, ArenaStage.fromApi("packaging"))
        assertEquals(ArenaStage.Completed, ArenaStage.fromApi("done"))
    }

    @Test
    fun absoluteUrlHelper() {
        assertEquals(
            "https://kaif.tail1a52c8.ts.net/arena-previews/abc/",
            ArenaHubClient.absoluteOrNull("https://kaif.tail1a52c8.ts.net/arena-previews/abc/"),
        )
        assertEquals(null, ArenaHubClient.absoluteOrNull("/arena-previews/abc/"))
    }

    @Test
    fun modalityAliases() {
        assertEquals(ArenaModality.App, ArenaModality.fromApi("game"))
        assertEquals(ArenaModality.Video, ArenaModality.fromApi("mp4"))
        assertEquals(ArenaModality.Image, ArenaModality.fromApi("picture"))
        assertEquals(ArenaModality.Auto, ArenaModality.fromApi(null))
    }

    @Test
    fun friendlyErrorStripsJsonBlobs() {
        assertEquals("Arena Hub request failed", ArenaHubClient.friendlyError("""{"detail":"nope"}"""))
        assertEquals("PC offline", ArenaHubClient.friendlyError("PC offline"))
        assertEquals("Arena Hub unreachable", ArenaHubClient.friendlyError("  "))
    }

    @Test
    fun parseUrlsFromArrayAndObjects() {
        val arr = JSONArray()
            .put("https://kaif.tail1a52c8.ts.net/a.png")
            .put(JSONObject().put("url", "https://kaif.tail1a52c8.ts.net/b.png"))
            .put("not-a-url")
        val urls = ArenaHubClient.parseUrls(arr)
        assertEquals(2, urls.size)
        assertTrue(urls[0].endsWith("a.png"))
        assertTrue(urls[1].endsWith("b.png"))
    }

    @Test
    fun firstStringReadsAliases() {
        val obj = JSONObject().put("job_id", "abc123").put("status", "researching")
        assertEquals("abc123", ArenaHubClient.firstString(obj, "id", "job_id"))
        assertEquals("researching", ArenaHubClient.firstString(obj, "stage", "status"))
        assertEquals("", ArenaHubClient.firstString(obj, "missing"))
    }

    @Test
    fun terminalAndActiveFlags() {
        assertTrue(ArenaStage.Completed.isTerminal)
        assertTrue(ArenaStage.NeedsCaptcha.isActive)
        assertTrue(ArenaStage.PromptReady.isActive)
        assertTrue(ArenaStage.Packaging.isActive)
        assertFalse(ArenaStage.Researching.isTerminal)
    }

    @Test
    fun modalityAppMapsFromApiAliases() {
        assertEquals(ArenaModality.App, ArenaModality.fromApi("app"))
        assertEquals(ArenaModality.App, ArenaModality.fromApi("game"))
        assertEquals(ArenaModality.App, ArenaModality.fromApi("agent"))
    }

    @Test
    fun textJobDoesNotTreatMdDownloadAsZip() {
        val src = JSONObject()
            .put("job_id", "ab883ae2eafb4281bcb492f597be1db4")
            .put("stage", "completed")
            .put("modality", "text")
            .put("playable_url", "https://kaif.tail1a52c8.ts.net/arena-previews/ab883ae2eafb4281bcb492f597be1db4/")
            .put(
                "text_url",
                "https://kaif.tail1a52c8.ts.net/api/arena-hub/jobs/ab883ae2eafb4281bcb492f597be1db4/download/response.md",
            )
            .put(
                "download_url",
                "https://kaif.tail1a52c8.ts.net/api/arena-hub/jobs/ab883ae2eafb4281bcb492f597be1db4/download/response.md",
            )
        // Mimic parseJob zip/text selection rules used by ArenaHubClient.
        val zip = ArenaHubClient.firstUrl(src, "zip_url", "package_url", "zip")
            ?: ArenaHubClient.firstUrl(src, "download_url")?.takeIf { it.contains(".zip", ignoreCase = true) }
        val zipOk = zip?.takeIf { it.contains(".zip", ignoreCase = true) }
        val text = ArenaHubClient.firstUrl(src, "text_url", "response_url")
        assertEquals(null, zipOk)
        assertTrue(text!!.endsWith("response.md"))
        val snap = ArenaJobSnapshot(
            jobId = "ab883ae2eafb4281bcb492f597be1db4",
            stage = ArenaStage.Completed,
            modality = ArenaModality.Text,
            previewUrl = src.getString("playable_url"),
            textUrl = text,
        )
        assertEquals("Open text preview", snap.previewButtonLabel())
        assertFalse(snap.isPlayableApp)
    }
}
