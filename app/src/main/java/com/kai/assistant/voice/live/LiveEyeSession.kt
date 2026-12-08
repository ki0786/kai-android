package com.kai.assistant.voice.live

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Live Eye — Gemini Live WebSocket session for on-phone voice.
 * API key is only used to open the socket; never logged.
 */
class LiveEyeSession(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String,
    private val http: OkHttpClient = defaultClient(),
    private val listener: LiveEyeListener = object : LiveEyeListener {},
) {
    private val _state = MutableStateFlow(LiveEyeConnectionState.DISCONNECTED)
    val state: StateFlow<LiveEyeConnectionState> = _state.asStateFlow()

    private var socket: WebSocket? = null
    private val setupSent = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    fun connect() {
        if (_state.value == LiveEyeConnectionState.CONNECTING ||
            _state.value == LiveEyeConnectionState.LIVE ||
            _state.value == LiveEyeConnectionState.SETUP
        ) {
            return
        }
        closed.set(false)
        setupSent.set(false)
        val key = apiKeyProvider().trim()
        if (key.isBlank()) {
            _state.value = LiveEyeConnectionState.FAILED
            listener.onError("Gemini API key not set. Open Settings → On-Phone AI Brain.")
            return
        }
        _state.value = LiveEyeConnectionState.CONNECTING
        val url = try {
            LiveEyeProtocol.websocketUrl(key)
        } catch (t: Throwable) {
            _state.value = LiveEyeConnectionState.FAILED
            listener.onError(t.message ?: "Live Eye URL failed")
            return
        }
        val request = Request.Builder().url(url).build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (closed.get()) {
                    webSocket.close(1000, "closed")
                    return
                }
                _state.value = LiveEyeConnectionState.SETUP
                val setup = LiveEyeProtocol.setupMessage(modelProvider())
                webSocket.send(setup)
                setupSent.set(true)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val event = LiveEyeProtocol.parseServerEvent(text)) {
                    LiveEyeServerEvent.SetupComplete -> {
                        _state.value = LiveEyeConnectionState.LIVE
                        listener.onSetupComplete()
                    }
                    is LiveEyeServerEvent.ServerContent -> {
                        if (event.interrupted) listener.onInterrupted()
                        listener.onServerContent(event)
                    }
                    is LiveEyeServerEvent.Error -> {
                        _state.value = LiveEyeConnectionState.FAILED
                        listener.onError(event.message)
                    }
                    is LiveEyeServerEvent.Unknown -> Unit
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                _state.value = LiveEyeConnectionState.FAILED
                listener.onError(LiveEyeProtocol.sanitize(t.message ?: "Live Eye connection failed"))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                _state.value = LiveEyeConnectionState.CLOSING
                webSocket.close(code, reason)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                _state.value = LiveEyeConnectionState.DISCONNECTED
                listener.onClosed()
            }
        })
    }

    fun sendText(text: String): Boolean {
        val ws = socket ?: return false
        if (_state.value != LiveEyeConnectionState.LIVE) return false
        return ws.send(LiveEyeProtocol.clientTextTurn(text))
    }

    fun sendPcm16Base64(base64: String): Boolean {
        val ws = socket ?: return false
        if (_state.value != LiveEyeConnectionState.LIVE) return false
        return ws.send(LiveEyeProtocol.realtimeAudioPcm16Base64(base64))
    }

    fun endAudioStream(): Boolean {
        val ws = socket ?: return false
        if (_state.value != LiveEyeConnectionState.LIVE) return false
        return ws.send(LiveEyeProtocol.realtimeAudioStreamEnd())
    }

    fun disconnect() {
        closed.set(true)
        _state.value = LiveEyeConnectionState.CLOSING
        socket?.close(1000, "client disconnect")
        socket = null
        _state.value = LiveEyeConnectionState.DISCONNECTED
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .pingInterval(15, TimeUnit.SECONDS)
            .build()
    }
}

interface LiveEyeListener {
    fun onSetupComplete() {}
    fun onServerContent(event: LiveEyeServerEvent.ServerContent) {}
    fun onInterrupted() {}
    fun onError(message: String) {}
    fun onClosed() {}
}
