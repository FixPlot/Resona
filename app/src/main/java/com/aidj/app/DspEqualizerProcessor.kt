package com.aidj.app

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.*

@OptIn(UnstableApi::class)
class DspEqualizerProcessor : BaseAudioProcessor() {

    companion object {
        private const val NUM_FILTERS = 12 // 10 graphic bands + 1 Bass shelf + 1 Treble shelf
        private const val PEAK_Q = 1.41
        private const val SHELF_SLOPE = 0.85
        private const val BASS_FREQ = 95.0
        private const val TREBLE_FREQ = 8500.0

        data class FilterBank(
            val b0: DoubleArray,
            val b1: DoubleArray,
            val b2: DoubleArray,
            val a1: DoubleArray,
            val a2: DoubleArray,
            val active: BooleanArray
        )

        fun buildFilterBank(cfg: EqConfig, sampleRate: Int): FilterBank {
            val fs = sampleRate.coerceAtLeast(8000).toDouble()
            val b0 = DoubleArray(NUM_FILTERS) { 1.0 }
            val b1 = DoubleArray(NUM_FILTERS)
            val b2 = DoubleArray(NUM_FILTERS)
            val a1 = DoubleArray(NUM_FILTERS)
            val a2 = DoubleArray(NUM_FILTERS)
            val active = BooleanArray(NUM_FILTERS)

            // 10 Peaking EQ bands (RBJ Audio EQ Cookbook)
            for (i in 0 until 10) {
                val gainDb = cfg.bands.getOrElse(i) { 0f }.toDouble()
                if (abs(gainDb) < 0.05) continue
                val fc = min(EqStore.BAND_FREQS[i], fs * 0.45)
                val a = 10.0.pow(gainDb / 40.0)
                val w0 = 2.0 * PI * fc / fs
                val cs = cos(w0)
                val alpha = sin(w0) / (2.0 * PEAK_Q)

                val a0 = 1.0 + alpha / a
                b0[i] = (1.0 + alpha * a) / a0
                b1[i] = (-2.0 * cs) / a0
                b2[i] = (1.0 - alpha * a) / a0
                a1[i] = (-2.0 * cs) / a0
                a2[i] = (1.0 - alpha / a) / a0
                active[i] = true
            }

            // Filter 10: Low Shelf (Bass Tone)
            val bassDb = cfg.bassDb.toDouble()
            if (abs(bassDb) >= 0.05) {
                val fc = min(BASS_FREQ, fs * 0.40)
                val a = 10.0.pow(bassDb / 40.0)
                val w0 = 2.0 * PI * fc / fs
                val cs = cos(w0)
                val sn = sin(w0)
                val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0).coerceAtLeast(0.01))
                val t = 2.0 * sqrt(a) * alpha

                val a0 = (a + 1.0) + (a - 1.0) * cs + t
                b0[10] = (a * ((a + 1.0) - (a - 1.0) * cs + t)) / a0
                b1[10] = (2.0 * a * ((a - 1.0) - (a + 1.0) * cs)) / a0
                b2[10] = (a * ((a + 1.0) - (a - 1.0) * cs - t)) / a0
                a1[10] = (-2.0 * ((a - 1.0) + (a + 1.0) * cs)) / a0
                a2[10] = ((a + 1.0) + (a - 1.0) * cs - t) / a0
                active[10] = true
            }

            // Filter 11: High Shelf (Treble Tone)
            val trebleDb = cfg.trebleDb.toDouble()
            if (abs(trebleDb) >= 0.05) {
                val fc = min(TREBLE_FREQ, fs * 0.44)
                val a = 10.0.pow(trebleDb / 40.0)
                val w0 = 2.0 * PI * fc / fs
                val cs = cos(w0)
                val sn = sin(w0)
                val alpha = (sn / 2.0) * sqrt(((a + 1.0 / a) * (1.0 / SHELF_SLOPE - 1.0) + 2.0).coerceAtLeast(0.01))
                val t = 2.0 * sqrt(a) * alpha

                val a0 = (a + 1.0) - (a - 1.0) * cs + t
                b0[11] = (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0
                b1[11] = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0
                b2[11] = (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0
                a1[11] = (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0
                a2[11] = ((a + 1.0) - (a - 1.0) * cs - t) / a0
                active[11] = true
            }

            return FilterBank(b0, b1, b2, a1, a2, active)
        }

        /**
         * Exact combined magnitude response in dB across 20Hz..20kHz (log-spaced) for UI spline.
         */
        fun computeResponseCurve(cfg: EqConfig, points: Int = 72): FloatArray {
            val fs = 48000.0
            val bank = buildFilterBank(cfg, fs.toInt())
            val out = FloatArray(points)
            val preamp = cfg.preampDb.toDouble()
            for (p in 0 until points) {
                val frac = p.toDouble() / (points - 1).coerceAtLeast(1)
                val freq = 20.0 * 1000.0.pow(frac) // 20 Hz .. 20 kHz
                val w = 2.0 * PI * freq / fs
                val c1 = cos(w); val s1 = sin(w)
                val c2 = cos(2.0 * w); val s2 = sin(2.0 * w)
                var db = preamp
                for (i in 0 until NUM_FILTERS) {
                    if (!bank.active[i]) continue
                    val nRe = bank.b0[i] + bank.b1[i] * c1 + bank.b2[i] * c2
                    val nIm = -bank.b1[i] * s1 - bank.b2[i] * s2
                    val dRe = 1.0 + bank.a1[i] * c1 + bank.a2[i] * c2
                    val dIm = -bank.a1[i] * s1 - bank.a2[i] * s2
                    val magSq = (nRe * nRe + nIm * nIm) / (dRe * dRe + dIm * dIm).coerceAtLeast(1e-18)
                    db += 10.0 * log10(magSq.coerceAtLeast(1e-12))
                }
                out[p] = db.toFloat()
            }
            return out
        }
    }

    private var sampleRate = 48000
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var appliedVersion = -1L

    private var eqEnabled = false
    private var limiterEnabled = true
    private var preampGain = 1.0
    private var stereoWidth = 1.0
    private var bank = buildFilterBank(EqConfig(), 48000)

    // 64-bit DF2T state per channel x 12 filters
    private var z1: Array<DoubleArray> = Array(2) { DoubleArray(NUM_FILTERS) }
    private var z2: Array<DoubleArray> = Array(2) { DoubleArray(NUM_FILTERS) }

    // Stereo-linked smooth dynamic limiter state
    private var limGain = 1.0
    private var limAttack = 0.02
    private var limRelease = 0.00025

    override fun onConfigure(input: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(input)
        }
        sampleRate = input.sampleRate.coerceAtLeast(8000)
        channels = input.channelCount.coerceAtLeast(1)
        encoding = input.encoding
        z1 = Array(channels) { DoubleArray(NUM_FILTERS) }
        z2 = Array(channels) { DoubleArray(NUM_FILTERS) }
        limGain = 1.0
        limAttack = 1.0 - exp(-1.0 / (0.0012 * sampleRate))
        limRelease = 1.0 - exp(-1.0 / (0.090 * sampleRate))
        appliedVersion = -1L
        return input
    }

    private fun refreshConfig(cfg: EqConfig) {
        val wasEnabled = eqEnabled
        eqEnabled = cfg.enabled
        limiterEnabled = cfg.limiter
        preampGain = 10.0.pow(cfg.preampDb.toDouble() / 20.0)
        stereoWidth = cfg.stereoWidth.toDouble().coerceIn(0.0, 1.5)
        bank = buildFilterBank(cfg, sampleRate)
        if (!wasEnabled && eqEnabled) {
            clearStates()
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val rem = inputBuffer.remaining()
        if (rem == 0) return

        val v = EqStore.version
        if (v != appliedVersion) {
            refreshConfig(EqStore.config.value)
            appliedVersion = v
        }

        val out = replaceOutputBuffer(rem)
        if (!eqEnabled) {
            out.put(inputBuffer)
            out.flip()
            return
        }

        val b0 = bank.b0; val b1 = bank.b1; val b2 = bank.b2
        val a1 = bank.a1; val a2 = bank.a2; val act = bank.active
        val pre = preampGain
        val width = stereoWidth
        val doStereo = channels == 2 && abs(width - 1.0) > 0.005
        val doLim = limiterEnabled
        val att = limAttack
        val rel = limRelease
        val is16 = encoding == C.ENCODING_PCM_16BIT
        val bytesPerSample = if (is16) 2 else 4
        val frameBytes = bytesPerSample * channels
        val frames = rem / frameBytes

        if (channels == 2) {
            val z1L = z1[0]; val z2L = z2[0]
            val z1R = z1[1]; val z2R = z2[1]
            var lg = limGain

            for (f in 0 until frames) {
                var l = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre
                var r = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre

                for (k in 0 until NUM_FILTERS) {
                    if (!act[k]) continue
                    val bk0 = b0[k]; val bk1 = b1[k]; val bk2 = b2[k]
                    val ak1 = a1[k]; val ak2 = a2[k]

                    val yl = bk0 * l + z1L[k]
                    z1L[k] = bk1 * l - ak1 * yl + z2L[k]
                    z2L[k] = bk2 * l - ak2 * yl
                    l = yl

                    val yr = bk0 * r + z1R[k]
                    z1R[k] = bk1 * r - ak1 * yr + z2R[k]
                    z2R[k] = bk2 * r - ak2 * yr
                    r = yr
                }

                if (doStereo) {
                    val mid = 0.5 * (l + r)
                    val side = 0.5 * (l - r) * width
                    l = mid + side
                    r = mid - side
                }

                if (doLim) {
                    val peak = max(abs(l), abs(r))
                    val targetG = if (peak > 0.88) 0.88 / peak else 1.0
                    lg += (if (targetG < lg) att else rel) * (targetG - lg)
                    l = softCeil(l * lg)
                    r = softCeil(r * lg)
                } else {
                    l = l.coerceIn(-1.0, 1.0)
                    r = r.coerceIn(-1.0, 1.0)
                }

                if (is16) {
                    out.putShort((l * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
                    out.putShort((r * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
                } else {
                    out.putFloat(l.toFloat())
                    out.putFloat(r.toFloat())
                }
            }
            limGain = lg
        } else {
            val ch = channels
            var lg = limGain
            val tmp = DoubleArray(ch)
            for (f in 0 until frames) {
                var peak = 0.0
                for (c in 0 until ch) {
                    var x = (if (is16) inputBuffer.short / 32768.0 else inputBuffer.float.toDouble()) * pre
                    val z1c = z1[c]; val z2c = z2[c]
                    for (k in 0 until NUM_FILTERS) {
                        if (!act[k]) continue
                        val y = b0[k] * x + z1c[k]
                        z1c[k] = b1[k] * x - a1[k] * y + z2c[k]
                        z2c[k] = b2[k] * x - a2[k] * y
                        x = y
                    }
                    tmp[c] = x
                    val ax = abs(x)
                    if (ax > peak) peak = ax
                }
                if (doLim) {
                    val targetG = if (peak > 0.88) 0.88 / peak else 1.0
                    lg += (if (targetG < lg) att else rel) * (targetG - lg)
                }
                for (c in 0 until ch) {
                    val v = if (doLim) softCeil(tmp[c] * lg) else tmp[c].coerceIn(-1.0, 1.0)
                    if (is16) out.putShort((v * 32767.0).roundToInt().coerceIn(-32768, 32767).toShort())
                    else out.putFloat(v.toFloat())
                }
            }
            limGain = lg
        }

        if (inputBuffer.hasRemaining()) out.put(inputBuffer)
        sanitizeDenormals()
        out.flip()
    }

    private fun softCeil(x: Double): Double {
        val ax = abs(x)
        if (ax <= 0.94) return x
        return sign(x) * (0.94 + 0.059 * tanh((ax - 0.94) / 0.059))
    }

    private fun sanitizeDenormals() {
        for (c in z1.indices) {
            val a = z1[c]; val b = z2[c]
            for (k in 0 until NUM_FILTERS) {
                if (abs(a[k]) < 1e-24) a[k] = 0.0
                if (abs(b[k]) < 1e-24) b[k] = 0.0
            }
        }
    }

    private fun clearStates() {
        for (c in z1.indices) {
            z1[c].fill(0.0)
            z2[c].fill(0.0)
        }
        limGain = 1.0
    }

    override fun onFlush() = clearStates()
    override fun onReset() {
        z1 = Array(2) { DoubleArray(NUM_FILTERS) }
        z2 = Array(2) { DoubleArray(NUM_FILTERS) }
        limGain = 1.0
        appliedVersion = -1L
    }
}
