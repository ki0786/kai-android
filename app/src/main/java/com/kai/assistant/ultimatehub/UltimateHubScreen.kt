package com.kai.assistant.ultimatehub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import com.kai.assistant.arenahub.ArenaStudioCard
import com.kai.assistant.books.BooksStore
import com.kai.assistant.books.toJson
import com.kai.assistant.pcbridge.PcBridgeClient
import com.kai.assistant.pcbridge.PcBridgePrefs
import com.kai.assistant.standalone.arena.OnPhoneArenaCard
import com.kai.assistant.standalone.ui.LearnedSkillsCard
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Ultimate Hub: Vision / Ambient / Calendar·Reels·Life OS shortcuts, PC Control,
 * System Doctor, Arena Studio, and KGN books sync — all over the Tailscale PC bridge.
 */
@Composable
fun UltimateHubScreen(
    onBack: () -> Unit = {},
    onOpenDriving: () -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember { PcBridgePrefs(context) }
    val client = remember { PcBridgeClient(prefs) }
    val books = remember { BooksStore.get(context) }
    val scope = rememberCoroutineScope()
    var statusText by remember { mutableStateOf("Not checked yet.") }
    var desktop by remember { mutableStateOf(false) }
    var copilot by remember { mutableStateOf(false) }
    var syncText by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Ultimate Hub", style = MaterialTheme.typography.headlineSmall)
        Text(
            "KGN Furniture books stay on this phone until you sync. Personal Life OS data never merges into biz_*.",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("PC: ${prefs.serverUrl}", style = MaterialTheme.typography.bodySmall)

        Button(
            onClick = {
                scope.launch {
                    val r = client.status()
                    statusText = if (r.ok) {
                        val d = r.body
                        desktop = d?.optJSONObject("desktop_control")?.optBoolean("enabled") == true
                        copilot = d?.optJSONObject("screen_copilot")?.optBoolean("enabled") == true
                        "Online · brand ${d?.optString("brand")} · stopped=${d?.optBoolean("stopped")}"
                    } else {
                        "Offline: ${r.error ?: "HTTP ${r.code}"}"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Refresh PC status / Doctor") }
        Text(statusText, style = MaterialTheme.typography.bodyMedium)

        Text("PC Control", style = MaterialTheme.typography.titleMedium)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Desktop control", modifier = Modifier.weight(1f))
            Switch(
                checked = desktop,
                onCheckedChange = { on ->
                    scope.launch {
                        val r = client.setToggles(desktopControl = on)
                        desktop = r.ok && on
                        statusText = if (r.ok) "Desktop control ${if (on) "on" else "off"}" else (r.error ?: "Failed")
                    }
                },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Screen Co-Pilot", modifier = Modifier.weight(1f))
            Switch(
                checked = copilot,
                onCheckedChange = { on ->
                    scope.launch {
                        val r = client.setToggles(screenCopilot = on)
                        copilot = r.ok && on
                        statusText = if (r.ok) "Co-Pilot ${if (on) "on" else "off"}" else (r.error ?: "Failed")
                    }
                },
            )
        }
        OutlinedButton(
            onClick = {
                scope.launch {
                    val r = client.setToggles(emergencyStop = true)
                    statusText = if (r.ok) "Emergency stop ON" else (r.error ?: "Stop failed")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Emergency Stop") }
        OutlinedButton(
            onClick = {
                scope.launch {
                    val r = client.setToggles(resetStop = true)
                    statusText = if (r.ok) "Emergency stop cleared" else (r.error ?: "Reset failed")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Reset Stop") }

        Text("KGN sync", style = MaterialTheme.typography.titleMedium)
        Button(
            onClick = {
                scope.launch {
                    val raw = books.readRawJson()
                    val booksJson = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
                    val preview = client.syncPreview(booksJson)
                    syncText = if (preview.ok) {
                        val t = preview.body?.optJSONObject("totals")
                        "Preview: create=${t?.optInt("create")} update=${t?.optInt("update")} " +
                            "unchanged=${t?.optInt("unchanged")} skipped_personal=${t?.optInt("skipped_personal")}"
                    } else {
                        preview.error ?: "Preview failed"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Sync preview") }
        Button(
            onClick = {
                scope.launch {
                    val raw = books.readRawJson()
                    val booksJson = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
                    val applied = client.syncApply(booksJson)
                    syncText = if (applied.ok) {
                        val a = applied.body?.optJSONObject("applied")
                        val bak = applied.body?.optJSONObject("backup")?.optString("filename")
                        "Applied create=${a?.optInt("create")} update=${a?.optInt("update")} backup=$bak"
                    } else {
                        applied.error ?: "Apply failed"
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Sync apply (backup-first)") }
        if (syncText.isNotBlank()) {
            Text(syncText, style = MaterialTheme.typography.bodySmall)
        }

        OnPhoneArenaCard()

        ArenaStudioCard(prefs = prefs)

        LearnedSkillsCard()

        Text("Modules", style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = onOpenDriving, modifier = Modifier.fillMaxWidth()) {
            Text("Driving Mode")
        }
        Text(
            "Vision Ops → /api/vision/* · Ambient → /api/ambient/upload · " +
                "Calendar / Reels / Life OS open on the PC dashboard at the Tailscale URL. " +
                "personal_* stays off the KGN sync path.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun BooksStore.readRawJson(): String = books.value.toJson().toString()
