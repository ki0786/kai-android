package com.kai.assistant.standalone.arena

/**
 * On-phone Arena Studio models. Personal only — never touches kai_books / biz_*.
 */
enum class PhoneArenaMode(val apiValue: String, val label: String) {
    AUTO("auto", "Auto"),
    APP("app", "App/Game"),
    VIDEO("video", "Video"),
    IMAGE("image", "Image"),
    TEXT("text", "Text"),
    ;

    companion object {
        fun fromApi(raw: String?): PhoneArenaMode {
            val key = raw?.trim()?.lowercase().orEmpty()
            return when (key) {
                "app", "game", "agent", "playable", "website", "web" -> APP
                "video", "clip", "reel", "mp4" -> VIDEO
                "image", "img", "picture", "photo" -> IMAGE
                "text", "copy", "writeup", "md" -> TEXT
                else -> AUTO
            }
        }
    }
}

enum class PhoneArenaExecution(val apiValue: String, val label: String) {
    /** Mode A — open arena.ai inside a WebView for interactive generation. */
    WEBVIEW_ARENA("webview_arena", "arena.ai WebView"),
    /** Mode B — Gemini direct HTML/zip (or markdown) on-device. */
    DIRECT_API("direct_api", "Direct Gemini"),
}

enum class PhoneArenaStatus(val apiValue: String) {
    QUEUED("queued"),
    RESEARCHING("researching"),
    RUNNING("running"),
    NEEDS_CAPTCHA("needs_captcha"),
    COMPLETED("completed"),
    FAILED("failed"),
    CANCELLED("cancelled"),
}

data class ArenaResearchResult(
    val detectedMode: PhoneArenaMode,
    val projectSlug: String,
    val researchSummary: String,
    val arenaPrompt: String,
    val expectedArtifactType: String,
    val grounded: Boolean,
) {
    fun toJsonObject(): org.json.JSONObject = org.json.JSONObject()
        .put("detected_mode", detectedMode.apiValue)
        .put("project_slug", projectSlug)
        .put("research_summary", researchSummary)
        .put("arena_prompt", arenaPrompt)
        .put("expected_artifact_type", expectedArtifactType)
        .put("grounded", grounded)
}

data class PhoneArenaJob(
    val jobKey: String,
    val title: String,
    val idea: String,
    val modality: PhoneArenaMode,
    val execution: PhoneArenaExecution,
    val status: PhoneArenaStatus,
    val reportMd: String = "",
    val localPath: String = "",
    val previewRelative: String = "",
    val arenaUrl: String = "",
    val error: String? = null,
    val researchJson: String = "",
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class ArenaExecuteResult(
    val ok: Boolean,
    val job: PhoneArenaJob? = null,
    val error: String? = null,
)
