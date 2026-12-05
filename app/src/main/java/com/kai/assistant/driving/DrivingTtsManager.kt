package com.kai.assistant.driving

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

object DrivingTtsManager {
    private var engine: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var focus: AudioFocusRequest? = null
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    @Synchronized fun speak(context: Context, text: String) {
        val app = context.applicationContext
        // Yield to Hey KAI / voice session — do not compete for the speaker.
        if (com.kai.assistant.voice.wake.WakeTurnGate.holdsMic()) return
        if (engine == null) {
            pending = text
            engine = TextToSpeech(app) { status ->
                synchronized(this) {
                    ready = status == TextToSpeech.SUCCESS
                    if (ready) {
                        engine?.language = Locale.getDefault()
                        engine?.setAudioAttributes(attrs)
                        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(utteranceId: String?) {}
                            override fun onDone(utteranceId: String?) { abandon(app) }
                            @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { abandon(app) }
                        })
                        val next = pending; pending = null
                        if (next != null && DrivingSettingsStore(app).drivingEnabled) say(app, next)
                    }
                }
            }
        } else if (ready) say(app, text) else pending = text
    }
    private fun say(context: Context, text: String) {
        if (!DrivingSettingsStore(context).drivingEnabled) return
        val manager = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attrs).setOnAudioFocusChangeListener {}.build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return
        focus = request
        engine?.speak(text.take(500), TextToSpeech.QUEUE_FLUSH, Bundle(), "driving-alert")
    }
    @Synchronized private fun abandon(context: Context) { focus?.let { context.getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }; focus = null }
    @Synchronized fun stop(context: Context) { pending = null; engine?.stop(); abandon(context.applicationContext) }
}
