package com.kai.assistant.driving

import android.Manifest
import android.content.pm.PackageManager
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

class DrivingCallScreeningService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        // No network, SMS, TTS or background work occurs before respondToCall.
        val store = DrivingSettingsStore(applicationContext)
        val number = DrivingSettingsStore.normalize(details.handle?.schemeSpecificPart.orEmpty())
        val now = System.currentTimeMillis()
        val previous = if (number.isNotEmpty()) store.lastCall(number) else 0L
        val repeat = store.repeatBreakthrough && previous > 0 && now >= previous && now - previous <= 180_000L
        val isVip = number.isNotEmpty() && number in store.vipNumbers
        val emergency = try { number.isNotEmpty() && PhoneNumberUtils.isEmergencyNumber(number) } catch (_: Exception) { true }
        val incoming = details.callDirection == Call.Details.DIRECTION_INCOMING
        val decline = incoming && store.drivingEnabled && DrivingRuntime.foregroundActive && number.isNotEmpty() && !emergency && !isVip && !repeat
        val response = CallResponse.Builder().setDisallowCall(decline).setRejectCall(decline).setSkipCallLog(false).build()
        respondToCall(details, response)
        if (!incoming) return
        if (number.isNotEmpty()) store.noteCall(number, now)
        if (decline) store.noteScreened(number, now)
        DrivingRuntime.io.launch {
            var submitted = false
            if (decline) {
                if (store.drivingEnabled && DrivingRuntime.foregroundActive && store.autoReplyEnabled && ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED && store.reserveSms(number)) {
                    try {
                        @Suppress("DEPRECATION") val sms = SmsManager.getDefault()
                        val parts = sms.divideMessage(store.autoReplyText)
                        if (parts.size == 1) sms.sendTextMessage(number, null, parts[0], null, null)
                        else sms.sendMultipartTextMessage(number, null, parts, null, null)
                        submitted = true // handed to platform, not a delivery receipt
                    } catch (_: Exception) { /* permission, subscription, carrier or SIM unavailable */ }
                }
                if (store.drivingEnabled && DrivingRuntime.foregroundActive) DrivingTtsManager.speak(applicationContext, "Call screened. Please keep your attention on the road.")
            }
            try {
                val status = PcBridgeDrivingApi(store).logCall("", number, if (decline) "declined" else if (isVip) "allowed_vip" else if (repeat) "allowed_repeat" else "allowed", submitted)
                if (status.optBoolean("emergency_stop")) DrivingForegroundService.turnOff(applicationContext)
            } catch (_: Exception) { /* offline: screening must not wait for network */ }
        }
    }
}
