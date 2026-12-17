package com.aidj.app

import android.os.SystemClock
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

object AudioSpectrumBus {
    const val FFT_SIZE = 2048
    const val HOP_SIZE = 1024
    const val BARS = 48
    const val WAVE_POINTS = 64
    private const val RING_CAP = 96

    private val observers = AtomicInteger(0)
    @Volatile var sampleRate: Int = 48000
    @Volatile var compGrDb: Float = 0f
    @Volatile var limGrDb: Float = 0f
    @Volatile var autoPreampCutDb: Float = 0f
    @Volatile var clipPeakDb: Float = 0f
    @Volatile var userDelayOffsetMs: Long = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var workerJob: Job? = null

    private val ringLock = Any()
    private val ring = Array(RING_CAP) { FloatArray(BARS) }
    private val waveRing = Array(RING_CAP) { FloatArray(WAVE_POINTS) }
    private val ringTime = LongArray(RING_CAP)
    private var ringRead = 0
    private var ringWrite = 0
    private var ringCount = 0

    private val pullBuf = FloatArray(4096)
    private val sampleBuf = FloatArray(FFT_SIZE)
    private val telBuf = FloatArray(4)
    private var filled = 0
    private var lastStamped = -1.0

    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val mag = DoubleArray(FFT_SIZE / 2)
    private val hann = DoubleArray(FFT_SIZE) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1))) }
    private val bitRev = IntArray(FFT_SIZE).apply {
        for (i in 0 until FFT_SIZE) {
            var x = i; var r = 0
            for (b in 0 until 11) { r = (r shl 1) or (x and 1); x = x ushr 1 }
            this[i] = r
        }
    }
    private val cosTab = DoubleArray(FFT_SIZE / 2) { i -> cos(-2.0 * PI * i / FFT_SIZE) }
    private val sinTab = DoubleArray(FFT_SIZE / 2) { i -> sin(-2.0 * PI * i / FFT_SIZE) }
    private val rawBars = FloatArray(BARS)
    private val smoothBars = FloatArray(BARS)
    private val rawWave = FloatArray(WAVE_POINTS)
    private var cachedFs = -1.0
    private val barK0 = IntArray(BARS)
    private val barK1 = IntArray(BARS)
    private val barFrac = DoubleArray(BARS)
    private val barIsInterp = BooleanArray(BARS)
    private val barTilt = DoubleArray(BARS) { b -> (b.toDouble() / (BARS - 1)) * 9.0 }

    private fun ensureBarBins(fs: Double) {
        if (fs == cachedFs) return
        cachedFs = fs
        val maxBin = FFT_SIZE / 2 - 1
        val minF = 28.0
        val maxF = min(18000.0, fs * 0.45)
        val ratio = maxF / minF
        for (b in 0 until BARS) {
            val f0 = minF * ratio.pow(b.toDouble() / BARS)
            val f1 = minF * ratio.pow((b + 1).toDouble() / BARS)
            val fc = minF * ratio.pow((b + 0.5) / BARS)
            val bin0 = f0 * FFT_SIZE / fs
            val bin1 = f1 * FFT_SIZE / fs
            if (bin1 - bin0 < 1.35) {
                val bf = (fc * FFT_SIZE / fs).coerceIn(1.0, (maxBin - 1).toDouble())
                val k0 = floor(bf).toInt()
                barIsInterp[b] = true; barK0[b] = k0; barFrac[b] = bf - k0
            } else {
                val ks = ceil(bin0).toInt().coerceIn(1, maxBin)
                val ke = floor(bin1).toInt().coerceIn(ks, maxBin)
                barIsInterp[b] = false; barK0[b] = ks; barK1[b] = ke
            }
        }
    }

    fun isActive(): Boolean = observers.get() > 0

    @Synchronized
    fun registerObserver() {
        if (observers.incrementAndGet() == 1) {
            if (NativeAudioEngine.loaded) {
                val sr = NativeAudioEngine.getActualSampleRate()
                if (sr > 0) sampleRate = sr
                NativeAudioEngine.setSpectrumEnabled(true)
            }
            startWorker()
        }
    }

    @Synchronized
    fun unregisterObserver() {
        val left = observers.decrementAndGet().coerceAtLeast(0)
        if (left == 0) {
            observers.set(0)
            if (NativeAudioEngine.loaded) NativeAudioEngine.setSpectrumEnabled(false)
            workerJob?.cancel()
            workerJob = null
            clear()
        }
    }

    fun clear() {
        synchronized(ringLock) { ringRead = 0; ringWrite = 0; ringCount = 0 }
        compGrDb = 0f; limGrDb = 0f; clipPeakDb = 0f
    }

    fun clearLane(@Suppress("UNUSED_PARAMETER") lane: Int) = clear()

    private fun startWorker() {
        workerJob?.cancel()
        workerJob = workerScope.launch {
            filled = 0
            lastStamped = -1.0
            sampleBuf.fill(0f)
            var metaTick = 0
            var cachedHwLeadMs = 45.0
            while (isActive && observers.get() > 0) {
                if (NativeAudioEngine.loaded) {
                    val refreshMeta = (metaTick++ and 7) == 0
                    if (refreshMeta) {
                        val srNow = NativeAudioEngine.getActualSampleRate()
                        if (srNow > 0) sampleRate = srNow
                        cachedHwLeadMs = NativeAudioEngine.getHwLatencyMs().coerceIn(0, 600).toDouble()
                    }
                    NativeAudioEngine.getTelemetry(telBuf)
                    compGrDb = telBuf[0]
                    limGrDb = telBuf[1]
                    autoPreampCutDb = telBuf[2]
                    clipPeakDb = telBuf[3]

                    val n = NativeAudioEngine.readSpectrumSamples(pullBuf, pullBuf.size)
                    if (n > 0) {
                        val fs = sampleRate.coerceAtLeast(8000).toDouble()
                        val endPlayAt = SystemClock.elapsedRealtime().toDouble() + cachedHwLeadMs
                        val hopMs = (HOP_SIZE * 1000.0) / fs
                        var consumed = 0
                        while (consumed < n) {
                            val take = min(FFT_SIZE - filled, n - consumed)
                            System.arraycopy(pullBuf, consumed, sampleBuf, filled, take)
                            filled += take
                            consumed += take
                            if (filled >= FFT_SIZE) {
                                val samplesBeforeEnd = (n - consumed) + (FFT_SIZE / 2)
                                val rawPlayAt = endPlayAt - (samplesBeforeEnd * 1000.0) / fs
                                val stamped = if (lastStamped < 0.0 || abs(rawPlayAt - (lastStamped + hopMs)) > 90.0) {
                                    rawPlayAt
                                } else {
                                    val expMs = lastStamped + hopMs
                                    expMs + (rawPlayAt - expMs) * 0.25
                                }
                                lastStamped = stamped
                                computeSpectrum(fs, stamped.roundToLong())
                                System.arraycopy(sampleBuf, HOP_SIZE, sampleBuf, 0, FFT_SIZE - HOP_SIZE)
                                filled = FFT_SIZE - HOP_SIZE
                            }
                        }
                        continue
                    }
                }
                delay(if (NativeAudioEngine.loaded && NativeAudioEngine.hasActivePlayingLane()) 18L else 140L)
            }
        }
    }

    fun sampleAt(nowMs: Long, dst: FloatArray): Boolean {
        val n = min(dst.size, BARS)
        val targetMs = nowMs - userDelayOffsetMs.coerceIn(-400L, 600L)
        synchronized(ringLock) {
            if (ringCount <= 0) return false
            while (ringCount >= 2) {
                val nextIdx = (ringRead + 1) % RING_CAP
                if (ringTime[nextIdx] <= targetMs) { ringRead = nextIdx; ringCount-- } else break
            }
            val t0 = ringTime[ringRead]
            if (t0 > targetMs) {
                if (t0 - targetMs > 2500L) { ringRead = 0; ringWrite = 0; ringCount = 0 }
                return false
            }
            if (ringCount >= 2) {
                val nextIdx = (ringRead + 1) % RING_CAP
                val span = (ringTime[nextIdx] - t0).coerceAtLeast(1L)
                val frac = ((targetMs - t0).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                val f0 = ring[ringRead]; val f1 = ring[nextIdx]
                for (i in 0 until n) dst[i] = f0[i] + (f1[i] - f0[i]) * frac
                return true
            }
            if (targetMs - t0 <= 180L) {
                System.arraycopy(ring[ringRead], 0, dst, 0, n)
                return true
            }
            ringRead = (ringRead + 1) % RING_CAP
            ringCount--
            return false
        }
    }

    fun sampleFrameAt(nowMs: Long, dstBars: FloatArray, dstWave: FloatArray): Boolean {
        val nb = min(dstBars.size, BARS)
        val nw = min(dstWave.size, WAVE_POINTS)
        val targetMs = nowMs - userDelayOffsetMs.coerceIn(-400L, 600L)
        synchronized(ringLock) {
            if (ringCount <= 0) return false
            while (ringCount >= 2) {
                val nextIdx = (ringRead + 1) % RING_CAP
                if (ringTime[nextIdx] <= targetMs) { ringRead = nextIdx; ringCount-- } else break
            }
            val t0 = ringTime[ringRead]
            if (t0 > targetMs) {
                if (t0 - targetMs > 2500L) { ringRead = 0; ringWrite = 0; ringCount = 0 }
                return false
            }
            if (ringCount >= 2) {
                val nextIdx = (ringRead + 1) % RING_CAP
                val span = (ringTime[nextIdx] - t0).coerceAtLeast(1L)
                val frac = ((targetMs - t0).toFloat() / span.toFloat()).coerceIn(0f, 1f)
                val f0 = ring[ringRead]; val f1 = ring[nextIdx]
                for (i in 0 until nb) dstBars[i] = f0[i] + (f1[i] - f0[i]) * frac
                val w0 = waveRing[ringRead]; val w1 = waveRing[nextIdx]
                for (i in 0 until nw) dstWave[i] = w0[i] + (w1[i] - w0[i]) * frac
                return true
            }
            if (targetMs - t0 <= 180L) {
                System.arraycopy(ring[ringRead], 0, dstBars, 0, nb)
                System.arraycopy(waveRing[ringRead], 0, dstWave, 0, nw)
                return true
            }
            ringRead = (ringRead + 1) % RING_CAP
            ringCount--
            return false
        }
    }

    private fun computeSpectrum(fs: Double, playAtMs: Long) {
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
                    val wr = cosTab[k]; val wi = sinTab[k]
                    val i1 = i + j; val i2 = i1 + half
                    val tr = wr * re[i2] - wi * im[i2]
                    val ti = wr * im[i2] + wi * re[i2]
                    re[i2] = re[i1] - tr; im[i2] = im[i1] - ti
                    re[i1] += tr; im[i1] += ti
                    k += tabStep
                }
                i += size
            }
            size = size shl 1
        }
        val invNorm = 2.0 / FFT_SIZE
        val halfN = FFT_SIZE / 2
        for (k in 0 until halfN) mag[k] = sqrt(re[k] * re[k] + im[k] * im[k]) * invNorm

        ensureBarBins(fs)
        for (b in 0 until BARS) {
            val level = if (barIsInterp[b]) {
                val k0 = barK0[b]; val fr = barFrac[b]
                mag[k0] * (1.0 - fr) + mag[k0 + 1] * fr
            } else {
                val ks = barK0[b]; val ke = barK1[b]
                var sq = 0.0; var pk = 0.0
                for (k in ks..ke) { val m = mag[k]; sq += m * m; if (m > pk) pk = m }
                sqrt(sq / (ke - ks + 1)) * 0.65 + pk * 0.35
            }
            val db = 20.0 * log10(level.coerceAtLeast(1e-5))
            val lin = ((db + barTilt[b] + 64.0) / 62.0).coerceIn(0.0, 1.0)
            rawBars[b] = (lin.pow(1.32) * 0.94).toFloat()
        }
        for (b in 0 until BARS) {
            val p = rawBars[(b - 1).coerceAtLeast(0)]
            val c = rawBars[b]
            val nx = rawBars[(b + 1).coerceAtMost(BARS - 1)]
            smoothBars[b] = p * 0.18f + c * 0.64f + nx * 0.18f
        }
        val wStart = FFT_SIZE - 1024
        val wStep = 1024 / WAVE_POINTS
        for (w in 0 until WAVE_POINTS) {
            var acc = 0f
            val base = wStart + w * wStep
            for (k in 0 until wStep) acc += sampleBuf[base + k]
            rawWave[w] = (acc / wStep).coerceIn(-1.5f, 1.5f)
        }
        synchronized(ringLock) {
            System.arraycopy(smoothBars, 0, ring[ringWrite], 0, BARS)
            System.arraycopy(rawWave, 0, waveRing[ringWrite], 0, WAVE_POINTS)
            ringTime[ringWrite] = playAtMs
            ringWrite = (ringWrite + 1) % RING_CAP
            if (ringCount < RING_CAP) ringCount++ else ringRead = (ringRead + 1) % RING_CAP
        }
    }
}
