package com.kai.assistant.standalone.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kai.assistant.standalone.BrainRouteMode
import com.kai.assistant.standalone.GeminiDirectClient
import com.kai.assistant.standalone.StandaloneBrainPrefs
import com.kai.assistant.standalone.local.IdleUnloadMode
import com.kai.assistant.standalone.local.LocalBackendMode
import com.kai.assistant.standalone.local.LocalLiteRtBrain
import com.kai.assistant.standalone.local.LocalModelManager
import com.kai.assistant.standalone.local.LocalModelPrefs
import com.kai.assistant.standalone.local.LocalModelStatus
import kotlinx.coroutines.launch

@Composable
fun OnPhoneAiBrainSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { StandaloneBrainPrefs(context) }
    var apiKey by remember { mutableStateOf("") }
    var fast by remember { mutableStateOf(prefs.fastModel) }
    var pro by remember { mutableStateOf(prefs.proModel) }
    var live by remember { mutableStateOf(prefs.liveModel) }
    var standalone by remember { mutableStateOf(prefs.standalonePhoneMode) }
    var routeMode by remember { mutableStateOf(prefs.brainRouteMode) }
    var status by remember { mutableStateOf(prefs.maskedKeyHint()) }
    var testing by remember { mutableStateOf(false) }

    Text(
        text = "On-Phone AI Brain",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
    )
    Text(
        text = "Gemini key stays in Keystore-backed prefs on this phone. Never baked into the APK.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = apiKey,
        onValueChange = { apiKey = it },
        label = { Text("GEMINI_API_KEY") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        placeholder = { Text(prefs.maskedKeyHint()) },
    )
    OutlinedTextField(
        value = fast,
        onValueChange = { fast = it },
        label = { Text("Fast model") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    OutlinedTextField(
        value = pro,
        onValueChange = { pro = it },
        label = { Text("Pro model") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    OutlinedTextField(
        value = live,
        onValueChange = { live = it },
        label = { Text("Live model") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Standalone Phone Mode", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(
            checked = standalone,
            onCheckedChange = {
                standalone = it
                prefs.standalonePhoneMode = it
            },
        )
    }
    Text("Hybrid brain routing", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BrainRouteMode.entries.forEach { mode ->
            FilterChip(
                selected = routeMode == mode,
                onClick = {
                    routeMode = mode
                    prefs.brainRouteMode = mode
                },
                label = {
                    Text(
                        when (mode) {
                            BrainRouteMode.AUTO_HYBRID -> "Auto Hybrid"
                            BrainRouteMode.LOCAL_ONLY -> "Local Only"
                            BrainRouteMode.CLOUD_FIRST -> "Cloud First"
                        },
                    )
                },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = {
                if (apiKey.isNotBlank()) prefs.geminiApiKey = apiKey
                prefs.fastModel = fast
                prefs.proModel = pro
                prefs.liveModel = live
                prefs.standalonePhoneMode = standalone
                prefs.brainRouteMode = routeMode
                apiKey = ""
                status = "Saved · ${prefs.maskedKeyHint()}"
            },
        ) { Text("Save") }
        TextButton(
            enabled = !testing,
            onClick = {
                if (apiKey.isNotBlank()) prefs.geminiApiKey = apiKey
                testing = true
                status = "Testing Gemini key…"
                scope.launch {
                    val result = GeminiDirectClient.fromPrefs(prefs).testKey(prefs.fastModel)
                    testing = false
                    status = if (result.ok) {
                        "Gemini key OK · ${prefs.fastModel}"
                    } else {
                        "Gemini test failed: ${result.error ?: "unknown"}"
                    }
                }
            },
        ) { Text(if (testing) "Testing…" else "Test Gemini Key") }
    }
    if (status.isNotBlank()) {
        Text(status, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun LocalOnPhoneModelSection(localBrain: LocalLiteRtBrain? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { LocalModelPrefs(context) }
    val manager = remember { LocalModelManager(context, prefs) }
    var hfToken by remember { mutableStateOf("") }
    var backend by remember { mutableStateOf(prefs.backendMode) }
    var idle by remember { mutableStateOf(prefs.idleUnloadMode) }
    var snap by remember {
        mutableStateOf(manager.snapshot(loaded = localBrain?.isLoaded() == true))
    }
    var note by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = manager.importLocalFile(uri)
            note = result.fold(
                onSuccess = { "Imported ${it.name}" },
                onFailure = { it.message ?: "Import failed" },
            )
            snap = manager.snapshot(loaded = localBrain?.isLoaded() == true)
        }
    }

    Text(
        text = "Local On-Phone Model (Offline AI)",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
    )
    Text(
        text = "Download or import a .litertlm into filesDir/local_models. Weights are never bundled in the APK.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = "Status: ${snap.status.name} · ${snap.message}",
        style = MaterialTheme.typography.bodyLarge,
    )
    Text(
        text = "Preset: Gemma 4 E2B (~2.58GB) · ${LocalModelPrefs.DEFAULT_HF_REPO}",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = hfToken,
        onValueChange = { hfToken = it },
        label = { Text("Optional Hugging Face token") },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
    )
    Text("Backend", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        LocalBackendMode.entries.forEach { mode ->
            FilterChip(
                selected = backend == mode,
                onClick = {
                    backend = mode
                    prefs.backendMode = mode
                },
                label = {
                    Text(
                        when (mode) {
                            LocalBackendMode.GPU_AUTO -> "GPU Auto"
                            LocalBackendMode.CPU_ONLY -> "CPU Only"
                        },
                    )
                },
            )
        }
    }
    Text("Idle unload", style = MaterialTheme.typography.labelLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        IdleUnloadMode.entries.forEach { mode ->
            FilterChip(
                selected = idle == mode,
                onClick = {
                    idle = mode
                    prefs.idleUnloadMode = mode
                },
                label = {
                    Text(
                        when (mode) {
                            IdleUnloadMode.ONE_MINUTE -> "1m"
                            IdleUnloadMode.THREE_MINUTES -> "3m"
                            IdleUnloadMode.FIVE_MINUTES -> "5m"
                            IdleUnloadMode.MANUAL -> "Manual"
                        },
                    )
                },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = {
                if (hfToken.isNotBlank()) prefs.huggingFaceToken = hfToken
                hfToken = ""
                if (!manager.canStartDownload()) {
                    snap = manager.snapshot()
                    note = snap.message
                    return@TextButton
                }
                manager.enqueueWifiDownload()
                note = "Queued Wi‑Fi download"
                snap = manager.snapshot(downloading = true)
            },
        ) { Text("Download on Wi‑Fi") }
        TextButton(onClick = { manager.cancelDownload(); note = "Download cancelled" }) {
            Text("Pause/Cancel")
        }
        TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("Pick .litertlm") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = {
                scope.launch {
                    manager.deleteModel()
                    localBrain?.unload()
                    snap = manager.snapshot(loaded = false)
                    note = "Model deleted"
                }
            },
        ) { Text("Delete Model") }
        TextButton(
            enabled = snap.status == LocalModelStatus.READY ||
                snap.status == LocalModelStatus.UNLOADED ||
                snap.status == LocalModelStatus.LOADED,
            onClick = {
                scope.launch {
                    runCatching { localBrain?.warmUp() }
                        .onSuccess { note = "Warm-up requested" }
                        .onFailure { note = it.message ?: "Warm-up failed" }
                    snap = manager.snapshot(loaded = localBrain?.isLoaded() == true)
                }
            },
        ) { Text("Load") }
        TextButton(
            onClick = {
                scope.launch {
                    localBrain?.unload()
                    snap = manager.snapshot(loaded = false)
                    note = "Unloaded"
                }
            },
        ) { Text("Unload") }
    }
    if (note.isNotBlank()) {
        Text(note, style = MaterialTheme.typography.bodyMedium)
    }
}
