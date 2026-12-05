package com.kai.assistant.driving

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DrivingScreen(onBack: () -> Unit = {}) {
    val context = LocalContext.current
    val store = remember { DrivingSettingsStore(context) }
    val scope = rememberCoroutineScope()
    val alert by AlertCenter.alert.collectAsState()
    var enabled by remember { mutableStateOf(store.drivingEnabled) }
    var reply by remember { mutableStateOf(store.autoReplyText) }
    var vips by remember { mutableStateOf(store.vipNumbers.joinToString("\n")) }
    var sms by remember { mutableStateOf(store.autoReplyEnabled) }
    var repeat by remember { mutableStateOf(store.repeatBreakthrough) }
    var message by remember {
        mutableStateOf("Configure while parked. PC URL/token live under Settings, PC bridge.")
    }

    LaunchedEffect(Unit) {
        while (true) {
            enabled = store.drivingEnabled
            delay(2000)
        }
    }

    fun save(): Boolean {
        val nums = vips.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (nums.size > 100 || nums.any { DrivingSettingsStore.normalize(it).isEmpty() }) {
            message = "Use valid full VIP numbers, one per line (maximum 100)."
            return false
        }
        if (reply.isBlank() || reply.length > 500) {
            message = "Auto-reply must contain 1-500 characters."
            return false
        }
        store.autoReplyEnabled = sms
        store.autoReplyText = reply
        store.vipNumbers = nums
        store.repeatBreakthrough = repeat
        return true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text("Back") }
        Text("Driving Mode", style = MaterialTheme.typography.headlineSmall)
        Text(message, style = MaterialTheme.typography.bodySmall)
        Text("Bridge: ${store.serverUrl}", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Driving mode on", modifier = Modifier.weight(1f))
            Switch(
                checked = enabled,
                onCheckedChange = { on ->
                    if (!save()) return@Switch
                    if (on) {
                        val ok = DrivingForegroundService.turnOn(context)
                        enabled = ok
                        message = if (ok) "Driving mode on." else "Could not start driving service."
                    } else {
                        DrivingForegroundService.turnOff(context)
                        enabled = false
                        message = "Driving mode off."
                    }
                },
            )
        }
        OutlinedTextField(
            value = reply,
            onValueChange = { reply = it },
            label = { Text("Auto-reply SMS") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
        )
        OutlinedTextField(
            value = vips,
            onValueChange = { vips = it },
            label = { Text("VIP numbers (one per line)") },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("SMS auto-reply", modifier = Modifier.weight(1f))
            Switch(checked = sms, onCheckedChange = { sms = it })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Repeat-caller breakthrough", modifier = Modifier.weight(1f))
            Switch(checked = repeat, onCheckedChange = { repeat = it })
        }
        Button(
            onClick = {
                if (save()) {
                    scope.launch {
                        message = withContext(Dispatchers.IO) {
                            try {
                                PcBridgeDrivingApi(store).pushSettings(store)
                                "Saved and pushed to PC."
                            } catch (e: Exception) {
                                "Saved on phone. PC push failed: ${e.message}"
                            }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Save") }
        OutlinedButton(
            onClick = {
                context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Notification access") }
        OutlinedButton(
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(
                        Uri.fromParts("package", context.packageName, null),
                    ),
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("App permissions (SMS / calls)") }
        if (Build.VERSION.SDK_INT >= 33) {
            Text("Grant notifications so urgent alerts can appear.", style = MaterialTheme.typography.bodySmall)
        }
        val urgent = alert
        if (urgent != null) {
            Text(
                text = "Urgent: ${urgent.sender} - ${urgent.summary}",
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp),
            )
            TextButton(onClick = { AlertCenter.dismiss(context) }) { Text("Dismiss alert") }
        }
    }
}
