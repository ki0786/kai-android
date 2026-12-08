package com.kai.assistant.standalone.local

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class LocalBackendMode {
    GPU_AUTO,
    CPU_ONLY,
}

enum class IdleUnloadMode(val timeoutMs: Long?) {
    ONE_MINUTE(60_000L),
    THREE_MINUTES(180_000L),
    FIVE_MINUTES(300_000L),
    MANUAL(null),
}

/**
 * Local on-phone model settings. HF token encrypted; weights live under filesDir/local_models.
 */
class LocalModelPrefs(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS = "kai_local_model_secure"
        private const val ALIAS = "kai-local-model-aes-v1"
        private val lock = Any()

        const val DEFAULT_HF_REPO = "litert-community/gemma-4-E2B-it-litert-lm"
        const val DEFAULT_MODEL_FILE = "gemma-4-E2B-it.litertlm"
        const val DEFAULT_EXPECTED_BYTES = 2_580_000_000L // ~2.58GB
        const val BATTERY_SAVER_SLOT = "battery_saver"
        const val PRIMARY_SLOT = "primary"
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

    var huggingFaceToken: String
        get() = getSecret("hf_token")
        set(v) {
            putSecret("hf_token", v.trim())
        }

    var hfRepo: String
        get() = prefs.getString("hf_repo", DEFAULT_HF_REPO) ?: DEFAULT_HF_REPO
        set(v) {
            prefs.edit().putString("hf_repo", v.trim().ifBlank { DEFAULT_HF_REPO }).apply()
        }

    var activeSlot: String
        get() = prefs.getString("active_slot", PRIMARY_SLOT) ?: PRIMARY_SLOT
        set(v) {
            prefs.edit().putString("active_slot", v).apply()
        }

    var backendMode: LocalBackendMode
        get() = runCatching {
            LocalBackendMode.valueOf(prefs.getString("backend_mode", LocalBackendMode.GPU_AUTO.name)!!)
        }.getOrDefault(LocalBackendMode.GPU_AUTO)
        set(v) {
            prefs.edit().putString("backend_mode", v.name).apply()
        }

    var idleUnloadMode: IdleUnloadMode
        get() = runCatching {
            IdleUnloadMode.valueOf(
                prefs.getString("idle_unload", IdleUnloadMode.THREE_MINUTES.name)!!,
            )
        }.getOrDefault(IdleUnloadMode.THREE_MINUTES)
        set(v) {
            prefs.edit().putString("idle_unload", v.name).apply()
        }

    var expectedBytes: Long
        get() = prefs.getLong("expected_bytes", DEFAULT_EXPECTED_BYTES)
        set(v) {
            prefs.edit().putLong("expected_bytes", v).apply()
        }

    var expectedSha256: String
        get() = prefs.getString("expected_sha256", "") ?: ""
        set(v) {
            prefs.edit().putString("expected_sha256", v.trim().lowercase()).apply()
        }

    fun modelsDir() = appContext.filesDir.resolve("local_models").apply { mkdirs() }

    fun modelFile(slot: String = activeSlot) = modelsDir().resolve(
        when (slot) {
            BATTERY_SAVER_SLOT -> "battery-saver.litertlm"
            else -> DEFAULT_MODEL_FILE
        },
    )
}
