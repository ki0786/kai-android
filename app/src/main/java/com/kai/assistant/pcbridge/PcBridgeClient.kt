package com.kai.assistant.pcbridge

import android.content.Context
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
 * Phone → PC Tailscale bridge. Bearer only; no secrets in logs.
 * Call from an IO dispatcher.
 */
class PcBridgeClient(
    private val prefs: PcBridgePrefs,
    private val client: OkHttpClient = defaultClient(),
) {
    constructor(context: Context) : this(PcBridgePrefs(context.applicationContext))

    data class StatusResult(val ok: Boolean, val body: JSONObject?, val code: Int?, val error: String? = null)
    data class ChatResult(val ok: Boolean, val reply: String, val offline: Boolean)

    private fun request(path: String, method: String = "GET", body: JSONObject? = null): Pair<Int, JSONObject?> {
        require(prefs.isConfigured()) { "Configure Tailscale URL and access token in Settings" }
        val base = prefs.serverUrl.trimEnd('/')
        val token = prefs.accessToken
        require(token.isNotBlank() && '\n' !in token && '\r' !in token) { "Invalid access token" }
        val builder = Request.Builder()
            .url("$base$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        when (method) {
            "POST" -> builder.post((body ?: JSONObject()).toString().toRequestBody(JSON))
            "PUT" -> builder.put((body ?: JSONObject()).toString().toRequestBody(JSON))
            else -> builder.get()
        }
        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = text.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }
            return response.code to json
        }
    }

    suspend fun testConnection(): StatusResult = withContext(Dispatchers.IO) {
        try {
            val (code, json) = request("/api/kai-bridge/status")
            StatusResult(ok = code in 200..299 && json?.optBoolean("ok") == true, body = json, code = code)
        } catch (e: Exception) {
            StatusResult(ok = false, body = null, code = null, error = e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun status(): StatusResult = testConnection()

    suspend fun setToggles(
        desktopControl: Boolean? = null,
        screenCopilot: Boolean? = null,
        drivingMode: Boolean? = null,
        emergencyStop: Boolean? = null,
        resetStop: Boolean? = null,
    ): StatusResult = withContext(Dispatchers.IO) {
        try {
            val body = JSONObject()
            if (desktopControl != null) body.put("desktop_control", desktopControl)
            if (screenCopilot != null) body.put("screen_copilot", screenCopilot)
            if (drivingMode != null) body.put("driving_mode", drivingMode)
            if (emergencyStop != null) body.put("emergency_stop", emergencyStop)
            if (resetStop != null) body.put("reset_stop", resetStop)
            val (code, json) = request("/api/kai-bridge/toggles", "POST", body)
            StatusResult(ok = code in 200..299, body = json, code = code)
        } catch (e: Exception) {
            StatusResult(ok = false, body = null, code = null, error = e.message)
        }
    }

    suspend fun syncPreview(booksJson: JSONObject): StatusResult = withContext(Dispatchers.IO) {
        try {
            val (code, json) = request(
                "/api/kai-bridge/sync/preview",
                "POST",
                JSONObject().put("books", booksJson),
            )
            StatusResult(ok = code in 200..299, body = json, code = code)
        } catch (e: Exception) {
            StatusResult(ok = false, body = null, code = null, error = e.message)
        }
    }

    suspend fun syncApply(booksJson: JSONObject): StatusResult = withContext(Dispatchers.IO) {
        try {
            val (code, json) = request(
                "/api/kai-bridge/sync/apply",
                "POST",
                JSONObject().put("books", booksJson),
            )
            StatusResult(ok = code in 200..299, body = json, code = code)
        } catch (e: Exception) {
            StatusResult(ok = false, body = null, code = null, error = e.message)
        }
    }

    /** Hybrid escalate: PC FastAPI /api/chat with Bearer (Ollama/Gemini path). */
    suspend fun chatEscalate(messages: List<Pair<String, String>>): ChatResult = withContext(Dispatchers.IO) {
        try {
            val arr = JSONArray()
            for ((role, content) in messages) {
                arr.put(JSONObject().put("role", role).put("content", content))
            }
            val (code, json) = request(
                "/api/chat",
                "POST",
                JSONObject().put("messages", arr).put("provider", "ollama"),
            )
            if (code !in 200..299 || json == null) {
                return@withContext ChatResult(ok = false, reply = json?.optString("detail") ?: "PC bridge HTTP $code", offline = true)
            }
            val reply = json.optString("text").ifBlank {
                json.optString("reply")
            }.ifBlank {
                json.optJSONObject("message")?.optString("content").orEmpty()
            }.ifBlank { json.optString("content") }
            ChatResult(ok = reply.isNotBlank(), reply = reply.ifBlank { "Empty PC reply" }, offline = false)
        } catch (e: Exception) {
            ChatResult(ok = false, reply = e.message ?: "PC unreachable", offline = true)
        }
    }

    fun drivingStatus(): JSONObject {
        val (code, json) = request("/api/driving/status")
        if (code !in 200..299 || json == null) error("Driving status HTTP $code")
        return json
    }

    fun drivingTriage(name: String, number: String, app: String, text: String, recentlyScreened: Boolean): JSONObject {
        val (code, json) = request(
            "/api/driving/triage",
            "POST",
            JSONObject()
                .put("sender_name", name.take(200))
                .put("sender_number", number.take(64))
                .put("app_source", app.take(120))
                .put("message_text", text.take(2000))
                .put("recently_screened_call", recentlyScreened),
        )
        if (code !in 200..299 || json == null) error("Triage HTTP $code")
        return json
    }

    fun drivingLogCall(name: String, number: String, decision: String, smsSubmitted: Boolean): JSONObject {
        val (code, json) = request(
            "/api/driving/log-call",
            "POST",
            JSONObject()
                .put("sender_name", name.take(200))
                .put("sender_number", number.take(64))
                .put("app_source", "kai_android")
                .put("decision", decision.take(100))
                .put("auto_replied", smsSubmitted),
        )
        if (code !in 200..299 || json == null) error("Log call HTTP $code")
        return json
    }

    fun pushDrivingSettings(
        enabled: Boolean,
        autoReply: String,
        vipNumbers: List<String>,
        repeatSec: Int = 180,
    ): JSONObject {
        val (code, json) = request(
            "/api/driving/settings",
            "PUT",
            JSONObject()
                .put("enabled", enabled)
                .put("auto_reply_template", autoReply)
                .put("vip_numbers", JSONArray(vipNumbers))
                .put("repeat_caller_window_sec", repeatSec),
        )
        if (code !in 200..299 || json == null) error("Driving settings HTTP $code")
        return json
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }
}
