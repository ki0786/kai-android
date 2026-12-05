package com.kai.assistant.driving

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kai.assistant.pcbridge.PcBridgePrefs
import org.json.JSONArray
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Driving-mode preferences. Server URL/token come from [PcBridgePrefs]. */
class DrivingSettingsStore(context: Context) {
    val context: Context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("kai_driving_secure", Context.MODE_PRIVATE)
    private val bridge = PcBridgePrefs(this.context)

    companion object {
        const val DEFAULT_REPLY =
            "I am driving right now and will call you back as soon as I am free. If it is very urgent, please message me here or on WhatsApp."
        private const val ALIAS = "kai-driving-aes-v1"
        private val lock = Any()

        fun normalize(number: String): String = number.trim().replace(Regex("[\\s().-]"), "").let {
            if (it.matches(Regex("\\+?[0-9]{3,20}"))) it else ""
        }

        private fun hash(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    private fun key(): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        ).apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
        }.generateKey()
    }

    private fun put(name: String, value: String) = synchronized(lock) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    private fun get(name: String, default: String = ""): String = synchronized(lock) {
        try {
            val data = Base64.decode(prefs.getString(name, null) ?: return@synchronized default, Base64.NO_WRAP)
            require(data.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            default
        }
    }

    val serverUrl: String get() = bridge.serverUrl
    val accessToken: String get() = bridge.accessToken

    var drivingEnabled: Boolean
        get() = get("driving_mode_enabled", "false") == "true"
        set(v) {
            put("driving_mode_enabled", v.toString())
        }

    var autoReplyEnabled: Boolean
        get() = get("auto_reply_sms_enabled", "false") == "true"
        set(v) {
            put("auto_reply_sms_enabled", v.toString())
        }

    var autoReplyText: String
        get() = get("auto_reply_text", DEFAULT_REPLY)
        set(v) {
            put("auto_reply_text", v.take(500))
        }

    var repeatBreakthrough: Boolean
        get() = get("repeat_caller_breakthrough", "true") == "true"
        set(v) {
            put("repeat_caller_breakthrough", v.toString())
        }

    var vipNumbers: List<String>
        get() = try {
            val a = JSONArray(get("vip_numbers", "[]"))
            (0 until a.length()).map { a.getString(it) }.filter { it.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
        set(v) {
            put(
                "vip_numbers",
                JSONArray(v.map { normalize(it) }.filter { it.isNotEmpty() }.distinct().take(100)).toString(),
            )
        }

    fun lastCall(number: String): Long = get("call_" + hash(number), "0").toLongOrNull() ?: 0
    fun noteCall(number: String, time: Long) {
        if (number.isNotEmpty()) put("call_" + hash(number), time.toString())
    }

    fun noteScreened(number: String, time: Long) {
        if (number.isNotEmpty()) put("screen_" + hash(number), time.toString())
    }

    fun recentlyScreened(number: String, now: Long = System.currentTimeMillis()): Boolean {
        if (number.isEmpty()) return false
        val then = get("screen_" + hash(number), "0").toLongOrNull() ?: 0
        return then > 0 && now >= then && now - then <= 180_000L
    }

    fun reserveSms(number: String, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        if (number.isEmpty()) return@synchronized false
        val name = "sms_" + hash(number)
        val previous = get(name, "0").toLongOrNull() ?: 0
        if (previous > 0 && (now < previous || now - previous < 900_000L)) return@synchronized false
        put(name, now.toString())
        true
    }
}
