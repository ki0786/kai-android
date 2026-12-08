package com.kai.assistant.standalone.arena

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kai.assistant.standalone.GeminiDirectClient
import com.kai.assistant.standalone.StandaloneBrainPrefs
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * On-phone Arena Studio (Ultimate Hub): research → Mode A arena.ai WebView or Mode B direct Gemini.
 * Personal filesDir/arena_jobs only — never touches kai_books / biz_*.
 */
@Composable
fun OnPhoneArenaCard(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { StandaloneBrainPrefs(context) }
    val store = remember { ArenaJobStore.create(context) }

    var idea by remember { mutableStateOf("") }
    var modality by remember { mutableStateOf(PhoneArenaMode.AUTO) }
    var execution by remember { mutableStateOf(PhoneArenaExecution.DIRECT_API) }
    var statusLine by remember { mutableStateOf("On-phone Arena: research + generate without the PC bridge.") }
    var busy by remember { mutableStateOf(false) }
    var lastJob by remember { mutableStateOf<PhoneArenaJob?>(null) }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("On-Phone Arena Studio", style = MaterialTheme.typography.titleMedium)
        Text(
            "Grounded research → arena.ai WebView (A) or Gemini HTML/text (B). Jobs in filesDir/arena_jobs/.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = idea,
            onValueChange = { idea = it },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 88.dp),
            label = { Text("Idea") },
            placeholder = { Text("e.g. sliding puzzle game") },
            minLines = 3,
        )

        Text("Modality", style = MaterialTheme.typography.labelLarge)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            PhoneArenaMode.entries.forEach { choice ->
                FilterChip(
                    selected = modality == choice,
                    onClick = { modality = choice },
                    label = { Text(choice.label) },
                )
            }
        }

        Text("Execution", style = MaterialTheme.typography.labelLarge)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            PhoneArenaExecution.entries.forEach { choice ->
                FilterChip(
                    selected = execution == choice,
                    onClick = { execution = choice },
                    label = { Text(choice.label) },
                )
            }
        }

        Button(
            onClick = {
                val prompt = idea.trim()
                if (prompt.isBlank()) {
                    statusLine = "Type an idea first."
                    return@Button
                }
                scope.launch {
                    busy = true
                    statusLine = "Researching…"
                    val result = withContext(Dispatchers.IO) {
                        val brain = GeminiDirectClient.fromPrefs(prefs)
                        ArenaExecutor(
                            brain = brain,
                            store = store,
                            researcher = ArenaResearcher(brain),
                            apiKeyProvider = { prefs.geminiApiKey },
                        ).run(prompt, modality, execution)
                    }
                    busy = false
                    lastJob = result.job
                    statusLine = when {
                        result.ok && result.job != null -> humanLine(result.job)
                        else -> result.error ?: result.job?.error ?: "Arena failed"
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Working…" else "Launch on-phone") }

        Text(statusLine, style = MaterialTheme.typography.bodyMedium)

        val job = lastJob
        if (job != null) {
            Text(
                "Status: ${job.status.apiValue} · ${job.modality.apiValue} · ${job.execution.label}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (job.execution == PhoneArenaExecution.WEBVIEW_ARENA && job.arenaUrl.isNotBlank()) {
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            ArenaPreviewActivity.intentArenaAi(context, job.arenaUrl, job.title),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Open arena.ai WebView") }
            }
            if (job.localPath.isNotBlank() &&
                (job.status == PhoneArenaStatus.COMPLETED ||
                    job.status == PhoneArenaStatus.NEEDS_CAPTCHA ||
                    File(job.localPath, "preview/index.html").isFile)
            ) {
                OutlinedButton(
                    onClick = {
                        context.startActivity(
                            ArenaPreviewActivity.intentOffline(context, File(job.localPath), job.title),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Open offline preview") }
            }
        }
    }
}

private fun humanLine(job: PhoneArenaJob): String = when (job.status) {
    PhoneArenaStatus.COMPLETED -> "Completed. Open offline preview or share."
    PhoneArenaStatus.NEEDS_CAPTCHA ->
        "Prompt ready. Open arena.ai WebView — clear captcha if shown, then paste the prompt."
    PhoneArenaStatus.FAILED -> job.error ?: "Failed."
    PhoneArenaStatus.RUNNING -> "Running…"
    PhoneArenaStatus.RESEARCHING -> "Researching…"
    PhoneArenaStatus.QUEUED -> "Queued…"
    PhoneArenaStatus.CANCELLED -> "Cancelled."
}
