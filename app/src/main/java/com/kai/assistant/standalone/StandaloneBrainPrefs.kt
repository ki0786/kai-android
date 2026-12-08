package com.kai.assistant.standalone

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
 * Keystore-backed prefs for On-Phone AI Brain. Never logs the Gemini key.
 * Personal settings only — never touches kai_books / biz_*.
 */
class StandaloneBrainPrefs(context: Context) {
    private val prefs =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "kai_standalone_brain_secure"
        private const val ALIAS = "kai-standalone-brain-aes-v1"
        private val lock = Any()

        const val DEFAULT_FAST_MODEL = "gemini-2.0-flash"
        const val DEFAULT_PRO_MODEL = "gemini-2.5-pro"
        const val DEFAULT_LIVE_MODEL = "gemini-2.0-flash-live-001"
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

    private fun putSecret(name: String, value: String) = synchronized(lock) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    private fun getSecret(name: String, default: String = ""): String = synchronized(lock) {
        try {
            val raw = prefs.getString(name, null) ?: return@synchronized default
            val data = Base64.decode(raw, Base64.NO_WRAP)
            require(data.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            default
        }
    }

    private fun putPlain(name: String, value: String) {
        prefs.edit().putString(name, value).apply()
    }

    private fun getPlain(name: String, default: String): String =
        prefs.getString(name, default) ?: default

    var geminiApiKey: String
        get() = getSecret("gemini_api_key")
        set(v) {
            putSecret("gemini_api_key", v.trim())
        }

    var fastModel: String
        get() = getPlain("fast_model", DEFAULT_FAST_MODEL).ifBlank { DEFAULT_FAST_MODEL }
        set(v) {
            putPlain("fast_model", v.trim().ifBlank { DEFAULT_FAST_MODEL })
        }

    var proModel: String
        get() = getPlain("pro_model", DEFAULT_PRO_MODEL).ifBlank { DEFAULT_PRO_MODEL }
        set(v) {
            putPlain("pro_model", v.trim().ifBlank { DEFAULT_PRO_MODEL })
        }

    var liveModel: String
        get() = getPlain("live_model", DEFAULT_LIVE_MODEL).ifBlank { DEFAULT_LIVE_MODEL }
        set(v) {
            putPlain("live_model", v.trim().ifBlank { DEFAULT_LIVE_MODEL })
        }

    var standalonePhoneMode: Boolean
        get() = prefs.getBoolean("standalone_phone_mode", true)
        set(v) {
            prefs.edit().putBoolean("standalone_phone_mode", v).apply()
        }

    var brainRouteMode: BrainRouteMode
        get() = runCatching {
            BrainRouteMode.valueOf(getPlain("brain_route_mode", BrainRouteMode.AUTO_HYBRID.name))
        }.getOrDefault(BrainRouteMode.AUTO_HYBRID)
        set(v) {
            putPlain("brain_route_mode", v.name)
        }

    fun hasGeminiKey(): Boolean = geminiApiKey.length >= 20

    fun maskedKeyHint(): String {
        val key = geminiApiKey
        if (key.isBlank()) return "Not set"
        if (key.length < 8) return "Set · ••••"
        return "Set · …${key.takeLast(4)}"
    }
}
