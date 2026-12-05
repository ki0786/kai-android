package com.localassistant.driving

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
fun DrivingScreen(activity: MainActivity) {
    val store = remember { SettingsStore(activity.applicationContext) }
    val scope = rememberCoroutineScope()
    val alert by AlertCenter.alert.collectAsState()
    var enabled by remember { mutableStateOf(store.drivingEnabled) }
    var url by remember { mutableStateOf(store.serverUrl) }
    var token by remember { mutableStateOf(store.accessToken) }
    var reply by remember { mutableStateOf(store.autoReplyText) }
    var vips by remember { mutableStateOf(store.vipNumbers.joinToString("\n")) }
    var sms by remember { mutableStateOf(store.autoReplyEnabled) }
    var repeat by remember { mutableStateOf(store.repeatBreakthrough) }
    var bt by remember { mutableStateOf(store.bluetoothEnabled) }
    var btAddress by remember { mutableStateOf(store.bluetoothAddress) }
    var message by remember { mutableStateOf("Configure while parked. Phone and PC settings can differ when offline.") }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { enabled = store.drivingEnabled; tick++; delay(2000) } }
    fun save(): Boolean {
        val nums = vips.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (nums.size > 100 || nums.any { SettingsStore.normalize(it).isEmpty() }) { message = "Use valid full VIP numbers, one per line (maximum 100)."; return false }
        if (reply.isBlank() || reply.length > 500) { message = "Auto-reply must contain 1–500 characters."; return false }
        if (bt && !btAddress.trim().matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) { message = "Enter the exact Bluetooth MAC address."; return false }
        store.serverUrl = url; store.accessToken = token; store.autoReplyEnabled = sms; store.autoReplyText = reply
        store.vipNumbers = nums; store.repeatBreakthrough = repeat; store.bluetoothEnabled = bt; store.bluetoothAddress = btAddress
        return true
    }
    Column(Modifier.fillMaxSize().background(Color(0xFF080D16)).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("DRIVING COMPANION", fontSize = 26.sp, fontWeight = FontWeight.Black)
        Text("Set up while parked. Do not interact with this screen while moving. Pull over safely before calling back.", color = Color(0xFFFFD69C))
        Button(onClick = {
            if (enabled) { DrivingForegroundService.turnOff(activity); enabled = false; message = "Driving mode off on phone; PC sync is best effort." }
            else if (save()) { enabled = DrivingForegroundService.turnOn(activity); message = if (enabled) "Driving mode on. Verify permissions and connection." else "Could not start the foreground service. Open the app while parked and retry." }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp), colors = ButtonDefaults.buttonColors(containerColor = if (enabled) Color(0xFFB43F39) else Color(0xFF256C51))) {
            Text(if (enabled) "DRIVING MODE ON\nTAP TO TURN OFF" else "DRIVING MODE OFF\nTAP TO TURN ON", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        if (alert != null) {
            val a = alert!!
            Column(Modifier.fillMaxWidth().background(Color(0xFF7F1616)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("URGENT · PULL OVER SAFELY", fontSize = 24.sp, fontWeight = FontWeight.Black, color = Color.White)
                Text("${a.sender}: ${a.summary}", fontSize = 20.sp, color = Color.White)
                Button(onClick = { try { activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", a.number, null))) } catch (_: Exception) { message = "Dialer unavailable" } }, enabled = a.number.isNotBlank(), modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp)) { Text("CALL BACK", fontSize = 24.sp) }
                if (a.number.isBlank()) Text("Number unavailable; check the original notification after stopping.", color = Color.White)
                OutlinedButton(onClick = { AlertCenter.dismiss(activity) }, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)) { Text("DISMISS", fontSize = 20.sp) }
            }
        }
        Text(message, color = Color(0xFFC4D9EA))
        HorizontalDivider()
        Text("Permissions checklist", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        // Read periodically to reflect changes made in system settings.
        val ignoredTick = tick
        ChecklistButton("Call screening role", activity.roleGranted(), activity::requestRole)
        ChecklistButton("Notification access", activity.notificationAccess(), activity::openNotificationAccess)
        Text("Android 13+: sideloaded apps may require Settings → Apps → Driving Companion → menu → Allow restricted settings before enabling notification access.", fontSize = 13.sp)
        ChecklistButton("SMS (needed only for auto-reply)", activity.granted(Manifest.permission.SEND_SMS), activity::requestSms)
        ChecklistButton("Contacts (optional)", activity.granted(Manifest.permission.READ_CONTACTS), activity::requestContacts)
        ChecklistButton("Notifications", Build.VERSION.SDK_INT < 33 || activity.granted(Manifest.permission.POST_NOTIFICATIONS), activity::requestNotifications)
        OutlinedButton(onClick = activity::openBatterySettings, modifier = Modifier.fillMaxWidth()) { Text("Battery optimization settings") }
        OutlinedButton(onClick = activity::openAppSettings, modifier = Modifier.fillMaxWidth()) { Text("App settings / restricted settings") }
        HorizontalDivider()
        Text("Private connection", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        OutlinedTextField(url, { url = it }, label = { Text("HTTPS assistant origin (Tailscale recommended)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedTextField(token, { token = it }, label = { Text("Access token") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(), singleLine = true)
        Text("Token is encrypted with Android Keystore. It is the PC's master token: protect this device and use only trusted HTTPS.", fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { if (save()) message = "Saved locally. Sync to PC separately." }, modifier = Modifier.weight(1f)) { Text("Save") }
            OutlinedButton(onClick = {
                if (save()) scope.launch {
                    message = "Testing…"
                    val outcome = withContext(Dispatchers.IO) { runCatching { AssistantApiClient(store).status() } }
                    outcome.onSuccess {
                        if (it.optBoolean("emergency_stop")) { DrivingForegroundService.turnOff(activity); enabled = false; message = "Connected. PC Emergency Stop is active; phone mode turned off." }
                        else message = "Connected. PC driving mode: " + if (it.optBoolean("enabled")) "ON" else "OFF"
                    }.onFailure { message = "Connection failed: ${it.message ?: "network error"}" }
                }
            }, modifier = Modifier.weight(1f)) { Text("Test connection") }
        }
        OutlinedButton(onClick = {
            if (save()) scope.launch {
                message = "Syncing phone settings to PC…"
                val result = withContext(Dispatchers.IO) { runCatching { AssistantApiClient(store).pushSettings() } }
                result.onSuccess { message = "Phone settings synced to PC." }.onFailure { message = "Sync failed: ${it.message ?: "network error"}. Phone settings remain local." }
            }
        }, modifier = Modifier.fillMaxWidth()) { Text("Sync phone settings to PC") }
        OutlinedButton(onClick = {
            val parsed = url.toHttpUrlOrNull()
            if (parsed == null || !parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.encodedPath != "/" || parsed.query != null || parsed.fragment != null) message = "Enter a valid HTTPS origin first."
            else try { CustomTabsIntent.Builder().build().launchUrl(activity, Uri.parse(parsed.toString())) } catch (_: Exception) { message = "Browser unavailable." }
        }, modifier = Modifier.fillMaxWidth()) { Text("Open Assistant") }
        HorizontalDivider()
        Text("Call and message rules", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("SMS auto-reply (optional)"); Switch(checked = sms, onCheckedChange = { sms = it }) }
        OutlinedTextField(reply, { reply = it.take(500) }, label = { Text("Auto-reply text") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(vips, { vips = it }, label = { Text("VIP numbers, one per line") }, modifier = Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Repeat caller breakthrough (3 min)"); Switch(checked = repeat, onCheckedChange = { repeat = it }) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text("Car Bluetooth auto-trigger"); Switch(checked = bt, onCheckedChange = { bt = it }) }
        OutlinedTextField(btAddress, { btAddress = it }, label = { Text("Car Bluetooth MAC address") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
        OutlinedButton(onClick = activity::requestBluetooth, modifier = Modifier.fillMaxWidth()) { Text("Grant Bluetooth access") }
        Text("Bluetooth trigger is best-effort while this app process is running and Android permits a foreground start. It does not turn mode off automatically. Save settings before testing.", fontSize = 13.sp)
        Text("Screening and SMS depend on phone, carrier, role, permissions and OS policy. Unknown numbers are allowed. No system can guarantee urgent-message detection.", fontSize = 13.sp)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable private fun ChecklistButton(title: String, granted: Boolean, action: () -> Unit) {
    OutlinedButton(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)) { Text((if (granted) "✓ " else "○ ") + title) }
}
