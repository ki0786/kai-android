package com.kai.assistant.standalone.arena

import com.kai.assistant.standalone.BrainMessage
import com.kai.assistant.standalone.BrainRequest
import com.kai.assistant.standalone.LlmBrain
import java.io.File

/**
 * On-phone Arena execution:
 * - Mode A [PhoneArenaExecution.WEBVIEW_ARENA]: prepares arena.ai URL + prompt (WebView opens separately).
 * - Mode B [PhoneArenaExecution.DIRECT_API]: Gemini HTML/zip/md. Missing/bad key fails clearly — no fake media placeholders.
 */
class ArenaExecutor(
    private val brain: LlmBrain,
    private val store: ArenaJobStore,
    private val researcher: ArenaResearcher = ArenaResearcher(brain),
    private val apiKeyProvider: () -> String = { "" },
) {
    suspend fun run(
        idea: String,
        mode: PhoneArenaMode = PhoneArenaMode.AUTO,
        execution: PhoneArenaExecution = PhoneArenaExecution.DIRECT_API,
    ): ArenaExecuteResult {
        val trimmed = idea.trim()
        if (trimmed.isBlank()) {
            return ArenaExecuteResult(ok = false, error = "Type an idea first.")
        }
        val jobKey = store.newJobKey()
        val now = System.currentTimeMillis()
        var job = PhoneArenaJob(
            jobKey = jobKey,
            title = trimmed.take(80),
            idea = trimmed,
            modality = mode,
            execution = execution,
            status = PhoneArenaStatus.RESEARCHING,
            createdAtMs = now,
            updatedAtMs = now,
        )

        return try {
            val research = researcher.research(trimmed, mode)
            val dir = store.jobDir(jobKey, research.projectSlug)
            job = job.copy(
                modality = research.detectedMode,
                localPath = dir.absolutePath,
                researchJson = research.toJsonObject().toString(),
                reportMd = "# Research\n\n${research.researchSummary}\n",
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(job)
            File(dir, "research.json").writeText(research.toJsonObject().toString(2), Charsets.UTF_8)
            File(dir, "report.md").writeText(job.reportMd, Charsets.UTF_8)

            when (execution) {
                PhoneArenaExecution.WEBVIEW_ARENA -> runModeA(job, research, dir)
                PhoneArenaExecution.DIRECT_API -> runModeB(job, research, dir)
            }
        } catch (t: Throwable) {
            val failed = job.copy(
                status = PhoneArenaStatus.FAILED,
                error = t.message?.take(280) ?: t.javaClass.simpleName,
                updatedAtMs = System.currentTimeMillis(),
            )
            runCatching { store.upsert(failed) }
            ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }
    }

    private suspend fun runModeA(
        job: PhoneArenaJob,
        research: ArenaResearchResult,
        dir: File,
    ): ArenaExecuteResult {
        val url = arenaAiUrl(research.detectedMode)
        File(dir, "arena_prompt.txt").writeText(research.arenaPrompt, Charsets.UTF_8)
        val preview = File(dir, "preview").apply { mkdirs() }
        File(preview, "index.html").writeText(
            modeALandingHtml(job.title, url, research.arenaPrompt),
            Charsets.UTF_8,
        )
        val done = job.copy(
            status = PhoneArenaStatus.NEEDS_CAPTCHA, // user may hit captcha in WebView
            arenaUrl = url,
            previewRelative = "preview",
            reportMd = job.reportMd + "\n\n## Mode A\nOpen arena.ai WebView with prepared prompt.\n",
            updatedAtMs = System.currentTimeMillis(),
        )
        store.upsert(done)
        return ArenaExecuteResult(ok = true, job = done)
    }

    private suspend fun runModeB(
        job: PhoneArenaJob,
        research: ArenaResearchResult,
        dir: File,
    ): ArenaExecuteResult {
        val key = apiKeyProvider().trim()
        if (key.isBlank()) {
            val failed = job.copy(
                status = PhoneArenaStatus.FAILED,
                error = "Gemini API key not set. Open Settings → On-Phone AI Brain.",
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(failed)
            return ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }

        // Video/image: do not invent media placeholders — fail clearly until a real generator exists.
        if (research.detectedMode == PhoneArenaMode.VIDEO || research.detectedMode == PhoneArenaMode.IMAGE) {
            val failed = job.copy(
                status = PhoneArenaStatus.FAILED,
                error = "Direct API on-phone does not generate ${research.detectedMode.apiValue} media yet. " +
                    "Use arena.ai WebView mode, or pick App/Text.",
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(failed)
            return ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }

        val running = job.copy(status = PhoneArenaStatus.RUNNING, updatedAtMs = System.currentTimeMillis())
        store.upsert(running)

        val system = when (research.detectedMode) {
            PhoneArenaMode.APP -> AGENT_HTML_RULES
            else -> "Return structured markdown only. No credentials. No kai_books / biz_ references."
        }
        val response = brain.generate(
            BrainRequest(
                messages = listOf(BrainMessage("user", research.arenaPrompt)),
                systemInstruction = system,
                temperature = 0.4,
                maxOutputTokens = 8192,
            ),
        )
        if (!response.ok) {
            val err = response.error?.takeIf { it.isNotBlank() }
                ?: "Gemini request failed"
            val failed = running.copy(
                status = PhoneArenaStatus.FAILED,
                error = sanitizeKeyEcho(err),
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(failed)
            return ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }

        return when (research.detectedMode) {
            PhoneArenaMode.APP -> finishAppHtml(running, dir, response.text)
            else -> finishTextMd(running, dir, response.text)
        }
    }

    private suspend fun finishAppHtml(job: PhoneArenaJob, dir: File, raw: String): ArenaExecuteResult {
        val html = stripFences(raw)
        if (!looksLikeHtml(html)) {
            val failed = job.copy(
                status = PhoneArenaStatus.FAILED,
                error = "Gemini did not return a usable HTML document.",
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(failed)
            return ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }
        val preview = File(dir, "preview").apply { mkdirs() }
        File(preview, "index.html").writeText(html, Charsets.UTF_8)
        File(dir, "app.html").writeText(html, Charsets.UTF_8)
        val zip = File(dir, "package.zip")
        ArenaZipSafe.zipDirectory(preview, zip)
        val done = job.copy(
            status = PhoneArenaStatus.COMPLETED,
            previewRelative = "preview",
            reportMd = job.reportMd + "\n\n## Direct API\nGenerated HTML app package.\n",
            updatedAtMs = System.currentTimeMillis(),
            error = null,
        )
        store.upsert(done)
        return ArenaExecuteResult(ok = true, job = done)
    }

    private suspend fun finishTextMd(job: PhoneArenaJob, dir: File, raw: String): ArenaExecuteResult {
        val md = stripFences(raw).ifBlank {
            val failed = job.copy(
                status = PhoneArenaStatus.FAILED,
                error = "Gemini returned empty text.",
                updatedAtMs = System.currentTimeMillis(),
            )
            store.upsert(failed)
            return ArenaExecuteResult(ok = false, job = failed, error = failed.error)
        }
        File(dir, "response.md").writeText(md, Charsets.UTF_8)
        val report = job.reportMd + "\n\n## Answer\n\n$md\n"
        File(dir, "report.md").writeText(report, Charsets.UTF_8)
        val preview = File(dir, "preview").apply { mkdirs() }
        File(preview, "index.html").writeText(textPreviewHtml(job.title, md), Charsets.UTF_8)
        val done = job.copy(
            status = PhoneArenaStatus.COMPLETED,
            reportMd = report,
            previewRelative = "preview",
            updatedAtMs = System.currentTimeMillis(),
            error = null,
        )
        store.upsert(done)
        return ArenaExecuteResult(ok = true, job = done)
    }

    companion object {
        private const val AGENT_HTML_RULES = """
Return ONLY a complete standalone HTML5 document (no markdown fences) with inline CSS and JS.
Hard requirements for a phone browser preview:
1. Visible playable UI on first load.
2. No Game Over modal on load.
3. Include Restart if interactive.
4. No network calls, no external scripts/fonts/images.
5. Viewport meta for narrow screens.
"""

        fun arenaAiUrl(mode: PhoneArenaMode): String = when (mode) {
            PhoneArenaMode.APP -> "https://arena.ai/agent"
            PhoneArenaMode.VIDEO -> "https://arena.ai/video"
            PhoneArenaMode.IMAGE -> "https://arena.ai/image"
            PhoneArenaMode.TEXT, PhoneArenaMode.AUTO -> "https://arena.ai/"
        }

        fun stripFences(body: String): String {
            var text = body.trim()
            if (text.startsWith("```")) {
                val lines = text.lines()
                text = if (lines.lastOrNull()?.trim()?.startsWith("```") == true) {
                    lines.drop(1).dropLast(1).joinToString("\n")
                } else {
                    lines.drop(1).joinToString("\n")
                }.trim()
            }
            return text
        }

        fun looksLikeHtml(text: String): Boolean {
            val t = text.trim().lowercase()
            return t.contains("<html") || t.contains("<!doctype html") ||
                (t.contains("<body") && t.contains("</"))
        }

        fun sanitizeKeyEcho(message: String): String =
            message
                .replace(Regex("key=[^&\\s]+", RegexOption.IGNORE_CASE), "key=***")
                .replace(Regex("AIza[0-9A-Za-z\\-_]{10,}"), "AIza***")
                .take(280)

        fun textPreviewHtml(title: String, markdown: String): String {
            val safeTitle = escapeHtml(title.take(80).ifBlank { "Text result" })
            val safeBody = escapeHtml(markdown)
            return """
                <!doctype html><html lang="en"><head><meta charset="utf-8"/>
                <meta name="viewport" content="width=device-width,initial-scale=1"/>
                <title>$safeTitle</title>
                <style>
                body{margin:0;background:#0f172a;color:#f8fafc;font:17px/1.5 system-ui,sans-serif;
                padding:1.25rem;max-width:44rem;margin-inline:auto}
                h1{font-size:1.25rem;margin:0 0 .75rem}
                pre{white-space:pre-wrap;word-break:break-word;background:#1e293b;padding:1rem;
                border-radius:12px;overflow:auto}
                </style></head><body>
                <h1>$safeTitle</h1>
                <pre>$safeBody</pre>
                </body></html>
            """.trimIndent()
        }

        fun modeALandingHtml(title: String, url: String, prompt: String): String {
            val safeTitle = escapeHtml(title.take(80))
            val safeUrl = escapeHtml(url)
            val safePrompt = escapeHtml(prompt)
            return """
                <!doctype html><html lang="en"><head><meta charset="utf-8"/>
                <meta name="viewport" content="width=device-width,initial-scale=1"/>
                <title>$safeTitle</title>
                <style>
                body{margin:0;background:#0f172a;color:#f8fafc;font:16px/1.45 system-ui,sans-serif;padding:1rem}
                a{color:#38bdf8} pre{white-space:pre-wrap;background:#1e293b;padding:1rem;border-radius:12px}
                </style></head><body>
                <h1>$safeTitle</h1>
                <p>Mode A — open <a href="$safeUrl">$safeUrl</a> in the Arena WebView and paste the prompt if needed.</p>
                <pre>$safePrompt</pre>
                </body></html>
            """.trimIndent()
        }

        fun escapeHtml(raw: String): String =
            raw.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
    }
}
