package com.kai.assistant.standalone

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Direct Gemini generateContent client (REST). Mockable via [http] + [apiKeyProvider].
 * Never stores or logs the API key.
 */
class GeminiDirectClient(
    private val apiKeyProvider: () -> String,
    private val defaultModelProvider: () -> String = { StandaloneBrainPrefs.DEFAULT_FAST_MODEL },
    private val http: OkHttpClient = defaultClient(),
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
) : LlmBrain {

    override val id: String = "gemini-direct"

    override suspend fun generate(request: BrainRequest): BrainResponse = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider().trim()
        if (apiKey.isBlank()) {
            return@withContext BrainResponse(
                text = "",
                ok = false,
                error = "Gemini API key not set. Open Settings → On-Phone AI Brain.",
            )
        }
        val model = request.model?.takeIf { it.isNotBlank() } ?: defaultModelProvider()
        val body = buildRequestBody(request)
        val url = "$baseUrl/models/$model:generateContent"
        val httpRequest = Request.Builder()
            .url(url)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody(JSON))
            .build()
        try {
            http.newCall(httpRequest).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext BrainResponse(
                        text = "",
                        ok = false,
                        error = sanitizeError(raw, response.code),
                        model = model,
                    )
                }
                parseSuccess(raw, model)
            }
        } catch (t: Throwable) {
            BrainResponse(
                text = "",
                ok = false,
                error = "Gemini request failed: ${t.message ?: t.javaClass.simpleName}",
                model = model,
            )
        }
    }

    suspend fun testKey(model: String? = null): BrainResponse {
        return generate(
            BrainRequest(
                messages = listOf(BrainMessage(role = "user", text = "Reply with exactly: OK")),
                model = model,
                maxOutputTokens = 8,
            ),
        )
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun fromPrefs(prefs: StandaloneBrainPrefs): GeminiDirectClient =
            GeminiDirectClient(
                apiKeyProvider = { prefs.geminiApiKey },
                defaultModelProvider = { prefs.fastModel },
            )

        internal fun buildRequestBody(request: BrainRequest): JSONObject {
            val contents = JSONArray()
            for (msg in request.messages) {
                val role = when (msg.role.lowercase()) {
                    "assistant", "model" -> "model"
                    else -> "user"
                }
                val parts = JSONArray()
                if (!msg.imageBase64.isNullOrBlank()) {
                    parts.put(
                        JSONObject()
                            .put(
                                "inline_data",
                                JSONObject()
                                    .put("mime_type", msg.imageMime ?: "image/jpeg")
                                    .put("data", msg.imageBase64),
                            ),
                    )
                }
                if (msg.text.isNotBlank()) {
                    parts.put(JSONObject().put("text", msg.text))
                }
                if (parts.length() == 0) continue
                contents.put(JSONObject().put("role", role).put("parts", parts))
            }
            val root = JSONObject().put("contents", contents)
            request.systemInstruction?.takeIf { it.isNotBlank() }?.let { sys ->
                root.put(
                    "system_instruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", sys)),
                    ),
                )
            }
            if (request.enableGoogleSearch) {
                root.put(
                    "tools",
                    JSONArray().put(JSONObject().put("google_search", JSONObject())),
                )
            }
            val gen = JSONObject()
            request.temperature?.let { gen.put("temperature", it) }
            request.maxOutputTokens?.let { gen.put("maxOutputTokens", it) }
            if (gen.length() > 0) root.put("generationConfig", gen)
            return root
        }

        internal fun parseSuccess(raw: String, model: String): BrainResponse {
            val json = JSONObject(raw)
            val candidates = json.optJSONArray("candidates")
            val first = candidates?.optJSONObject(0)
            val content = first?.optJSONObject("content")
            val parts = content?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        val chunk = part.optString("text")
                        if (chunk.isNotBlank()) append(chunk)
                    }
                }
            }.trim()
            val grounded = first?.optJSONObject("groundingMetadata") != null ||
                raw.contains("\"groundingMetadata\"")
            if (text.isBlank()) {
                val block = first?.optJSONObject("finishReason")
                return BrainResponse(
                    text = "",
                    ok = false,
                    error = "Empty Gemini response${block?.let { " ($it)" } ?: ""}",
                    model = model,
                    grounded = grounded,
                )
            }
            return BrainResponse(
                text = text,
                ok = true,
                model = model,
                grounded = grounded,
            )
        }

        internal fun sanitizeError(raw: String, code: Int): String {
            val message = runCatching {
                JSONObject(raw).optJSONObject("error")?.optString("message")
            }.getOrNull()?.takeIf { !it.isNullOrBlank() }
            val base = message ?: "HTTP $code"
            // Never echo key-shaped fragments back to UI/logs.
            return base
                .replace(Regex("key=[^&\\s]+", RegexOption.IGNORE_CASE), "key=***")
                .replace(Regex("AIza[0-9A-Za-z\\-_]{10,}"), "AIza***")
                .take(280)
        }
    }
}
