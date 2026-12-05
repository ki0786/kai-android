package com.localassistant.driving

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    private val screeningRole = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { DrivingScreen(this) } }
    }
    fun requestRole() {
        val roles = getSystemService(RoleManager::class.java)
        if (roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING) && !roles.isRoleHeld(RoleManager.ROLE_CALL_SCREENING))
            screeningRole.launch(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
    }
    fun roleGranted(): Boolean = getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
    fun notificationAccess(): Boolean = getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(this, DrivingNotificationListener::class.java))
    fun granted(permission: String): Boolean = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    fun requestSms() = permissions.launch(arrayOf(Manifest.permission.SEND_SMS))
    fun requestContacts() = permissions.launch(arrayOf(Manifest.permission.READ_CONTACTS))
    fun requestNotifications() { if (Build.VERSION.SDK_INT >= 33) permissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS)) }
    fun requestBluetooth() { if (Build.VERSION.SDK_INT >= 31) permissions.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT)) }
    fun openNotificationAccess() = safeStart(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    fun openBatterySettings() = safeStart(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    fun openAppSettings() = safeStart(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    private fun safeStart(intent: Intent) { try { startActivity(intent) } catch (_: Exception) { } }
}
