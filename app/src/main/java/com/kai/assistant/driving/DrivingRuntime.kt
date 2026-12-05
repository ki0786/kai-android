package com.kai.assistant.driving

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object DrivingRuntime {
    @Volatile var foregroundActive: Boolean = false
    val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
data class UrgentAlert(val sender: String, val number: String, val summary: String)
object AlertCenter {
    private val mutable = MutableStateFlow<UrgentAlert?>(null)
    val alert = mutable.asStateFlow()
    fun dismiss(context: Context) { mutable.value = null; context.getSystemService(NotificationManager::class.java).cancel(5002) }
    fun raise(context: Context, alert: UrgentAlert) {
        mutable.value = alert
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("driving_urgent", "Urgent driving alerts", NotificationManager.IMPORTANCE_HIGH))
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 2, Intent(context, com.kai.assistant.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, "driving_urgent").setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("Urgent message — pull over safely").setContentText("From ${alert.sender}. Open when safe.")
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open).setAutoCancel(true).build()
        manager.notify(5002, notification)
    }
}
