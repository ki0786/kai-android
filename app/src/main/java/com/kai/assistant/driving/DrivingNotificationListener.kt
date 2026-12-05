package com.kai.assistant.driving

import android.app.Notification
import android.app.Person
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

class DrivingNotificationListener : NotificationListenerService() {
    private val last = ConcurrentHashMap<String, Long>()
    private val supported = setOf("com.whatsapp", "com.whatsapp.w4b", "com.google.android.apps.messaging", "com.android.mms", "com.samsung.android.messaging")
    @Suppress("DEPRECATION") override fun onNotificationPosted(sbn: StatusBarNotification) {
        val store = DrivingSettingsStore(applicationContext)
        if (!store.drivingEnabled || !DrivingRuntime.foregroundActive || sbn.packageName !in supported) return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)) return
        val bundles = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        val message = try { bundles?.let { Notification.MessagingStyle.Message.getMessagesFromBundleArray(it).lastOrNull() } } catch (_: Exception) { return }
        if (bundles != null && message == null) return
        val person = message?.senderPerson
        // A null sender in MessagingStyle denotes a message from this device's user.
        if (bundles != null && person == null) return
        val me = try { n.extras.getParcelable<Person>(Notification.EXTRA_MESSAGING_PERSON) } catch (_: Exception) { null }
        if (person != null && me != null && ((person.key != null && person.key == me.key) || (person.uri != null && person.uri == me.uri))) return
        val name = (person?.name ?: n.extras.getCharSequence(Notification.EXTRA_TITLE) ?: "Unknown").toString().take(200).ifBlank { "Unknown" }
        val text = (message?.text ?: n.extras.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString().take(2000)
        if (text.isBlank()) return
        val fromUri = person?.uri?.removePrefix("tel:").orEmpty()
        val number = DrivingSettingsStore.normalize(if (fromUri.isNotEmpty()) fromUri else name)
        val signature = sbn.key + ":" + text.hashCode().toString()
        val now = System.currentTimeMillis()
        if (last.put(signature, now)?.let { now - it < 30_000 } == true) return
        if (last.size > 200) last.entries.removeIf { now - it.value > 60_000 }
        val recent = store.recentlyScreened(number, now)
        DrivingRuntime.io.launch {
            val fallback = OfflineTriage.classify(number, text, recent, store.vipNumbers)
            var urgency = fallback.first; var spoken = fallback.second
            try {
                val result = PcBridgeDrivingApi(store).triage(name, number, sbn.packageName, text, recent)
                if (result.optBoolean("emergency_stop")) {
                    store.drivingEnabled = false
                    DrivingTtsManager.stop(applicationContext)
                    DrivingForegroundService.turnOff(applicationContext)
                    return@launch
                }
                urgency = result.optString("urgency", fallback.first)
                spoken = result.optString("spoken_summary", fallback.second).split(Regex("\\s+")).take(22).joinToString(" ").take(300)
                // Never vocalize a verification code even when a VIP sent it.
                if (fallback.second == "Verification code received") spoken = fallback.second
            } catch (_: Exception) { /* local-only fallback on offline/timeout */ }
            if (!store.drivingEnabled || !DrivingRuntime.foregroundActive || urgency != "urgent") return@launch
            DrivingTtsManager.speak(applicationContext, "Urgent message from $name: $spoken. Pull over safely to call back.")
            AlertCenter.raise(applicationContext, UrgentAlert(name, number, spoken))
        }
    }
}
