package com.aidj.app

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/**
 * 2048-pt overlapped Radix-2 FFT with fractional-bin interpolation, spatial smoothing,
 * and a paced zero-allocation FIFO ring so 120Hz UI stays butter-smooth despite bursty ExoPlayer decoding.
 */
object AudioSpectrumBus {
    const val FFT_SIZE = 2048
    const val HOP_SIZE = 1024
    const val BARS = 48
    private const val RING_CAP = 16

    private val observers = AtomicInteger(0)
    @Volatile var sampleRate: Int = 48000
    @Volatile var compGrDb: Float = 0f

    private val writeLock = Any()
    private val sampleBuf = FloatArray(FFT_SIZE)
    private var filled = 0

    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val mag = DoubleArray(FFT_SIZE / 2)
    private val hann = DoubleArray(FFT_SIZE) { i ->
        0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
    }
    private val bitRev = IntArray(FFT_SIZE).apply {
        val bits = 11 // log2(2048)
        for (i in 0 until FFT_SIZE) {
            var x = i
            var r = 0
            for (b in 0 until bits) {
                r = (r shl 1) or (x and 1)
                x = x ushr 1
            }
            this[i] = r
        }
    }
    private val cosTab = DoubleArray(FFT_SIZE / 2) { i -> cos(-2.0 * PI * i / FFT_SIZE) }
    private val sinTab = DoubleArray(FFT_SIZE / 2) { i -> sin(-2.0 * PI * i / FFT_SIZE) }

    private val rawBars = FloatArray(BARS)
    private val smoothBars = FloatArray(BARS)

    // Pre-allocated FIFO ring of computed spectrum frames
    private val ringLock = Any()
    private val ring = Array(RING_CAP) { FloatArray(BARS) }
    private var ringRead = 0
    private var ringWrite = 0
    private var ringCount = 0

    fun isActive(): Boolean = observers.get() > 0

    fun registerObserver() {
        observers.incrementAndGet()
    }

    fun unregisterObserver() {
        val left = observers.decrementAndGet().coerceAtLeast(0)
        if (left == 0) {
            observers.set(0)
            clear()
        }
    }

    fun clear() {
        synchronized(writeLock) {
            filled = 0
            sampleBuf.fill(0f)
        }
        synchronized(ringLock) {
            ringRead = 0
            ringWrite = 0
            ringCount = 0
        }
        compGrDb = 0f
    }

    fun queuedCount(): Int = synchronized(ringLock) { ringCount }

    fun pollFrame(dst: FloatArray): Boolean {
        synchronized(ringLock) {
            if (ringCount <= 0) return false
            val src = ring[ringRead]
            System.arraycopy(src, 0, dst, 0, min(dst.size, BARS))
            ringRead = (ringRead + 1) % RING_CAP
            ringCount--
            return true
        }
    }

    fun pushBlock(samples: FloatArray, count: Int) {
        if (observers.get() <= 0 || count <= 0) return
        val n = min(count, samples.size)
        synchronized(writeLock) {
            var idx = 0
            while (idx < n) {
                val need = FFT_SIZE - filled
                val take = min(need, n - idx)
                System.arraycopy(samples, idx, sampleBuf, filled, take)
                filled += take
                idx += take
                if (filled >= FFT_SIZE) {
                    computeSpectrum()
                    // 50% overlap: shift second half to first half
                    System.arraycopy(sampleBuf, HOP_SIZE, sampleBuf, 0, FFT_SIZE - HOP_SIZE)
                    filled = FFT_SIZE - HOP_SIZE
                }
            }
        }
    }

    private fun computeSpectrum() {
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            re[j] = sampleBuf[i] * hann[i]
            im[j] = 0.0
        }

        var size = 2
        while (size <= FFT_SIZE) {
            val half = size ushr 1
            val tabStep = FFT_SIZE / size
            var i = 0
            while (i < FFT_SIZE) {
                var k = 0
                for (j in 0 until half) {
                    val wr = cosTab[k]
                    val wi = sinTab[k]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val tr = wr * re[idx2] - wi * im[idx2]
                    val ti = wr * im[idx2] + wi * re[idx2]
                    re[idx2] = re[idx1] - tr
                    im[idx2] = im[idx1] - ti
                    re[idx1] += tr
                    im[idx1] += ti
                    k += tabStep
                }
                i += size
            }
            size = size shl 1
        }

        val invNorm = 2.0 / FFT_SIZE
        val halfN = FFT_SIZE / 2
        for (k in 0 until halfN) {
            mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]) * invNorm
        }

        val fs = sampleRate.coerceAtLeast(8000).toDouble()
        val maxBin = halfN - 1
        val minF = 28.0
        val maxF = min(18000.0, fs * 0.45)
        val ratio = maxF / minF

        for (b in 0 until BARS) {
            val f0 = minF * ratio.pow(b.toDouble() / BARS)
            val f1 = minF * ratio.pow((b + 1).toDouble() / BARS)
            val fc = minF * ratio.pow((b + 0.5) / BARS)

            val bin0 = f0 * FFT_SIZE / fs
            val bin1 = f1 * FFT_SIZE / fs
            val level = if (bin1 - bin0 < 1.35) {
                // Smooth fractional-bin interpolation in low frequencies (eliminates bass staircase!)
                val binF = (fc * FFT_SIZE / fs).coerceIn(1.0, (maxBin - 1).toDouble())
                val k0 = floor(binF).toInt()
                val frac = binF - k0
                mag[k0] * (1.0 - frac) + mag[k0 + 1] * frac
            } else {
                // RMS + peak blend in mids/highs for organic movement
                val kStart = ceil(bin0).toInt().coerceIn(1, maxBin)
                val kEnd = floor(bin1).toInt().coerceIn(kStart, maxBin)
                var sqSum = 0.0
                var pk = 0.0
                for (k in kStart..kEnd) {
                    val m = mag[k]
                    sqSum += m * m
                    if (m > pk) pk = m
                }
                val rms = sqrt(sqSum / (kEnd - kStart + 1))
                rms * 0.65 + pk * 0.35
            }

            val db = 20.0 * log10(level.coerceAtLeast(1e-5))
            // Balanced perceptual slope (+9 dB across spectrum) & headroom so bars breathe instead of clipping
            val tiltDb = (b.toDouble() / (BARS - 1)) * 9.0
            val linear = ((db + tiltDb + 64.0) / 62.0).coerceIn(0.0, 1.0)
            // Soft S-curve knee at top so loud drops stay expressive
            rawBars[b] = (linear.pow(1.32) * 0.94).toFloat()
        }

        // Subtle 3-tap spatial smoothing for liquid wave silhouette
        for (b in 0 until BARS) {
            val prev = rawBars[(b - 1).coerceAtLeast(0)]
            val cur = rawBars[b]
            val next = rawBars[(b + 1).coerceAtMost(BARS - 1)]
            smoothBars[b] = prev * 0.18f + cur * 0.64f + next * 0.18f
        }

        synchronized(ringLock) {
            System.arraycopy(smoothBars, 0, ring[ringWrite], 0, BARS)
            ringWrite = (ringWrite + 1) % RING_CAP
            if (ringCount < RING_CAP) {
                ringCount++
            } else {
                ringRead = (ringRead + 1) % RING_CAP
            }
        }
    }
}
