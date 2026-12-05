package com.localassistant.driving

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/** Best-effort Bluetooth auto-trigger while this process is alive; never runs on an unknown device. */
class DrivingApplication : Application() {
    @Suppress("DEPRECATION") override fun onCreate() {
        super.onCreate()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
                if (android.os.Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                val store = SettingsStore(context)
                try {
                    if (store.bluetoothEnabled && store.bluetoothAddress.isNotBlank() && device.address.equals(store.bluetoothAddress, true) && !store.drivingEnabled) DrivingForegroundService.turnOn(context)
                } catch (_: SecurityException) { /* permission revoked */ }
            }
        }
        ContextCompat.registerReceiver(this, receiver, IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED), Manifest.permission.BLUETOOTH_CONNECT, null, ContextCompat.RECEIVER_EXPORTED)
    }
}
