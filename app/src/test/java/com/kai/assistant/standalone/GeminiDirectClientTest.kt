package com.kai.assistant.standalone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiDirectClientTest {

    @Test
    fun buildRequestBodyIncludesGoogleSearchTool() {
        val body = GeminiDirectClient.buildRequestBody(
            BrainRequest(
                messages = listOf(BrainMessage(role = "user", text = "Who won?")),
                enableGoogleSearch = true,
                systemInstruction = "Be brief",
                maxOutputTokens = 64,
            ),
        )
        assertTrue(body.has("tools"))
        assertTrue(body.getJSONArray("tools").getJSONObject(0).has("google_search"))
        assertTrue(body.has("system_instruction"))
        assertEquals(64, body.getJSONObject("generationConfig").getInt("maxOutputTokens"))
    }

    @Test
    fun buildRequestBodySupportsInlineImage() {
        val body = GeminiDirectClient.buildRequestBody(
            BrainRequest(
                messages = listOf(
                    BrainMessage(
                        role = "user",
                        text = "Describe",
                        imageBase64 = "abc123",
                        imageMime = "image/png",
                    ),
                ),
            ),
        )
        val parts = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertTrue(parts.getJSONObject(0).has("inline_data"))
        assertEquals("image/png", parts.getJSONObject(0).getJSONObject("inline_data").getString("mime_type"))
    }

    @Test
    fun parseSuccessReadsTextAndGrounding() {
        val raw = """
            {
              "candidates": [{
                "content": {"parts": [{"text": "Hello from Gemini"}]},
                "groundingMetadata": {"searchEntryPoint": {}}
              }]
            }
        """.trimIndent()
        val parsed = GeminiDirectClient.parseSuccess(raw, "gemini-2.0-flash")
        assertTrue(parsed.ok)
        assertEquals("Hello from Gemini", parsed.text)
        assertTrue(parsed.grounded)
        assertEquals("gemini-2.0-flash", parsed.model)
    }

    @Test
    fun sanitizeErrorStripsKeyShapes() {
        val payload = JSONObject()
            .put(
                "error",
                JSONObject().put("message", "bad key=AIzaSyDummySecretValue1234567890 in request"),
            )
        val cleaned = GeminiDirectClient.sanitizeError(payload.toString(), 400)
        assertFalse(cleaned.contains("AIzaSyDummySecretValue1234567890"))
        assertTrue(cleaned.contains("AIza***") || cleaned.contains("key=***"))
    }
}
