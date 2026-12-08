package com.kai.assistant.standalone.arena

import com.kai.assistant.standalone.BrainMessage
import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.LlmBrain
import org.json.JSONObject

/**
 * Mode routing + Gemini Search Grounding → structured research JSON.
 * Falls back to offline planning text when grounding is unavailable (no fake media).
 */
class ArenaResearcher(
    private val brain: LlmBrain? = null,
) {
    suspend fun research(idea: String, mode: PhoneArenaMode = PhoneArenaMode.AUTO): ArenaResearchResult {
        val trimmed = idea.trim()
        require(trimmed.isNotBlank()) { "idea required" }
        val detected = if (mode == PhoneArenaMode.AUTO) detectMode(trimmed) else mode
        val offlineSummary =
            "Offline planning: prioritize the requested outcome, usability, and modality-specific quality."
        var summary = offlineSummary
        var grounded = false
        val llm = brain
        if (llm != null) {
            val prompt =
                "Research practical, current considerations for this ${detected.apiValue} request. " +
                    "Be concise and indicate uncertainty: $trimmed"
            val response = llm.generate(
                BrainRequest(
                    messages = listOf(BrainMessage("user", prompt)),
                    systemInstruction = "You research for Arena Studio. Never invent credentials or business ledger data.",
                    enableGoogleSearch = true,
                    temperature = 0.3,
                    maxOutputTokens = 1024,
                ),
            )
            if (response.ok && response.text.isNotBlank()) {
                summary = response.text.trim()
                grounded = response.grounded
            }
        }
        return ArenaResearchResult(
            detectedMode = detected,
            projectSlug = slugify(trimmed),
            researchSummary = summary,
            arenaPrompt = "${guidance(detected)}\n\nRequest: $trimmed\n\nResearch context: $summary",
            expectedArtifactType = artifactType(detected),
            grounded = grounded,
        )
    }

    companion object {
        fun detectMode(idea: String): PhoneArenaMode {
            val s = idea.lowercase()
            return when {
                Regex("""\b(video|film|cinematic|animation|commercial|clip)\b""").containsMatchIn(s) ->
                    PhoneArenaMode.VIDEO
                Regex("""\b(image|photo|photograph|picture|illustration|portrait|edit image)\b""")
                    .containsMatchIn(s) -> PhoneArenaMode.IMAGE
                Regex("""\b(app|game|puzzle|website|web site|tool|interactive)\b""").containsMatchIn(s) ->
                    PhoneArenaMode.APP
                else -> PhoneArenaMode.TEXT
            }
        }

        fun slugify(idea: String): String {
            val slug = idea.lowercase()
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(50)
                .trim('-')
            return slug.ifBlank { "project" }
        }

        fun guidance(mode: PhoneArenaMode): String = when (mode) {
            PhoneArenaMode.APP, PhoneArenaMode.AUTO ->
                "Create a complete accessible, responsive interactive app. " +
                    "Include all required files, controls, and instructions; make it usable on mobile."
            PhoneArenaMode.VIDEO ->
                "Create a cinematic video with clear subject, action, camera movement, " +
                    "lighting, pacing and coherent visual continuity."
            PhoneArenaMode.IMAGE ->
                "Create a high-resolution image with precise composition, lighting, texture, " +
                    "subject and color. Respect supplied reference images."
            PhoneArenaMode.TEXT ->
                "Provide a structured, accurate response; distinguish uncertainty, " +
                    "and cite sources when available."
        }

        fun artifactType(mode: PhoneArenaMode): String = when (mode) {
            PhoneArenaMode.APP, PhoneArenaMode.AUTO -> "zip"
            PhoneArenaMode.VIDEO -> "mp4"
            PhoneArenaMode.IMAGE -> "png"
            PhoneArenaMode.TEXT -> "md"
        }

        fun parseStructured(raw: String): ArenaResearchResult? {
            return try {
                val o = JSONObject(raw.trim().removeSurrounding("```json", "```").trim().let {
                    val start = it.indexOf('{')
                    val end = it.lastIndexOf('}')
                    if (start >= 0 && end > start) it.substring(start, end + 1) else it
                })
                val mode = PhoneArenaMode.fromApi(o.optString("detected_mode"))
                ArenaResearchResult(
                    detectedMode = if (mode == PhoneArenaMode.AUTO) PhoneArenaMode.TEXT else mode,
                    projectSlug = o.optString("project_slug").ifBlank { "project" },
                    researchSummary = o.optString("research_summary"),
                    arenaPrompt = o.optString("arena_prompt"),
                    expectedArtifactType = o.optString("expected_artifact_type").ifBlank {
                        artifactType(mode)
                    },
                    grounded = o.optBoolean("grounded", false),
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
