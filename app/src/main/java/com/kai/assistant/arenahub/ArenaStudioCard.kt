package com.kai.assistant.arenahub

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.kai.assistant.pcbridge.PcBridgePrefs
import com.kai.assistant.voice.SpeechToTextManager
import com.kai.assistant.voice.TextToSpeechManager
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Arena Studio card for Ultimate Hub only: idea + optional refs + modality + live job stages.
 */
@Composable
fun ArenaStudioCard(
    prefs: PcBridgePrefs = PcBridgePrefs(LocalContext.current),
    client: ArenaHubClient = remember(prefs) { ArenaHubClient(prefs) },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var idea by remember { mutableStateOf("") }
    var modality by remember { mutableStateOf(ArenaModality.Auto) }
    var listening by remember { mutableStateOf(false) }
    var statusLine by remember { mutableStateOf("Describe an idea, then Launch.") }
    var job by remember { mutableStateOf<ArenaJobSnapshot?>(null) }
    var busy by remember { mutableStateOf(false) }
    var announcedDoneJobId by remember { mutableStateOf<String?>(null) }
    val refUris = remember { mutableStateListOf<Uri>() }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && refUris.size < 4 && uri !in refUris) refUris.add(uri)
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap == null || refUris.size >= 4) return@rememberLauncherForActivityResult
        val path = MediaStore.Images.Media.insertImage(
            context.contentResolver,
            bitmap,
            "kai-arena-ref-${System.currentTimeMillis()}",
            "Arena Hub reference",
        )
        val uri = path?.let { Uri.parse(it) }
        if (uri != null) refUris.add(uri)
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            camera.launch(null)
        } else {
            statusLine = "Camera permission needed for a reference still."
        }
    }

    val speech = remember {
        SpeechToTextManager(
            context = context,
            onPartial = { partial -> if (partial.isNotBlank()) idea = partial },
            onFinal = { finalText ->
                listening = false
                if (finalText.isNotBlank()) idea = finalText.trim()
            },
            onError = { err ->
                listening = false
                statusLine = err
            },
            onListeningChanged = { on -> listening = on },
        )
    }
    val doneSpeech = remember {
        TextToSpeechManager(context = context)
    }
    DisposableEffect(speech, doneSpeech) {
        onDispose {
            speech.destroy()
            doneSpeech.destroy()
        }
    }

    fun announceCompleted(done: ArenaJobSnapshot) {
        if (done.stage != ArenaStage.Completed) return
        if (done.jobId.isBlank() || done.jobId == announcedDoneJobId) return
        announcedDoneJobId = done.jobId
        val preview = done.previewUrl ?: client.previewUrlFor(done.jobId)
        statusLine = "Work is done. Opening preview."
        openUrl(context, preview)
        doneSpeech.speak("Work is done.")
    }

    LaunchedEffect(job?.jobId, job?.stage) {
        val active = job
        if (active == null) return@LaunchedEffect
        if (active.stage == ArenaStage.Completed) {
            announceCompleted(active)
            return@LaunchedEffect
        }
        if (active.stage.isTerminal) return@LaunchedEffect
        while (true) {
            delay(2_500)
            val id = job?.jobId ?: return@LaunchedEffect
            if (job?.stage?.isTerminal == true) {
                job?.let { announceCompleted(it) }
                return@LaunchedEffect
            }
            val result = client.getJob(id)
            if (result.ok && result.job != null) {
                job = result.job
                statusLine = humanJobLine(result.job)
                if (result.job.stage == ArenaStage.Completed) {
                    announceCompleted(result.job)
                    return@LaunchedEffect
                }
                if (result.job.stage.isTerminal) return@LaunchedEffect
            } else if (!result.error.isNullOrBlank()) {
                statusLine = result.error
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Arena Studio", style = MaterialTheme.typography.titleMedium)
        Text(
            "Queues Multi-Modal Arena jobs on the PC bridge. Local phone and KGN books stay first.",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = idea,
            onValueChange = { idea = it },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 96.dp),
            label = { Text("Idea") },
            placeholder = { Text("e.g. interactive KGN sofa showroom game") },
            minLines = 3,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            OutlinedButton(
                onClick = {
                    if (listening) {
                        speech.stopListening()
                        listening = false
                    } else {
                        statusLine = "Listening…"
                        speech.startListening()
                    }
                },
            ) { Text(if (listening) "Stop speak" else "Speak idea") }
            OutlinedButton(
                onClick = {
                    gallery.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                    )
                },
            ) { Text("Gallery ref") }
            OutlinedButton(
                onClick = {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.CAMERA,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) camera.launch(null) else cameraPermission.launch(Manifest.permission.CAMERA)
                },
            ) { Text("Camera ref") }
            if (refUris.isNotEmpty()) {
                TextButton(onClick = { refUris.clear() }) {
                    Text("Clear refs (${refUris.size})")
                }
            }
        }
        Text("Modality", style = MaterialTheme.typography.labelLarge)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            ArenaModality.uiChoices.forEach { choice ->
                FilterChip(
                    selected = modality == choice,
                    onClick = { modality = choice },
                    label = { Text(choice.label) },
                )
            }
        }
        Button(
            onClick = {
                val prompt = idea.trim()
                if (prompt.isBlank()) {
                    statusLine = "Type or speak an idea first."
                    return@Button
                }
                if (!prefs.isConfigured()) {
                    statusLine = "Set Tailscale URL and access token in Settings → PC bridge."
                    return@Button
                }
                scope.launch {
                    busy = true
                    statusLine = "Launching Arena Hub…"
                    val refs = refUris.mapIndexedNotNull { index, uri ->
                        ArenaRefEncoder.encodeImage(context, uri, index)
                    }
                    val result = client.createJob(prompt, modality, refs)
                    busy = false
                    if (result.ok && result.job != null) {
                        job = result.job
                        statusLine = humanJobLine(result.job)
                    } else {
                        statusLine = result.error ?: "Launch failed"
                    }
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Launching…" else "Launch") }

        Text(statusLine, style = MaterialTheme.typography.bodyMedium)
        val active = job
        if (active != null) {
            Text(
                "Stage: ${active.stage.label}" +
                    if (active.jobId.isNotBlank()) " · job ${active.jobId.take(8)}" else "",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (active.stage.isActive) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                val result = client.cancelJob(active.jobId)
                                busy = false
                                if (result.ok && result.job != null) {
                                    job = result.job
                                    statusLine = humanJobLine(result.job)
                                } else {
                                    statusLine = result.error ?: "Cancel failed"
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Cancel") }
                }
                // Backend resume is only valid while status/stage is needs_captcha.
                if (active.stage == ArenaStage.NeedsCaptcha) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                busy = true
                                val result = client.resumeJob(active.jobId)
                                busy = false
                                if (result.ok && result.job != null) {
                                    job = result.job
                                    statusLine = humanJobLine(result.job)
                                } else {
                                    statusLine = result.error ?: "Resume failed"
                                }
                            }
                        },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                    ) { Text("Resume") }
                }
            }
            if (active.stage == ArenaStage.Completed || !active.previewUrl.isNullOrBlank()) {
                val preview = active.previewUrl ?: client.previewUrlFor(active.jobId)
                OutlinedButton(
                    onClick = { openUrl(context, preview) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(active.previewButtonLabel()) }
            }
            if (!active.videoUrl.isNullOrBlank()) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            statusLine = openAuthenticatedArtifact(context, client, active.videoUrl, "video/mp4")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Play video (mp4)") }
            }
            if (active.imageUrls.isNotEmpty() && active.modality != ArenaModality.Image) {
                // Image modality uses public Open image preview; keep auth thumbs for mixed jobs.
                Text("Images", style = MaterialTheme.typography.labelLarge)
                active.imageUrls.take(6).forEachIndexed { index, url ->
                    TextButton(
                        onClick = {
                            scope.launch {
                                statusLine = openAuthenticatedArtifact(
                                    context,
                                    client,
                                    url,
                                    "image/*",
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Preview image ${index + 1}") }
                }
            }
            val zip = active.zipUrl
            if (!zip.isNullOrBlank() && zip.contains(".zip", ignoreCase = true)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            statusLine = openAuthenticatedArtifact(
                                context,
                                client,
                                zip,
                                "application/zip",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Download zip") }
            }
        }
    }
}

private fun humanJobLine(job: ArenaJobSnapshot): String {
    val completedLine = when {
        job.isPlayableApp -> "Work is done. Opening the playable preview."
        job.modality == ArenaModality.Text || !job.textUrl.isNullOrBlank() ->
            "Work is done. Opening the text preview."
        job.modality == ArenaModality.Image || job.imageUrls.isNotEmpty() ->
            "Work is done. Opening the image preview."
        job.modality == ArenaModality.Video || !job.videoUrl.isNullOrBlank() ->
            "Work is done. Opening the video preview."
        else -> "Work is done. Opening the preview."
    }
    val base = when (job.stage) {
        ArenaStage.Researching -> "Researching…"
        ArenaStage.PromptReady -> "Prompt ready…"
        ArenaStage.RunningArena -> "Running Arena…"
        ArenaStage.Downloading -> "Downloading package…"
        ArenaStage.Packaging -> "Packaging…"
        ArenaStage.NeedsCaptcha -> "Needs captcha on the PC — Resume after you clear it."
        ArenaStage.Completed -> completedLine
        ArenaStage.Cancelled -> "Cancelled."
        ArenaStage.Failed -> job.error?.takeIf { it.isNotBlank() } ?: "Failed."
        ArenaStage.Queued -> "Queued…"
        ArenaStage.Unknown -> job.message.ifBlank { "Working…" }
    }
    return if (job.message.isNotBlank() && job.stage != ArenaStage.Failed) {
        "$base ${job.message}".trim()
    } else {
        base
    }
}

private fun openUrl(context: android.content.Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

/** Zip/video/image downloads sit under /api/arena-hub and need Bearer — fetch then open locally. */
private suspend fun openAuthenticatedArtifact(
    context: android.content.Context,
    client: ArenaHubClient,
    url: String,
    mime: String,
): String {
    val result = client.downloadAuthorized(url)
    if (!result.ok || result.bytes == null) {
        return result.error ?: "Download failed"
    }
    return runCatching {
        val dir = File(context.cacheDir, "arena-hub").apply { mkdirs() }
        val name = url.substringAfterLast('/').substringBefore('?').ifBlank { "artifact.bin" }
        val file = File(dir, name)
        file.writeBytes(result.bytes)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        "Opened $name"
    }.getOrElse { err ->
        err.message ?: "Could not open download"
    }
}
