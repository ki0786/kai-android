package com.kai.assistant.arenahub

/**
 * Scaffold contract for PC /api/arena-hub (Bearer ACCESS_TOKEN).
 * Align field names with backend notes when they land; parsers tolerate aliases.
 */
enum class ArenaModality(val apiValue: String, val label: String) {
    Auto("auto", "Auto"),
    App("app", "App/Game"),
    Video("video", "Video"),
    Image("image", "Image"),
    Text("text", "Text"),
    ;

    companion object {
        fun fromApi(raw: String?): ArenaModality {
            val key = raw?.trim()?.lowercase().orEmpty()
            return when (key) {
                // Backend internal mode is "agent"; response modality is "app".
                "app", "game", "app/game", "playable", "website", "web", "agent" -> App
                "video", "clip", "reel", "mp4" -> Video
                "image", "img", "picture", "photo" -> Image
                "text", "copy", "writeup" -> Text
                else -> Auto
            }
        }

        val uiChoices: List<ArenaModality> = entries
    }
}

enum class ArenaStage(val apiValue: String, val label: String) {
    Queued("queued", "Queued"),
    Researching("researching", "Researching"),
    PromptReady("prompt_ready", "Prompt ready"),
    RunningArena("running_arena", "Running Arena"),
    Downloading("downloading", "Downloading"),
    Packaging("packaging", "Packaging"),
    NeedsCaptcha("needs_captcha", "Needs captcha"),
    Completed("completed", "Completed"),
    Cancelled("cancelled", "Cancelled"),
    Failed("failed", "Failed"),
    Unknown("unknown", "Unknown"),
    ;

    val isTerminal: Boolean
        get() = this == Completed || this == Cancelled || this == Failed

    val isActive: Boolean
        get() = this == Queued || this == Researching || this == PromptReady ||
            this == RunningArena || this == Downloading || this == Packaging ||
            this == NeedsCaptcha

    companion object {
        fun fromApi(raw: String?): ArenaStage {
            val key = raw?.trim()?.lowercase()?.replace('-', '_').orEmpty()
            return when (key) {
                "queued", "pending", "created", "accepted" -> Queued
                "researching", "research" -> Researching
                "prompt_ready", "prompt" -> PromptReady
                // Lifecycle status "running" maps here when stage is absent.
                "running_arena", "running", "arena", "generating", "in_progress", "checking" -> RunningArena
                "downloading" -> Downloading
                "packaging", "packing" -> Packaging
                "needs_captcha", "captcha", "awaiting_captcha", "turnstile" -> NeedsCaptcha
                "completed", "done", "success", "ready" -> Completed
                "cancelled", "canceled", "stopped" -> Cancelled
                "failed", "error" -> Failed
                else -> Unknown
            }
        }
    }
}

data class ArenaRefUpload(
    val name: String,
    val mime: String,
    val dataBase64: String,
)

data class ArenaJobSnapshot(
    val jobId: String,
    val stage: ArenaStage,
    val modality: ArenaModality = ArenaModality.Auto,
    val idea: String = "",
    val message: String = "",
    val previewUrl: String? = null,
    val videoUrl: String? = null,
    val imageUrls: List<String> = emptyList(),
    val zipUrl: String? = null,
    val textUrl: String? = null,
    val error: String? = null,
) {
    /** True when this job is an interactive app/game package (not md/json-only). */
    val isPlayableApp: Boolean
        get() = modality == ArenaModality.App ||
            (!zipUrl.isNullOrBlank() && zipUrl.contains(".zip", ignoreCase = true))

    fun previewButtonLabel(): String = when {
        modality == ArenaModality.Text || (!textUrl.isNullOrBlank() && !isPlayableApp && imageUrls.isEmpty() && videoUrl.isNullOrBlank()) ->
            "Open text preview"
        modality == ArenaModality.Image || (imageUrls.isNotEmpty() && !isPlayableApp) ->
            "Open image preview"
        modality == ArenaModality.Video || (!videoUrl.isNullOrBlank() && !isPlayableApp) ->
            "Open video preview"
        isPlayableApp -> "Open Playable Preview"
        else -> "Open preview"
    }

    fun spokenStatus(): String {
        val detail = message.ifBlank {
            when (stage) {
                ArenaStage.NeedsCaptcha -> "Arena needs a captcha on the PC."
                ArenaStage.Completed -> "Arena job finished."
                ArenaStage.Failed -> error?.takeIf { it.isNotBlank() } ?: "Arena job failed."
                ArenaStage.Cancelled -> "Arena job cancelled."
                else -> stage.label
            }
        }
        return detail
    }
}
