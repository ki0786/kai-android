package com.kai.assistant.uiagent.prefs

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.kai.assistant.uiagent.UiAgentRunLog
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keystore-backed prefs for the on-phone Gemini key, model overrides, and recent runs.
 * No secrets are hardcoded or written to plaintext SharedPreferences.
 */
class UiAgentPrefs(context: Context) {
    private val app = context.applicationContext
    private val secure = app.getSharedPreferences("kai_ui_agent_secure", Context.MODE_PRIVATE)
    private val plain = app.getSharedPreferences("kai_ui_agent", Context.MODE_PRIVATE)

    companion object {
        const val DEFAULT_FAST_MODEL = "gemini-2.0-flash"
        const val DEFAULT_PRO_MODEL = "gemini-2.0-flash"
        private const val ALIAS = "kai-ui-agent-aes-v1"
        private val lock = Any()
        private const val MAX_RUNS = 20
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

    private fun putSecure(name: String, value: String) = synchronized(lock) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        secure.edit().putString(name, Base64.encodeToString(data, Base64.NO_WRAP)).apply()
    }

    private fun getSecure(name: String, default: String = ""): String = synchronized(lock) {
        try {
            val data = Base64.decode(secure.getString(name, null) ?: return@synchronized default, Base64.NO_WRAP)
            require(data.size >= 28)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
            String(cipher.doFinal(data.copyOfRange(12, data.size)), Charsets.UTF_8)
        } catch (_: Exception) {
            default
        }
    }

    var geminiApiKey: String
        get() = getSecure("gemini_api_key")
        set(v) {
            putSecure("gemini_api_key", v.trim())
        }

    var fastModel: String
        get() = getSecure("fast_model", DEFAULT_FAST_MODEL).ifBlank { DEFAULT_FAST_MODEL }
        set(v) {
            putSecure("fast_model", v.trim().ifBlank { DEFAULT_FAST_MODEL })
        }

    var proModel: String
        get() = getSecure("pro_model", DEFAULT_PRO_MODEL).ifBlank { DEFAULT_PRO_MODEL }
        set(v) {
            putSecure("pro_model", v.trim().ifBlank { DEFAULT_PRO_MODEL })
        }

    var enabled: Boolean
        get() = plain.getBoolean("enabled", false)
        set(v) {
            plain.edit().putBoolean("enabled", v).apply()
        }

    fun hasKey(): Boolean = geminiApiKey.length >= 20

    fun keyPresentLabel(): String = if (hasKey()) "Gemini key saved on this phone" else "No Gemini key yet"

    fun recordRun(log: UiAgentRunLog) {
        val arr = try {
            JSONArray(plain.getString("recent_runs", "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        val next = JSONArray()
        next.put(runToJson(log))
        for (i in 0 until minOf(arr.length(), MAX_RUNS - 1)) {
            next.put(arr.getJSONObject(i))
        }
        plain.edit().putString("recent_runs", next.toString()).apply()
    }

    fun recentRuns(): List<UiAgentRunLog> {
        val arr = try {
            JSONArray(plain.getString("recent_runs", "[]"))
        } catch (_: Exception) {
            return emptyList()
        }
        return buildList {
            for (i in 0 until arr.length()) {
                runCatching { runFromJson(arr.getJSONObject(i)) }.getOrNull()?.let { add(it) }
            }
        }
    }

    fun clearKey() {
        putSecure("gemini_api_key", "")
    }

    private fun runToJson(log: UiAgentRunLog): JSONObject = JSONObject()
        .put("id", log.id)
        .put("goal", log.goal)
        .put("mode", log.mode)
        .put("status", log.status)
        .put("steps", log.steps)
        .put("summary", log.summary)
        .put("startedAtMs", log.startedAtMs)
        .put("endedAtMs", log.endedAtMs)

    private fun runFromJson(obj: JSONObject): UiAgentRunLog = UiAgentRunLog(
        id = obj.optString("id"),
        goal = obj.optString("goal"),
        mode = obj.optString("mode"),
        status = obj.optString("status"),
        steps = obj.optInt("steps"),
        summary = obj.optString("summary"),
        startedAtMs = obj.optLong("startedAtMs"),
        endedAtMs = obj.optLong("endedAtMs"),
    )
}
