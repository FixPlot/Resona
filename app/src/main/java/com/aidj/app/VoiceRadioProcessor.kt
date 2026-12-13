package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.*

@OptIn(UnstableApi::class)
class VoiceRadioProcessor : BaseAudioProcessor() {
    private var sampleRate = 48000
    private var channels = 1
    private var encoding = C.ENCODING_PCM_16BIT

    // 3 biquads: HPF 85Hz, Warmth +2.5dB @ 150Hz, Presence +2.0dB @ 3.5kHz
    private val b0 = DoubleArray(3); private val b1 = DoubleArray(3); private val b2 = DoubleArray(3)
    private val a1 = DoubleArray(3); private val a2 = DoubleArray(3)
    private var z1 = Array(2) { DoubleArray(3) }
    private var z2 = Array(2) { DoubleArray(3) }

    // Soft broadcast compressor
    private var env = 0.0
    private var att = 0.01
    private var rel = 0.001
    private var sampleBuf = DoubleArray(2)

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if ((input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) || input.channelCount !in 1..2) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        sampleRate = input.sampleRate.coerceAtLeast(8000)
        channels = input.channelCount.coerceIn(1, 2)
        encoding = input.encoding
        z1 = Array(channels) { DoubleArray(3) }
        z2 = Array(channels) { DoubleArray(3) }
        sampleBuf = DoubleArray(channels)
        env = 0.0
        att = 1.0 - exp(-1.0 / (0.008 * sampleRate))
        rel = 1.0 - exp(-1.0 / (0.085 * sampleRate))
        buildFilters(sampleRate.toDouble())
        return input
    }

    private fun buildFilters(fs: Double) {
        // 0: HPF 85Hz Q=0.71
        run {
            val w0 = 2.0 * PI * 85.0 / fs
            val cs = cos(w0); val alpha = sin(w0) / (2.0 * 0.71); val a0 = 1.0 + alpha
            b0[0] = ((1.0 + cs) / 2.0) / a0; b1[0] = (-(1.0 + cs)) / a0; b2[0] = ((1.0 + cs) / 2.0) / a0
            a1[0] = (-2.0 * cs) / a0; a2[0] = (1.0 - alpha) / a0
        }
        // 1: Warm proximity +2.5 dB @ 150Hz Q=0.9
        setPeak(1, 145.0, 2.2, 0.9, fs)
        // 2: Vocal clarity +2.0 dB @ 3500Hz Q=1.2
        setPeak(2, 3200.0, 1.8, 1.2, fs)
    }

    private fun setPeak(idx: Int, freq: Double, gainDb: Double, q: Double, fs: Double) {
        val fc = freq.coerceIn(40.0, fs * 0.44)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * fc / fs
        val cs = cos(w0); val alpha = sin(w0) / (2.0 * q); val a0 = 1.0 + alpha / a
        b0[idx] = (1.0 + alpha * a) / a0; b1[idx] = (-2.0 * cs) / a0; b2[idx] = (1.0 - alpha * a) / a0
        a1[idx] = (-2.0 * cs) / a0; a2[idx] = (1.0 - alpha / a) / a0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return
        val out = replaceOutputBuffer(rem)
        if (!AiDjStore.config.value.radioVoiceFx) {
            out.put(inputBuffer)
            out.flip()
            return
        }
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val frames = rem / ((if (is16) 2 else 4) * channels)
        val makeup = 1.36 // ~+3 dB broadcast presence
        val thresh = 0.14 // ~-17 dBFS

        for (f in 0 until frames) {
            var peak = 0.0
            val s = if (sampleBuf.size >= channels) sampleBuf else DoubleArray(channels).also { sampleBuf = it }
            for (c in 0 until channels) {
                var x = if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()
                val c1 = z1[c]; val c2 = z2[c]
                for (k in 0 until 3) {
                    val y = b0[k] * x + c1[k]
                    c1[k] = b1[k] * x - a1[k] * y + c2[k]
                    c2[k] = b2[k] * x - a2[k] * y
                    x = y
                }
                s[c] = x
                val ax = abs(x)
                if (ax > peak) peak = ax
            }
            env += (if (peak > env) att else rel) * (peak - env)
            val gain = if (env > thresh) (thresh / env).pow(0.66) * makeup else makeup
            for (c in 0 until channels) {
                var y = s[c] * gain
                val ay = abs(y)
                if (ay > 0.90) y = sign(y) * (0.90 + 0.09 * tanh((ay - 0.90) / 0.09))
                if (is16) out.putShort((y * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
                else out.putFloat(y.toFloat())
            }
        }
        if (inputBuffer.hasRemaining()) inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    override fun onFlush() { for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }; env = 0.0 }
    override fun onReset() { onFlush() }
}

