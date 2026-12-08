package com.kai.assistant.voice.live

import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemini Live (BidiGenerateContent) WebSocket message builders/parsers.
 * Never embeds or logs API keys.
 */
object LiveEyeProtocol {
    const val DEFAULT_WS_BASE =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    fun websocketUrl(apiKey: String, base: String = DEFAULT_WS_BASE): String {
        val key = apiKey.trim()
        require(key.isNotBlank()) { "Gemini API key not set" }
        val sep = if (base.contains("?")) "&" else "?"
        return "$base${sep}key=$key"
    }

    fun setupMessage(
        model: String,
        systemInstruction: String = "You are KAI Live Eye — a concise on-phone voice assistant. Never invent credentials or business ledger data.",
        responseModality: String = "AUDIO",
        enableBargeIn: Boolean = true,
    ): String {
        val modelName = if (model.startsWith("models/")) model else "models/$model"
        val setup = JSONObject()
            .put("model", modelName)
            .put(
                "generationConfig",
                JSONObject().put(
                    "responseModalities",
                    JSONArray().put(responseModality),
                ),
            )
            .put(
                "systemInstruction",
                JSONObject().put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", systemInstruction)),
                ),
            )
        if (enableBargeIn) {
            setup.put(
                "realtimeInputConfig",
                JSONObject()
                    .put(
                        "automaticActivityDetection",
                        JSONObject()
                            .put("disabled", false)
                            .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                            .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH"),
                    )
                    .put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                    .put("turnCoverage", "TURN_INCLUDES_ONLY_ACTIVITY"),
            )
            setup.put("inputAudioTranscription", JSONObject())
            setup.put("outputAudioTranscription", JSONObject())
        }
        return JSONObject().put("setup", setup).toString()
    }

    fun clientTextTurn(text: String, turnComplete: Boolean = true): String {
        val turn = JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", text)))
        return JSONObject()
            .put(
                "clientContent",
                JSONObject()
                    .put("turns", JSONArray().put(turn))
                    .put("turnComplete", turnComplete),
            )
            .toString()
    }

    fun realtimeAudioPcm16Base64(base64Pcm: String, mime: String = "audio/pcm;rate=16000"): String {
        return JSONObject()
            .put(
                "realtimeInput",
                JSONObject().put(
                    "audio",
                    JSONObject()
                        .put("data", base64Pcm)
                        .put("mimeType", mime),
                ),
            )
            .toString()
    }

    fun realtimeAudioStreamEnd(): String =
        JSONObject().put("realtimeInput", JSONObject().put("audioStreamEnd", true)).toString()

    fun parseServerEvent(raw: String): LiveEyeServerEvent {
        val json = try {
            JSONObject(raw)
        } catch (_: Throwable) {
            return LiveEyeServerEvent.Unknown(raw.take(120))
        }
        if (json.has("setupComplete") || json.optJSONObject("setupComplete") != null) {
            return LiveEyeServerEvent.SetupComplete
        }
        val server = json.optJSONObject("serverContent")
        if (server != null) {
            val interrupted = server.optBoolean("interrupted", false)
            val turnComplete = server.optBoolean("turnComplete", false)
            val modelTurn = server.optJSONObject("modelTurn")
            val parts = modelTurn?.optJSONArray("parts")
            var text = ""
            var audioB64: String? = null
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val p = parts.optJSONObject(i) ?: continue
                    val t = p.optString("text")
                    if (t.isNotBlank()) text += t
                    val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                    if (inline != null && inline.optString("data").isNotBlank()) {
                        audioB64 = inline.optString("data")
                    }
                }
            }
            val outTx = server.optJSONObject("outputTranscription")?.optString("text").orEmpty()
            val inTx = server.optJSONObject("inputTranscription")?.optString("text").orEmpty()
            return LiveEyeServerEvent.ServerContent(
                text = text.ifBlank { outTx },
                inputTranscription = inTx,
                audioBase64 = audioB64,
                interrupted = interrupted,
                turnComplete = turnComplete,
            )
        }
        val err = json.optJSONObject("error")
        if (err != null) {
            val msg = err.optString("message").ifBlank { "Live Eye error" }
            return LiveEyeServerEvent.Error(sanitize(msg))
        }
        return LiveEyeServerEvent.Unknown(raw.take(120))
    }

    fun sanitize(message: String): String =
        message
            .replace(Regex("key=[^&\\s]+", RegexOption.IGNORE_CASE), "key=***")
            .replace(Regex("AIza[0-9A-Za-z\\-_]{10,}"), "AIza***")
            .take(280)
}

sealed class LiveEyeServerEvent {
    data object SetupComplete : LiveEyeServerEvent()
    data class ServerContent(
        val text: String = "",
        val inputTranscription: String = "",
        val audioBase64: String? = null,
        val interrupted: Boolean = false,
        val turnComplete: Boolean = false,
    ) : LiveEyeServerEvent()
    data class Error(val message: String) : LiveEyeServerEvent()
    data class Unknown(val snippet: String) : LiveEyeServerEvent()
}

enum class LiveEyeConnectionState {
    DISCONNECTED,
    CONNECTING,
    SETUP,
    LIVE,
    CLOSING,
    FAILED,
}
