package com.aidj.app

import android.os.SystemClock
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.Locale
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
    @Volatile private var lastRemotePushMs: Long = 0L
    private var cachedPcTrackId: Long = Long.MIN_VALUE
    private var cachedPcEnv: FloatArray = FloatArray(0)
    private var cachedPcEnergy: Float = 0.65f
    private val pcSmoothBars = FloatArray(BARS)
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
        compGrDb = 0f; limGrDb = 0f; clipPeakDb = 0f; lastRemotePushMs = 0L; pcSmoothBars.fill(0f)
    }

    fun clearLane(@Suppress("UNUSED_PARAMETER") lane: Int) = clear()

    fun pushRemoteBars(bars: FloatArray, wave: FloatArray? = null) {
        if (bars.isEmpty()) return
        val nowMs = SystemClock.elapsedRealtime()
        lastRemotePushMs = nowMs
        for (i in 0 until BARS) {
            val srcIdx = ((i.toFloat() / BARS) * bars.size).toInt().coerceIn(0, bars.lastIndex)
            rawBars[i] = bars[srcIdx].coerceIn(0f, 1f)
        }
        if (wave != null && wave.isNotEmpty()) {
            for (w in 0 until WAVE_POINTS) {
                val wi = ((w.toFloat() / WAVE_POINTS) * wave.size).toInt().coerceIn(0, wave.lastIndex)
                rawWave[w] = wave[wi].coerceIn(-1.5f, 1.5f)
            }
        } else {
            val ph = (nowMs % 60000L) * 0.012
            val low = (rawBars[1] + rawBars[3] + rawBars[6]) / 3f
            val mid = (rawBars[14] + rawBars[20] + rawBars[26]) / 3f
            for (w in 0 until WAVE_POINTS) {
                val u = w.toDouble() / WAVE_POINTS
                val v = sin(u * 2.0 * PI * 2.0 + ph) * (0.20 + low * 0.65) +
                    sin(u * 2.0 * PI * 6.0 - ph * 1.4) * (0.10 + mid * 0.35)
                rawWave[w] = v.toFloat().coerceIn(-1.2f, 1.2f)
            }
        }
        synchronized(ringLock) {
            System.arraycopy(rawBars, 0, ring[ringWrite], 0, BARS)
            System.arraycopy(rawWave, 0, waveRing[ringWrite], 0, WAVE_POINTS)
            ringTime[ringWrite] = nowMs
            ringWrite = (ringWrite + 1) % RING_CAP
            if (ringCount < RING_CAP) ringCount++ else ringRead = (ringRead + 1) % RING_CAP
        }
    }

    private fun decodeWaveformEnv(raw: String): FloatArray {
        if (raw.isBlank()) return FloatArray(0)
        if (',' in raw) {
            val nums = raw.split(',').mapNotNull { it.trim().toFloatOrNull() }
            if (nums.isEmpty()) return FloatArray(0)
            val mx = nums.maxOrNull()?.coerceAtLeast(1e-4f) ?: 1f
            val scale = if (mx > 1.05f) mx else 1f
            return FloatArray(nums.size) { i -> (nums[i] / scale).coerceIn(0.05f, 1f) }
        }
        val arr = FloatArray(raw.length)
        var mn = Float.MAX_VALUE
        var mx = -Float.MAX_VALUE
        for (i in raw.indices) {
            val v = raw[i].code.toFloat()
            arr[i] = v
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        val span = (mx - mn).coerceAtLeast(1f)
        for (i in arr.indices) arr[i] = ((arr[i] - mn) / span).coerceIn(0.06f, 1f)
        return arr
    }

    private fun synthesizePcFrame(pc: PcRemoteState, nowElapsedMs: Long) {
        if (pc.trackId != cachedPcTrackId) {
            cachedPcTrackId = pc.trackId
            val all = DjEngine.state.value.allTracks
            val matched = all.firstOrNull { pc.fileName.isNotBlank() && it.fileName.equals(pc.fileName, true) }
                ?: all.firstOrNull {
                    pc.matchKey.isNotBlank() &&
                        "${it.artist.trim().lowercase(Locale.ROOT)}::${it.title.trim().lowercase(Locale.ROOT)}" == pc.matchKey
                }
            cachedPcEnv = matched?.waveform?.let { decodeWaveformEnv(it) } ?: FloatArray(0)
            cachedPcEnergy = (matched?.energy ?: 0.65f).coerceIn(0.28f, 0.96f)
        }

        val elapsed = if (pc.syncedAtMs > 0L) (System.currentTimeMillis() - pc.syncedAtMs).coerceIn(0L, 4000L) else 0L
        val posMs = (pc.posMs + elapsed).coerceAtLeast(0L)
        val tSec = posMs / 1000.0

        val env = if (cachedPcEnv.size >= 4 && pc.durMs > 1000L) {
            val f = (posMs.toDouble() / pc.durMs.toDouble()).coerceIn(0.0, 0.999) * (cachedPcEnv.size - 1)
            val i0 = f.toInt().coerceIn(0, cachedPcEnv.lastIndex)
            val i1 = (i0 + 1).coerceAtMost(cachedPcEnv.lastIndex)
            val fr = (f - i0).toFloat()
            (cachedPcEnv[i0] + (cachedPcEnv[i1] - cachedPcEnv[i0]) * fr).coerceIn(0.14f, 1f)
        } else {
            (0.55 + 0.25 * sin(tSec * 0.72) + 0.14 * sin(tSec * 1.93 + 1.1)).toFloat().coerceIn(0.22f, 0.95f)
        }

        val bpm = if (pc.bpm in 55f..215f) pc.bpm.toDouble() else 124.0
        val beatPos = tSec * (bpm / 60.0)
        val beatFrac = beatPos - floor(beatPos)
        val kick = exp(-beatFrac * 6.2).toFloat()
        val halfFrac = (beatPos * 0.5 + 0.5).let { it - floor(it) }
        val snare = exp(-halfFrac * 8.5).toFloat()
        val hatFrac = (beatPos * 2.0).let { it - floor(it) }
        val hat = exp(-hatFrac * 10.0).toFloat()
        val drive = (0.34f + env * 0.72f) * (0.72f + cachedPcEnergy * 0.34f)

        for (b in 0 until BARS) {
            val u = b.toFloat() / (BARS - 1)
            val bassWeight = exp(-((u - 0.08f) / 0.13f).pow(2))
            val lowMidWeight = exp(-((u - 0.28f) / 0.19f).pow(2))
            val highMidWeight = exp(-((u - 0.56f) / 0.22f).pow(2))
            val airWeight = exp(-((u - 0.84f) / 0.20f).pow(2))

            val ripple = 0.5f + 0.5f * sin(tSec * (3.1 + b * 0.23) + b * 0.78).toFloat()
            val detail = 0.5f + 0.5f * cos(tSec * (5.4 + b * 0.17) - b * 1.13).toFloat()

            val target = (
                bassWeight * (0.28f + kick * 0.68f) +
                lowMidWeight * (0.22f + kick * 0.24f + snare * 0.44f + ripple * 0.24f) +
                highMidWeight * (0.16f + snare * 0.36f + ripple * 0.34f + detail * 0.16f) +
                airWeight * (0.10f + hat * 0.42f + detail * 0.30f)
            ) * drive

            val clamped = target.coerceIn(0f, 0.96f)
            val cur = pcSmoothBars[b]
            pcSmoothBars[b] = cur + (clamped - cur) * (if (clamped > cur) 0.58f else 0.26f)
            rawBars[b] = pcSmoothBars[b]
        }

        for (b in 0 until BARS) {
            val p = rawBars[(b - 1).coerceAtLeast(0)]
            val c = rawBars[b]
            val nx = rawBars[(b + 1).coerceAtMost(BARS - 1)]
            smoothBars[b] = p * 0.18f + c * 0.64f + nx * 0.18f
        }

        for (w in 0 until WAVE_POINTS) {
            val x = w.toDouble() / WAVE_POINTS
            val s1 = sin(x * 2.0 * PI * 2.0 + tSec * 14.0) * (0.26 + kick * 0.52)
            val s2 = sin(x * 2.0 * PI * 5.0 - tSec * 23.0) * (0.12 + snare * 0.30)
            val s3 = cos(x * 2.0 * PI * 11.0 + tSec * 37.0) * (0.06 + hat * 0.18)
            rawWave[w] = ((s1 + s2 + s3) * drive).toFloat().coerceIn(-1.35f, 1.35f)
        }

        synchronized(ringLock) {
            System.arraycopy(smoothBars, 0, ring[ringWrite], 0, BARS)
            System.arraycopy(rawWave, 0, waveRing[ringWrite], 0, WAVE_POINTS)
            ringTime[ringWrite] = nowElapsedMs
            ringWrite = (ringWrite + 1) % RING_CAP
            if (ringCount < RING_CAP) ringCount++ else ringRead = (ringRead + 1) % RING_CAP
        }
    }

    private fun startWorker() {
        workerJob?.cancel()
        workerJob = workerScope.launch {
            filled = 0
            lastStamped = -1.0
            sampleBuf.fill(0f)
            pcSmoothBars.fill(0f)
            var metaTick = 0
            var cachedHwLeadMs = 45.0
            while (isActive && observers.get() > 0) {
                if (PlaybackRouter.isPcRemote()) {
                    val pc = PhoneConnectManager.state.value.pcState
                    if (pc.isPlaying) {
                        val nowEl = SystemClock.elapsedRealtime()
                        if (!PhoneConnectManager.pcSupportsStream && !PhoneConnectManager.isStreamActive && nowEl - lastRemotePushMs > 350L) {
                            synthesizePcFrame(pc, nowEl)
                        }
                        delay(22L)
                    } else {
                        pcSmoothBars.fill(0f)
                        delay(120L)
                    }
                    continue
                }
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
        val targetMs = if (PlaybackRouter.isPcRemote()) nowMs else nowMs - userDelayOffsetMs.coerceIn(-400L, 600L)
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
        val targetMs = if (PlaybackRouter.isPcRemote()) nowMs else nowMs - userDelayOffsetMs.coerceIn(-400L, 600L)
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
