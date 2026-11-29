package com.aidj.app

import android.os.SystemClock
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.*

object AudioSpectrumBus {
    const val FFT_SIZE = 2048
    const val HOP_SIZE = 1024
    const val BARS = 48
    private const val RING_CAP = 96
    private const val RAW_CAP = 32768
    private const val RAW_MASK = (RAW_CAP - 1).toLong()

    private class Lane {
        @Volatile var sampleRate: Int = 48000
        @Volatile var pipelineLeadMs: Long = 220L

        val rawRing = FloatArray(RAW_CAP)
        val rawWrite = AtomicLong(0L)
        val rawRead = AtomicLong(0L)
        val chunkOriginSample = AtomicLong(0L)
        val chunkOriginPlayAtMs = AtomicLong(0L)
        val clearEpoch = AtomicInteger(0)

        var seenEpoch = 0
        var filled = 0
        var lastStamped = -1.0
        val sampleBuf = FloatArray(FFT_SIZE)

        val ringLock = Any()
        val ring = Array(RING_CAP) { FloatArray(BARS) }
        val ringTime = LongArray(RING_CAP)
        var ringRead = 0
        var ringWrite = 0
        var ringCount = 0

        fun clear() {
            clearEpoch.incrementAndGet()
            rawRead.set(rawWrite.get())
            synchronized(ringLock) { ringRead = 0; ringWrite = 0; ringCount = 0 }
        }

        fun beginInputChunk(sr: Int) {
            sampleRate = sr.coerceAtLeast(8000)
            val lead = pipelineLeadMs.coerceIn(0L, 1800L)
            chunkOriginSample.set(rawWrite.get())
            chunkOriginPlayAtMs.set(SystemClock.elapsedRealtime() + lead)
        }

        fun pushBlock(samples: FloatArray, count: Int) {
            if (count <= 0) return
            val n = min(count, samples.size)
            val w = rawWrite.get()
            val start = (w and RAW_MASK).toInt()
            val first = min(n, RAW_CAP - start)
            System.arraycopy(samples, 0, rawRing, start, first)
            if (first < n) System.arraycopy(samples, first, rawRing, 0, n - first)
            rawWrite.set(w + n)
        }

        fun sampleAt(targetMs: Long, dst: FloatArray): Boolean {
            val n = min(dst.size, BARS)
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
    }

    private val lanes = arrayOf(Lane(), Lane())
    private val observers = AtomicInteger(0)
    @Volatile var sampleRate: Int = 48000
    @Volatile var compGrDb: Float = 0f
    @Volatile var limGrDb: Float = 0f
    @Volatile var autoPreampCutDb: Float = 0f
    @Volatile var pipelineLeadMs: Long = 220L
    @Volatile var userDelayOffsetMs: Long = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private var workerJob: Job? = null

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
    private val tmpA = FloatArray(BARS)
    private val tmpB = FloatArray(BARS)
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
                barIsInterp[b] = true
                barK0[b] = k0
                barFrac[b] = bf - k0
            } else {
                val ks = ceil(bin0).toInt().coerceIn(1, maxBin)
                val ke = floor(bin1).toInt().coerceIn(ks, maxBin)
                barIsInterp[b] = false
                barK0[b] = ks
                barK1[b] = ke
            }
        }
    }

    fun isActive(): Boolean = observers.get() > 0

    @Synchronized
    fun registerObserver() {
        if (observers.incrementAndGet() == 1) startWorker()
    }

    @Synchronized
    fun unregisterObserver() {
        val left = observers.decrementAndGet().coerceAtLeast(0)
        if (left == 0) {
            observers.set(0)
            workerJob?.cancel()
            workerJob = null
            clear()
        }
    }

    fun clear() {
        lanes[0].clear()
        lanes[1].clear()
        compGrDb = 0f
        limGrDb = 0f
    }

    fun clearLane(lane: Int) {
        lanes[lane.coerceIn(0, 1)].clear()
    }

    fun setPipelineLeadMs(lane: Int, leadMs: Long) {
        val v = leadMs.coerceIn(0L, 1800L)
        lanes[lane.coerceIn(0, 1)].pipelineLeadMs = v
        pipelineLeadMs = v
    }

    fun beginInputChunk(sr: Int, lane: Int = 0) {
        if (observers.get() <= 0) return
        lanes[lane.coerceIn(0, 1)].beginInputChunk(sr)
    }

    fun pushBlock(samples: FloatArray, count: Int, lane: Int = 0) {
        if (observers.get() <= 0 || count <= 0) return
        lanes[lane.coerceIn(0, 1)].pushBlock(samples, count)
    }

    private fun drainLane(ln: Lane): Boolean {
        val ep = ln.clearEpoch.get()
        if (ep != ln.seenEpoch) {
            ln.seenEpoch = ep
            ln.filled = 0
            ln.lastStamped = -1.0
            ln.sampleBuf.fill(0f)
            ln.rawRead.set(ln.rawWrite.get())
        }
        val w = ln.rawWrite.get()
        var r = ln.rawRead.get()
        if (w - r > RAW_CAP - 1024L) {
            r = w - 4096L
            ln.filled = 0
            ln.lastStamped = -1.0
        }
        val avail = (w - r).toInt()
        if (avail <= 0) return false

        val sr = ln.sampleRate.coerceAtLeast(8000).toDouble()
        val hopMs = (HOP_SIZE * 1000.0) / sr
        val origS = ln.chunkOriginSample.get()
        val origMs = ln.chunkOriginPlayAtMs.get()
        var consumed = 0
        while (consumed < avail) {
            if (ln.clearEpoch.get() != ln.seenEpoch) break
            val need = FFT_SIZE - ln.filled
            val take = min(need, avail - consumed)
            val rIdx = ((r + consumed) and RAW_MASK).toInt()
            val first = min(take, RAW_CAP - rIdx)
            System.arraycopy(ln.rawRing, rIdx, ln.sampleBuf, ln.filled, first)
            if (first < take) System.arraycopy(ln.rawRing, 0, ln.sampleBuf, ln.filled + first, take - first)
            ln.filled += take
            consumed += take
            if (ln.filled >= FFT_SIZE) {
                val center = (r + consumed - (FFT_SIZE / 2) - origS).toDouble()
                val rawPlayAt = origMs.toDouble() + (center * 1000.0) / sr
                val stamped = if (ln.lastStamped < 0.0 || abs(rawPlayAt - (ln.lastStamped + hopMs)) > 95.0) {
                    rawPlayAt
                } else {
                    val expMs = ln.lastStamped + hopMs
                    expMs + (rawPlayAt - expMs) * 0.25
                }
                ln.lastStamped = stamped
                if (ln.clearEpoch.get() == ln.seenEpoch) computeSpectrum(ln, stamped.roundToLong())
                System.arraycopy(ln.sampleBuf, HOP_SIZE, ln.sampleBuf, 0, FFT_SIZE - HOP_SIZE)
                ln.filled = FFT_SIZE - HOP_SIZE
            }
        }
        if (ln.clearEpoch.get() == ln.seenEpoch) ln.rawRead.set(r + consumed)
        return true
    }

    private fun startWorker() {
        workerJob?.cancel()
        workerJob = workerScope.launch {
            for (ln in lanes) {
                ln.seenEpoch = ln.clearEpoch.get()
                ln.filled = 0
                ln.lastStamped = -1.0
            }
            while (isActive && observers.get() > 0) {
                val d0 = drainLane(lanes[0])
                val d1 = drainLane(lanes[1])
                if (!d0 && !d1) delay(12L)
            }
        }
    }

    fun sampleAt(nowMs: Long, dst: FloatArray): Boolean {
        val n = min(dst.size, BARS)
        val targetMs = nowMs - userDelayOffsetMs.coerceIn(-400L, 600L)
        val ok0 = lanes[0].sampleAt(targetMs, tmpA)
        val ok1 = lanes[1].sampleAt(targetMs, tmpB)
        return when {
            ok0 && ok1 -> {
                for (i in 0 until n) dst[i] = max(tmpA[i], tmpB[i])
                true
            }
            ok0 -> { System.arraycopy(tmpA, 0, dst, 0, n); true }
            ok1 -> { System.arraycopy(tmpB, 0, dst, 0, n); true }
            else -> false
        }
    }

    private fun computeSpectrum(ln: Lane, playAtMs: Long) {
        val sb = ln.sampleBuf
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            re[j] = sb[i] * hann[i]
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

        val fs = ln.sampleRate.coerceAtLeast(8000).toDouble()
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
        synchronized(ln.ringLock) {
            System.arraycopy(smoothBars, 0, ln.ring[ln.ringWrite], 0, BARS)
            ln.ringTime[ln.ringWrite] = playAtMs
            ln.ringWrite = (ln.ringWrite + 1) % RING_CAP
            if (ln.ringCount < RING_CAP) ln.ringCount++ else ln.ringRead = (ln.ringRead + 1) % RING_CAP
        }
    }
}
