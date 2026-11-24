package com.aidj.app

import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

/**
 * Thread-safe real-time 1024-pt Radix-2 FFT spectrum tap fed directly from DspEqualizerProcessor.
 * Runs ONLY while the Equalizer screen is visible (0% CPU overhead otherwise).
 */
object AudioSpectrumBus {
    const val FFT_SIZE = 1024
    const val BARS = 48

    private val observers = AtomicInteger(0)
    @Volatile var sampleRate: Int = 48000
    @Volatile var compGrDb: Float = 0f

    private val writeLock = Any()
    private val sampleBuf = FloatArray(FFT_SIZE)
    private var writePos = 0

    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val hann = DoubleArray(FFT_SIZE) { i ->
        0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))
    }
    private val bitRev = IntArray(FFT_SIZE).apply {
        val bits = 10 // log2(1024)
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

    private val barLock = Any()
    private val latestBars = FloatArray(BARS)
    private val tempBars = FloatArray(BARS)

    fun isActive(): Boolean = observers.get() > 0

    fun registerObserver() {
        observers.incrementAndGet()
    }

    fun unregisterObserver() {
        val left = observers.decrementAndGet().coerceAtLeast(0)
        if (left == 0) {
            observers.set(0)
            synchronized(barLock) { latestBars.fill(0f) }
        }
    }

    fun clear() {
        synchronized(writeLock) { writePos = 0 }
        compGrDb = 0f
        synchronized(barLock) { latestBars.fill(0f) }
    }

    fun pushBlock(samples: FloatArray, count: Int) {
        if (observers.get() <= 0 || count <= 0) return
        val n = min(count, samples.size)
        synchronized(writeLock) {
            var idx = 0
            while (idx < n) {
                val space = FFT_SIZE - writePos
                val take = min(space, n - idx)
                System.arraycopy(samples, idx, sampleBuf, writePos, take)
                writePos += take
                idx += take
                if (writePos >= FFT_SIZE) {
                    writePos = 0
                    computeSpectrum()
                }
            }
        }
    }

    fun readBars(dst: FloatArray) {
        synchronized(barLock) {
            val n = min(dst.size, BARS)
            System.arraycopy(latestBars, 0, dst, 0, n)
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

        val fs = sampleRate.coerceAtLeast(8000).toDouble()
        val maxBin = FFT_SIZE / 2 - 1
        val minF = 24.0
        val maxF = min(18500.0, fs * 0.46)
        val ratio = maxF / minF
        val invNorm = 2.0 / FFT_SIZE

        for (b in 0 until BARS) {
            val f0 = minF * ratio.pow(b.toDouble() / BARS)
            val f1 = minF * ratio.pow((b + 1).toDouble() / BARS)
            val b0 = (f0 * FFT_SIZE / fs).toInt().coerceIn(1, maxBin)
            val b1 = (f1 * FFT_SIZE / fs).toInt().coerceIn(b0, maxBin)

            var peakMag = 0.0
            for (k in b0..b1) {
                val m = sqrt(re[k] * re[k] + im[k] * im[k]) * invNorm
                if (m > peakMag) peakMag = m
            }
            val db = 20.0 * log10(peakMag.coerceAtLeast(1e-5))
            val tiltDb = (b.toDouble() / (BARS - 1)) * 7.5
            val norm = ((db + tiltDb + 58.0) / 52.0).coerceIn(0.0, 1.0).pow(1.15).toFloat()
            tempBars[b] = norm
        }

        synchronized(barLock) {
            for (i in 0 until BARS) {
                val cur = latestBars[i]
                val nxt = tempBars[i]
                latestBars[i] = if (nxt > cur) cur + (nxt - cur) * 0.68f else cur + (nxt - cur) * 0.28f
            }
        }
    }
}
