package com.kai.assistant.uiagent.planner

import com.kai.assistant.uiagent.HistoryEntry
import com.kai.assistant.uiagent.PlannerDecision
import com.kai.assistant.uiagent.UiAgentAction
import com.kai.assistant.uiagent.UiAgentMode
import com.kai.assistant.uiagent.UiTreeJson
import com.kai.assistant.uiagent.prefs.UiAgentPrefs
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Calls Gemini generateContent and parses a strict JSON action plan.
 * The API key is read from [UiAgentPrefs] only — never hardcoded.
 */
class GeminiUiPlannerClient(
    private val prefs: UiAgentPrefs,
    private val http: OkHttpClient = defaultClient(),
    private val endpointOverride: String? = null,
) {
    fun testKey(): Result<String> {
        if (!prefs.hasKey()) return Result.failure(IllegalStateException("No Gemini key saved"))
        return runCatching {
            val body = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK"))),
                    ),
                )
            val text = generate(body, prefs.fastModel)
            if (text.isBlank()) error("Empty response")
            "Key works"
        }
    }

    fun plan(
        goal: String,
        mode: UiAgentMode,
        tree: UiTreeJson,
        history: List<HistoryEntry>,
    ): PlannerDecision {
        if (!prefs.hasKey()) {
            return PlannerDecision("Missing Gemini key", UiAgentAction.Fail("Save a Gemini API key in Settings"))
        }
        val prompt = buildPrompt(goal, mode, tree, history)
        val body = JSONObject()
            .put(
                "contents",
                JSONArray().put(
                    JSONObject().put("role", "user").put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", prompt)),
                    ),
                ),
            )
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.2)
                    .put("responseMimeType", "application/json"),
            )
        val raw = generate(body, prefs.fastModel)
        return parseDecision(raw)
    }

    fun parseDecision(raw: String): PlannerDecision = parseForTest(raw)

    private fun generate(body: JSONObject, model: String): String {
        val key = prefs.geminiApiKey
        val base = endpointOverride
            ?: "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val url = if (base.contains("?")) "$base&key=$key" else "$base?key=$key"
        val request = Request.Builder()
            .url(url)
            .post(body.toString().toRequestBody(JSON))
            .header("Content-Type", "application/json")
            .build()
        http.newCall(request).execute().use { response ->
            val payload = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                error("Gemini HTTP ${response.code}")
            }
            val root = JSONObject(payload)
            val parts = root.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return ""
            val text = StringBuilder()
            for (i in 0 until parts.length()) {
                text.append(parts.optJSONObject(i)?.optString("text").orEmpty())
            }
            return text.toString()
        }
    }

    private fun buildPrompt(
        goal: String,
        mode: UiAgentMode,
        tree: UiTreeJson,
        history: List<HistoryEntry>,
    ): String {
        val modeHint = when (mode) {
            UiAgentMode.General -> "Pursue the user goal with the fewest safe taps."
            UiAgentMode.ReadAndSummarize ->
                "Do not tap. Read the tree and finish with done + a short spoken summary, " +
                    "or kai_internal speak_summary."
            UiAgentMode.ReelsVault ->
                "Save the current reel/link via kai_internal save_to_reels_vault " +
                    "(args url/title when visible), then done."
        }
        val historyBlock = if (history.isEmpty()) {
            "(none)"
        } else {
            history.joinToString("\n") { "- #${it.step} ${it.action} → ${it.result}" }
        }
        return """
You are KAI's on-device UI planner. Reply with JSON only matching this schema:
{"thought":"string","done":false,"summary":"","action":{"type":"click|type|scroll|back|home|recents|wait|open_app|kai_internal|done|fail","node_id":"","label":"","text":"","direction":"down","millis":800,"app_name":"","package":"","name":"","args":{},"summary":"","reason":""}}

Rules:
- Prefer node_id values from the tree.
- Never invent PINs, passwords, OTPs, or UPI secrets.
- Never click Pay / Send money / Delete / Uninstall without the user; the Kotlin SafetyGate will still block.
- Mode: $modeHint
- kai_internal names: enable_driving_mode, disable_driving_mode, save_to_reels_vault, speak_summary.

Goal: $goal

Recent steps:
$historyBlock

UI tree JSON:
${tree.json}
        """.trimIndent()
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        /** JVM unit-test helper — no network, no prefs. */
        fun parseForTest(raw: String): PlannerDecision {
            val jsonText = extractJson(raw)
            val obj = JSONObject(jsonText)
            val thought = obj.optString("thought", "")
            val done = obj.optBoolean("done", false)
            if (done) {
                return PlannerDecision(thought, UiAgentAction.Done(obj.optString("summary", thought)))
            }
            val actionObj = obj.optJSONObject("action")
                ?: return PlannerDecision(thought, UiAgentAction.Fail("Planner returned no action"))
            val type = actionObj.optString("type", "").lowercase()
            val action = when (type) {
                "click" -> UiAgentAction.Click(
                    nodeId = actionObj.optString("node_id"),
                    label = actionObj.optString("label"),
                )
                "type" -> UiAgentAction.Type(
                    nodeId = actionObj.optString("node_id"),
                    text = actionObj.optString("text"),
                )
                "scroll" -> UiAgentAction.Scroll(
                    direction = actionObj.optString("direction", "down"),
                    nodeId = actionObj.optString("node_id").ifBlank { null },
                )
                "back" -> UiAgentAction.Back
                "home" -> UiAgentAction.Home
                "recents" -> UiAgentAction.Recents
                "wait" -> UiAgentAction.Wait(actionObj.optLong("millis", 800L))
                "open_app" -> UiAgentAction.OpenApp(
                    appName = actionObj.optString("app_name"),
                    packageName = actionObj.optString("package").ifBlank { null },
                )
                "kai_internal" -> {
                    val argsObj = actionObj.optJSONObject("args")
                    val args = mutableMapOf<String, String>()
                    if (argsObj != null) {
                        argsObj.keys().forEach { key -> args[key] = argsObj.optString(key) }
                    }
                    UiAgentAction.KaiInternal(actionObj.optString("name"), args)
                }
                "done" -> UiAgentAction.Done(actionObj.optString("summary", thought))
                "fail" -> UiAgentAction.Fail(actionObj.optString("reason", "Planner failed"))
                else -> UiAgentAction.Fail("Unknown action type: $type")
            }
            return PlannerDecision(thought, action)
        }

        private fun extractJson(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.startsWith("{")) return trimmed
            val start = trimmed.indexOf('{')
            val end = trimmed.lastIndexOf('}')
            if (start >= 0 && end > start) return trimmed.substring(start, end + 1)
            error("No JSON object in planner response")
        }
    }
}
