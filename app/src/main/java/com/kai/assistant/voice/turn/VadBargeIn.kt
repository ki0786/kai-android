package com.kai.assistant.voice.turn

import android.media.AudioRecord
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor

/**
 * Energy VAD + optional AEC/NS/AGC attach for barge-in while TTS is playing.
 * Pure VAD math is unit-tested; effect attach is best-effort on device.
 */
object VadBargeIn {
    const val DEFAULT_THRESHOLD = 1_800.0
    const val DEFAULT_HANGOVER_FRAMES = 4

    /** RMS of PCM16 mono samples. */
    fun rms(samples: ShortArray, length: Int = samples.size): Double {
        if (length <= 0) return 0.0
        var sum = 0.0
        val n = length.coerceAtMost(samples.size)
        for (i in 0 until n) {
            val v = samples[i].toDouble()
            sum += v * v
        }
        return kotlin.math.sqrt(sum / n)
    }

    /**
     * True when frame energy exceeds [threshold] after optional hangover.
     * [hangoverLeft] is mutated by the caller via return value.
     */
    fun isSpeech(
        rms: Double,
        threshold: Double = DEFAULT_THRESHOLD,
        hangoverLeft: Int,
        hangoverFrames: Int = DEFAULT_HANGOVER_FRAMES,
    ): Pair<Boolean, Int> {
        return if (rms >= threshold) {
            true to hangoverFrames
        } else if (hangoverLeft > 0) {
            true to (hangoverLeft - 1)
        } else {
            false to 0
        }
    }

    /**
     * Barge-in when VAD fires during SPEAKING and the STT echo guard also agrees
     * (or when [forceEnergyOnly] for Live Eye energy path).
     */
    fun shouldInterrupt(
        speaking: Boolean,
        vadSpeech: Boolean,
        sttBargeOk: Boolean,
        forceEnergyOnly: Boolean = false,
    ): Boolean {
        if (!speaking || !vadSpeech) return false
        return forceEnergyOnly || sttBargeOk
    }

    data class AecBundle(
        val aec: AcousticEchoCanceler?,
        val ns: NoiseSuppressor?,
        val agc: AutomaticGainControl?,
    ) {
        fun release() {
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { agc?.release() }
        }
    }

    fun attachEffects(audioSessionId: Int): AecBundle {
        if (audioSessionId == AudioRecord.ERROR || audioSessionId < 0) {
            return AecBundle(null, null, null)
        }
        val aec = if (AcousticEchoCanceler.isAvailable()) {
            runCatching {
                AcousticEchoCanceler.create(audioSessionId)?.also { it.enabled = true }
            }.getOrNull()
        } else {
            null
        }
        val ns = if (NoiseSuppressor.isAvailable()) {
            runCatching {
                NoiseSuppressor.create(audioSessionId)?.also { it.enabled = true }
            }.getOrNull()
        } else {
            null
        }
        val agc = if (AutomaticGainControl.isAvailable()) {
            runCatching {
                AutomaticGainControl.create(audioSessionId)?.also { it.enabled = true }
            }.getOrNull()
        } else {
            null
        }
        return AecBundle(aec, ns, agc)
    }
}

/** Mutable hangover tracker for streaming mic frames. */
class VadTracker(
    private val threshold: Double = VadBargeIn.DEFAULT_THRESHOLD,
    private val hangoverFrames: Int = VadBargeIn.DEFAULT_HANGOVER_FRAMES,
) {
    private var hangover = 0
    var lastRms: Double = 0.0
        private set
    var speech: Boolean = false
        private set

    fun onPcm16(samples: ShortArray, length: Int = samples.size): Boolean {
        lastRms = VadBargeIn.rms(samples, length)
        val (active, next) = VadBargeIn.isSpeech(lastRms, threshold, hangover, hangoverFrames)
        hangover = next
        speech = active
        return active
    }

    fun reset() {
        hangover = 0
        lastRms = 0.0
        speech = false
    }
}
