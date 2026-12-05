package com.kai.assistant.driving

import android.content.Context
import com.kai.assistant.pcbridge.PcBridgeClient
import org.json.JSONObject

/** Driving services talk to PC driving endpoints via shared Tailscale bridge credentials. */
class PcBridgeDrivingApi(context: Context) {
    private val client = PcBridgeClient(context.applicationContext)

    constructor(store: DrivingSettingsStore) : this(store.context)

    fun status(): JSONObject = client.drivingStatus()

    fun triage(name: String, number: String, app: String, text: String, recentlyScreened: Boolean): JSONObject =
        client.drivingTriage(name, number, app, text, recentlyScreened)

    fun logCall(name: String, number: String, decision: String, smsSubmitted: Boolean): JSONObject =
        client.drivingLogCall(name, number, decision, smsSubmitted)

    fun pushSettings(store: DrivingSettingsStore): JSONObject = client.pushDrivingSettings(
        enabled = store.drivingEnabled,
        autoReply = store.autoReplyText,
        vipNumbers = store.vipNumbers,
    )
}
