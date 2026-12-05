package com.localassistant.driving

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** HTTPS only; no redirects, no cookies, no logging, no automatic retries. Call on an IO thread. */
class AssistantApiClient(private val store: SettingsStore) {
    private val client = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build()
    private val json = "application/json; charset=utf-8".toMediaType()
    private fun request(path: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val base = store.serverUrl.toHttpUrlOrNull() ?: error("Enter a valid HTTPS server origin")
        require(base.isHttps && base.username.isEmpty() && base.password.isEmpty() && base.encodedPath == "/" && base.query == null && base.fragment == null) { "Use an HTTPS origin without credentials or a path" }
        val token = store.accessToken
        require(token.isNotBlank() && !token.contains('\n') && !token.contains('\r')) { "Enter an access token" }
        val url = base.newBuilder().encodedPath(path).build()
        val builder = Request.Builder().url(url).header("Authorization", "Bearer $token").header("Accept", "application/json")
        if (method == "POST") builder.post((body ?: JSONObject()).toString().toRequestBody(json))
        if (method == "PUT") builder.put((body ?: JSONObject()).toString().toRequestBody(json))
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) error("Server HTTP ${response.code}")
            return JSONObject(response.body?.string() ?: error("Empty response"))
        }
    }
    fun status(): JSONObject = request("/api/driving/status")
    fun triage(name: String, number: String, app: String, text: String, recentlyScreened: Boolean): JSONObject = request("/api/driving/triage", "POST", JSONObject()
        .put("sender_name", name.take(200)).put("sender_number", number.take(64)).put("app_source", app.take(120))
        .put("message_text", text.take(2000)).put("recently_screened_call", recentlyScreened))
    fun logCall(name: String, number: String, decision: String, smsSubmitted: Boolean): JSONObject = request("/api/driving/log-call", "POST", JSONObject()
        .put("sender_name", name.take(200)).put("sender_number", number.take(64)).put("app_source", "android_phone")
        .put("decision", decision.take(100)).put("auto_replied", smsSubmitted))
    fun pushSettings(): JSONObject = request("/api/driving/settings", "PUT", JSONObject()
        .put("enabled", store.drivingEnabled).put("auto_reply_template", store.autoReplyText)
        .put("vip_numbers", org.json.JSONArray(store.vipNumbers)).put("repeat_caller_window_sec", 180))
}
