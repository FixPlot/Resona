package com.aidj.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.FileOutputStream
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
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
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
        out.flip()
    }

    override fun onFlush() { for (c in z1.indices) { z1[c].fill(0.0); z2[c].fill(0.0) }; env = 0.0 }
    override fun onReset() { onFlush() }
}

object DjJingle {
    fun ensureFile(ctx: Context): File {
        val f = File(ctx.cacheDir, "dj_jingle_v2.wav")
        if (f.exists() && f.length() > 1000L) return f
        val sr = 24000
        val durSec = 0.36
        val n = (sr * durSec).toInt()
        val pcm = ByteArray(n * 2)
        // Warm Spotify-like Rhodes major-9 chord (F#3, A#3, C#4, E#4, G#4)
        val freqs = doubleArrayOf(277.18, 349.23, 415.30)
        val amps = doubleArrayOf(0.26, 0.22, 0.18)
        val delays = doubleArrayOf(0.0, 0.045, 0.095)

        for (i in 0 until n) {
            val t = i.toDouble() / sr
            var sum = 0.0
            for (k in freqs.indices) {
                val tk = t - delays[k]
                if (tk <= 0.0) continue
                val attack = (tk / 0.018).coerceIn(0.0, 1.0)
                val decay = exp(-tk * (6.8 + k * 0.8))
                val tone = sin(2.0 * PI * freqs[k] * tk) + 0.22 * sin(4.0 * PI * freqs[k] * tk) * exp(-tk * 7.0)
                sum += tone * amps[k] * attack * decay
            }
            val fadeOut = if (t > durSec - 0.12) ((durSec - t) / 0.12).coerceIn(0.0, 1.0) else 1.0
            val v = (sum * fadeOut * 0.50 * 32767.0).roundToInt().coerceIn(-32768, 32767)
            pcm[i * 2] = (v and 0xFF).toByte()
            pcm[i * 2 + 1] = ((v ushr 8) and 0xFF).toByte()
        }

        val hdr = ByteArray(44)
        fun putInt(off: Int, v: Int) {
            hdr[off] = (v and 0xFF).toByte(); hdr[off + 1] = ((v ushr 8) and 0xFF).toByte()
            hdr[off + 2] = ((v ushr 16) and 0xFF).toByte(); hdr[off + 3] = ((v ushr 24) and 0xFF).toByte()
        }
        "RIFF".toByteArray().copyInto(hdr, 0); putInt(4, pcm.size + 36)
        "WAVEfmt ".toByteArray().copyInto(hdr, 8); putInt(16, 16)
        hdr[20] = 1; hdr[22] = 1; putInt(24, sr); putInt(28, sr * 2)
        hdr[32] = 2; hdr[34] = 16; "data".toByteArray().copyInto(hdr, 36); putInt(40, pcm.size)
        FileOutputStream(f).use { it.write(hdr); it.write(pcm) }
        return f
    }
}
