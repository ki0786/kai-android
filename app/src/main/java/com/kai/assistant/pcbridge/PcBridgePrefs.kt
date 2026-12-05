package com.kai.assistant.pcbridge

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted Tailscale PC bridge settings. Token never lands in plaintext prefs or the APK.
 */
class PcBridgePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("kai_pc_bridge_secure", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_TAILSCALE_URL = "https://kaif.tail1a52c8.ts.net"
        private const val ALIAS = "kai-pc-bridge-aes-v1"
        private val lock = Any()
    }

    private fun key(): SecretKey = synchronized(lock) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        ).apply {
            init(
                KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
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

    var serverUrl: String
        get() = get("server_url", DEFAULT_TAILSCALE_URL).ifBlank { DEFAULT_TAILSCALE_URL }
        set(v) {
            put("server_url", v.trim().trimEnd('/'))
        }

    var accessToken: String
        get() = get("access_token")
        set(v) {
            put("access_token", v.trim())
        }

    fun isConfigured(): Boolean = serverUrl.isNotBlank() && accessToken.length >= 24
}
