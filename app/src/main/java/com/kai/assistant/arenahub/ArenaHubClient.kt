package com.kai.assistant.arenahub

import android.content.Context
import android.util.Log
import com.kai.assistant.pcbridge.PcBridgePrefs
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
 * Phone → PC Arena Hub API over Tailscale.
 *
 * Scaffolded against the typical MERGE_INTO_KAI contract:
 * - `POST /api/arena-hub/jobs`
 * - `GET  /api/arena-hub/jobs/{job_id}`
 * - `POST /api/arena-hub/jobs/{job_id}/cancel`
 * - `POST /api/arena-hub/jobs/{job_id}/resume`
 * - Playable previews at `{base}/arena-previews/{job_id}/`
 *
 * Align parsers when `docs/kai-arena-hub-backend-notes.md` lands.
 */
class ArenaHubClient(
    private val prefs: PcBridgePrefs,
    private val client: OkHttpClient = defaultClient(),
) {
    constructor(context: Context) : this(PcBridgePrefs(context.applicationContext))

    data class Result(
        val ok: Boolean,
        val job: ArenaJobSnapshot? = null,
        val code: Int? = null,
        val error: String? = null,
    )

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

    suspend fun createJob(
        idea: String,
        modality: ArenaModality = ArenaModality.Auto,
        refs: List<ArenaRefUpload> = emptyList(),
    ): Result = withContext(Dispatchers.IO) {
        try {
            val trimmed = idea.trim()
            require(trimmed.isNotBlank()) { "Idea is empty" }
            val body = JSONObject()
                .put("idea", trimmed.take(8_000))
                .put("modality", modality.apiValue)
                .put("prompt", trimmed.take(8_000))
                .put("mode", modality.apiValue)
            if (refs.isNotEmpty()) {
                val arr = JSONArray()
                for (ref in refs.take(4)) {
                    arr.put(
                        JSONObject()
                            .put("name", ref.name.take(120))
                            .put("mime", ref.mime.take(80))
                            .put("data_base64", ref.dataBase64)
                            .put("content_base64", ref.dataBase64),
                    )
                }
                body.put("refs", arr)
                body.put("references", arr)
            }
            val (code, json) = request("/api/arena-hub/jobs", "POST", body)
            parseJobResult(code, json, fallbackIdea = trimmed, fallbackModality = modality)
        } catch (e: Exception) {
            Log.w(TAG, "createJob failed: ${e.javaClass.simpleName}")
            Result(ok = false, error = friendlyError(e.message))
        }
    }

    suspend fun getJob(jobId: String): Result = withContext(Dispatchers.IO) {
        try {
            val id = jobId.trim()
            require(id.isNotBlank()) { "Missing job id" }
            val (code, json) = request("/api/arena-hub/jobs/${id.encodePath()}")
            parseJobResult(code, json)
        } catch (e: Exception) {
            Log.w(TAG, "getJob failed: ${e.javaClass.simpleName}")
            Result(ok = false, error = friendlyError(e.message))
        }
    }

    suspend fun cancelJob(jobId: String): Result = withContext(Dispatchers.IO) {
        jobAction(jobId, "cancel")
    }

    suspend fun resumeJob(jobId: String): Result = withContext(Dispatchers.IO) {
        jobAction(jobId, "resume")
    }

    data class DownloadResult(
        val ok: Boolean,
        val bytes: ByteArray? = null,
        val code: Int? = null,
        val error: String? = null,
    )

    /** Bearer GET for absolute `/api/arena-hub/.../download/...` (and other artifact) URLs. */
    suspend fun downloadAuthorized(url: String): DownloadResult = withContext(Dispatchers.IO) {
        try {
            require(prefs.isConfigured()) { "Configure Tailscale URL and access token in Settings" }
            val token = prefs.accessToken
            require(token.isNotBlank()) { "Invalid access token" }
            val absolute = url.trim()
            require(absolute.startsWith("http://") || absolute.startsWith("https://")) {
                "Download URL must be absolute"
            }
            val req = Request.Builder()
                .url(absolute)
                .header("Authorization", "Bearer $token")
                .header("Accept", "*/*")
                .get()
                .build()
            client.newCall(req).execute().use { response ->
                val body = response.body?.bytes()
                if (response.code !in 200..299 || body == null) {
                    return@withContext DownloadResult(
                        ok = false,
                        code = response.code,
                        error = friendlyError("Download HTTP ${response.code}"),
                    )
                }
                DownloadResult(ok = true, bytes = body, code = response.code)
            }
        } catch (e: Exception) {
            Log.w(TAG, "downloadAuthorized failed: ${e.javaClass.simpleName}")
            DownloadResult(ok = false, error = friendlyError(e.message))
        }
    }

    private suspend fun jobAction(jobId: String, action: String): Result = withContext(Dispatchers.IO) {
        try {
            val id = jobId.trim()
            require(id.isNotBlank()) { "Missing job id" }
            val (code, json) = request("/api/arena-hub/jobs/${id.encodePath()}/$action", "POST", JSONObject())
            parseJobResult(code, json)
        } catch (e: Exception) {
            Log.w(TAG, "$action failed: ${e.javaClass.simpleName}")
            Result(ok = false, error = friendlyError(e.message))
        }
    }

    fun previewUrlFor(jobId: String): String {
        val base = prefs.serverUrl.trimEnd('/')
        return "$base/arena-previews/${jobId.trim().trim('/')}/"
    }

    private fun parseJobResult(
        code: Int,
        json: JSONObject?,
        fallbackIdea: String = "",
        fallbackModality: ArenaModality = ArenaModality.Auto,
    ): Result {
        if (code !in 200..299 || json == null) {
            val detail = json?.optString("detail").orEmpty().ifBlank {
                json?.optString("error").orEmpty()
            }.ifBlank { json?.optString("message").orEmpty() }
                .ifBlank { "Arena Hub HTTP $code" }
            return Result(ok = false, code = code, error = friendlyError(detail))
        }
        val job = parseJob(json, fallbackIdea, fallbackModality) ?: return Result(
            ok = false,
            code = code,
            error = "Arena Hub reply had no job id",
        )
        return Result(ok = true, job = job, code = code)
    }

    private fun parseJob(
        json: JSONObject,
        fallbackIdea: String,
        fallbackModality: ArenaModality,
    ): ArenaJobSnapshot? {
        val nested = json.optJSONObject("job")
        val src = nested ?: json
        val jobId = firstString(src, "job_id", "id", "jobId").ifBlank {
            firstString(json, "job_id", "id", "jobId")
        }
        if (jobId.isBlank()) return null
        // Prefer `stage` for UI; fall back to lifecycle `status` only when stage absent.
        val stageRaw = firstString(src, "stage").ifBlank {
            firstString(json, "stage")
        }.ifBlank {
            firstString(src, "status", "state", "phase")
        }.ifBlank {
            firstString(json, "status", "state", "phase")
        }
        val modality = ArenaModality.fromApi(
            firstString(src, "modality", "mode", "type").ifBlank {
                firstString(json, "modality", "mode", "type")
            }.ifBlank { fallbackModality.apiValue },
        )
        val idea = firstString(src, "idea", "prompt", "query").ifBlank { fallbackIdea }
        val message = firstString(src, "message", "status_text", "detail", "summary")
        val error = firstString(src, "error", "failure", "fail_reason").ifBlank { null }
        // Prefer absolute playable_url; relative preview_url is same-origin only.
        // Always fall back to public /arena-previews/{id}/ — never Bearer /api/.../download.
        val preview = firstUrl(src, "playable_url", "playable")
            ?: absoluteOrNull(firstString(src, "preview_url", "preview"))
            ?: previewUrlFor(jobId)
        val video = firstUrl(src, "video_url", "mp4_url", "video", "mp4")
        // Do not treat download_url as zip — text jobs used to put response.md there.
        val zipCandidate = firstUrl(src, "zip_url", "package_url", "zip")
            ?: firstUrl(src, "download_url")?.takeIf { it.contains(".zip", ignoreCase = true) }
        val zip = zipCandidate?.takeIf { it.contains(".zip", ignoreCase = true) }
        val text = firstUrl(src, "text_url", "response_url")
            ?: firstUrl(src, "download_url")?.takeIf {
                it.contains(".md", ignoreCase = true) || it.contains("response", ignoreCase = true)
            }
        val images = parseUrls(src.opt("image_urls")).ifEmpty {
            parseUrls(src.opt("images"))
        }.ifEmpty {
            listOfNotNull(firstUrl(src, "image_url", "image"))
        }
        return ArenaJobSnapshot(
            jobId = jobId,
            stage = ArenaStage.fromApi(stageRaw),
            modality = modality,
            idea = idea,
            message = message,
            previewUrl = preview,
            videoUrl = video,
            imageUrls = images,
            zipUrl = zip,
            textUrl = text,
            error = error,
        )
    }

    companion object {
        private const val TAG = "KaiArenaHub"
        private val JSON = "application/json; charset=utf-8".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(90, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()

        internal fun friendlyError(raw: String?): String {
            val text = raw?.trim().orEmpty()
            if (text.isBlank()) return "Arena Hub unreachable"
            // Never surface raw JSON blobs in spoken/chat replies.
            if (text.startsWith("{") || text.startsWith("[")) {
                return "Arena Hub request failed"
            }
            return text.take(240)
        }

        internal fun firstString(obj: JSONObject, vararg keys: String): String {
            for (key in keys) {
                val value = obj.opt(key) ?: continue
                when (value) {
                    is String -> if (value.isNotBlank()) return value.trim()
                    is Number -> return value.toString()
                    is Boolean -> return value.toString()
                }
            }
            return ""
        }

        internal fun firstUrl(obj: JSONObject, vararg keys: String): String? {
            val value = firstString(obj, *keys)
            return absoluteOrNull(value)
        }

        internal fun absoluteOrNull(raw: String?): String? {
            val value = raw?.trim().orEmpty()
            return value.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        internal fun parseUrls(raw: Any?): List<String> {
            return when (raw) {
                null, JSONObject.NULL -> emptyList()
                is JSONArray -> buildList {
                    for (i in 0 until raw.length()) {
                        val item = raw.opt(i)
                        val url = when (item) {
                            is String -> item.trim()
                            is JSONObject -> firstString(item, "url", "href", "src", "path")
                            else -> ""
                        }
                        if (url.startsWith("http://") || url.startsWith("https://")) add(url)
                    }
                }
                is String -> {
                    val trimmed = raw.trim()
                    when {
                        trimmed.startsWith("[") -> parseUrls(runCatching { JSONArray(trimmed) }.getOrNull())
                        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> listOf(trimmed)
                        else -> emptyList()
                    }
                }
                else -> emptyList()
            }
        }

        private fun String.encodePath(): String = java.net.URLEncoder.encode(this, Charsets.UTF_8.name())
            .replace("+", "%20")
    }
}
