package com.kai.assistant.driving

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

class DrivingForegroundService : Service() {
    private var monitor: Job? = null
    companion object {
        private const val OFF = "com.kai.assistant.driving.TURN_OFF"
        fun turnOn(context: Context): Boolean {
            val store = DrivingSettingsStore(context); store.drivingEnabled = true
            return try {
                ContextCompat.startForegroundService(context, Intent(context, DrivingForegroundService::class.java))
                DrivingRuntime.io.launch {
                    try {
                        PcBridgeDrivingApi(store).pushSettings(store)
                    } catch (_: Exception) {
                    }
                }
                true
            } catch (_: Exception) {
                store.drivingEnabled = false
                false
            }
        }
        fun turnOff(context: Context) {
            val store = DrivingSettingsStore(context)
            store.drivingEnabled = false
            DrivingTtsManager.stop(context)
            AlertCenter.dismiss(context)
            context.stopService(Intent(context, DrivingForegroundService::class.java))
            DrivingRuntime.io.launch {
                try {
                    PcBridgeDrivingApi(store).pushSettings(store)
                } catch (_: Exception) {
                }
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == OFF) { turnOff(this); stopSelf(); return START_NOT_STICKY }
        if (!DrivingSettingsStore(this).drivingEnabled) { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("driving_active", "Driving mode", NotificationManager.IMPORTANCE_LOW))
        val off = PendingIntent.getService(this, 1, Intent(this, DrivingForegroundService::class.java).setAction(OFF), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(this, 1, Intent(this, com.kai.assistant.MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, "driving_active").setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Driving mode is on").setContentText("Pull over safely before using your phone.")
            .setOngoing(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentIntent(open)
            .addAction(0, "Turn Off", off).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(5001, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(5001, notification)
        DrivingRuntime.foregroundActive = true
        if (monitor == null) monitor = DrivingRuntime.io.launch {
            val store = DrivingSettingsStore(applicationContext)
            while (isActive && store.drivingEnabled) {
                try {
                    if (PcBridgeDrivingApi(store).status().optBoolean("emergency_stop")) {
                        turnOff(applicationContext); break
                    }
                } catch (_: Exception) { /* no network: local rules continue until manually disabled */ }
                delay(10_000)
            }
        }
        return START_STICKY
    }
    override fun onDestroy() { DrivingRuntime.foregroundActive = false; DrivingSettingsStore(applicationContext).drivingEnabled = false; monitor?.cancel(); monitor = null; super.onDestroy() }
}
