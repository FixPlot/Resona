package com.aidj.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*

@Immutable
data class AnalyzerUiState(
    val isRunning: Boolean = false,
    val isBatch: Boolean = false,
    val currentTitle: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val tracksPerSec: Float = 0f,
    val failedCount: Int = 0
)

private class FloatBuf(initialCap: Int = 256) {
    var data = FloatArray(initialCap.coerceAtLeast(16))
    var size = 0
    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }
}

private class DoubleBuf(initialCap: Int = 256) {
    var data = DoubleArray(initialCap.coerceAtLeast(16))
    var size = 0
    fun add(v: Double) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }
}

object TrackAnalyzer {
    private val _state = MutableStateFlow(AnalyzerUiState())
    val state = _state.asStateFlow()

    private val workerCount = when (Runtime.getRuntime().availableProcessors()) {
        in 0..4 -> 1
        in 5..6 -> 2
        else -> 3
    }
    private val executor = Executors.newFixedThreadPool(workerCount) { r ->
        Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            r.run()
        }, "aidj-analyzer").apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val failedIds = ConcurrentHashMap.newKeySet<Long>()
    private val enqueuedIds = ConcurrentHashMap.newKeySet<Long>()
    private val priorityQueue = ConcurrentLinkedDeque<Track>()
    private val normalQueue = ConcurrentLinkedDeque<Track>()
    private val flushLock = Any()

    private var batchJob: Job? = null
    private var upcomingJob: Job? = null
    @Volatile private var userStoppedThisSession = false
    private val doneCount = AtomicInteger(0)
    private val totalCount = AtomicInteger(0)

    private const val WAVE_BARS = 240
    internal const val WAVE_VER = 2
    internal const val STRUCT_VER = 1
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val HOP_SAMPLES = 512
    private const val KEY_WIN = 1024
    private const val KEY_DECIM = 4
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L

    private val hannWin = FloatArray(KEY_WIN) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (KEY_WIN - 1)))).toFloat()
    }
    private val pitchFreqs = DoubleArray(36) { i ->
        440.0 * 2.0.pow(((48 + i) - 69) / 12.0)
    }
    private val majorProfile = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val minorProfile = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    private val majorCamelot = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val minorCamelot = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")

    fun isFailed(trackId: Long): Boolean = trackId in failedIds

    fun needsAnalysis(t: Track): Boolean =
        !t.isRadio && !t.isRemoteJam && (t.bpm <= 0f || t.waveform.length < 16 || t.beatMs < 0L || t.peak <= 0f || t.wfVer < WAVE_VER || t.structVer < STRUCT_VER) && t.id !in failedIds

    fun analyzeUpcoming(ctx: Context, candidates: List<Track>) {
        val todo = candidates.filter { needsAnalysis(it) }.distinctBy { it.id }
        if (todo.isEmpty()) return

        if (batchJob?.isActive == true) {
            for (t in todo.asReversed()) {
                priorityQueue.addFirst(t)
                if (enqueuedIds.add(t.id)) totalCount.incrementAndGet()
            }
            return
        }

        val app = ctx.applicationContext
        upcomingJob?.cancel()
        upcomingJob = scope.launch {
            val saved = LinkedHashMap<String, JSONObject>()
            try {
                for (t in todo) {
                    ensureActive()
                    _state.value = AnalyzerUiState(isRunning = true, isBatch = false, currentTitle = t.title, done = 0, total = todo.size)
                    val meta = analyzeWithRetry(app, t)
                    if (meta != null) {
                        val k = TrackRepository.indexKey(t)
                        saved[k] = meta
                        DjEngine.applyAnalyzedTrack(k, meta)
                    } else {
                        failedIds.add(t.id)
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    if (saved.isNotEmpty()) TrackRepository.mergeIndexEntries(app, saved)
                    if (batchJob?.isActive != true) _state.value = AnalyzerUiState(failedCount = failedIds.size)
                }
            }
        }
    }

    fun enqueueNewTracks(ctx: Context, newTracks: List<Track>) {
        val todo = newTracks.filter { needsAnalysis(it) }
        if (todo.isEmpty()) return
        if (batchJob?.isActive == true) {
            for (t in todo) {
                if (enqueuedIds.add(t.id)) {
                    normalQueue.addLast(t)
                    totalCount.incrementAndGet()
                }
            }
        } else if (!userStoppedThisSession) {
            startBatchAnalysis(ctx, todo, priorityTracks = emptyList(), isAuto = true)
        }
    }

    fun startBatchAnalysis(
        ctx: Context,
        allTracks: List<Track>,
        priorityTracks: List<Track> = emptyList(),
        isAuto: Boolean = false
    ) {
        if (isAuto && userStoppedThisSession) return
        if (batchJob?.isActive == true) {
            for (t in priorityTracks.asReversed()) {
                if (needsAnalysis(t)) {
                    priorityQueue.addFirst(t)
                    if (enqueuedIds.add(t.id)) totalCount.incrementAndGet()
                }
            }
            for (t in allTracks) {
                if (needsAnalysis(t) && enqueuedIds.add(t.id)) {
                    normalQueue.addLast(t)
                    totalCount.incrementAndGet()
                }
            }
            return
        }

        if (!isAuto) {
            userStoppedThisSession = false
            failedIds.clear()
        }
        upcomingJob?.cancel()

        val prioTodo = priorityTracks.filter { needsAnalysis(it) }.distinctBy { it.id }
        val prioIds = prioTodo.mapTo(HashSet()) { it.id }
        val restTodo = allTracks.filter { it.id !in prioIds && needsAnalysis(it) }.distinctBy { it.id }
        val total = prioTodo.size + restTodo.size
        if (total == 0) return

        priorityQueue.clear()
        normalQueue.clear()
        enqueuedIds.clear()
        for (t in prioTodo) { priorityQueue.addLast(t); enqueuedIds.add(t.id) }
        for (t in restTodo) { normalQueue.addLast(t); enqueuedIds.add(t.id) }
        doneCount.set(0)
        totalCount.set(total)

        val app = ctx.applicationContext
        val startedMs = System.currentTimeMillis()
        val diskBuf = LinkedHashMap<String, JSONObject>()
        val uiBuf = LinkedHashMap<String, JSONObject>()
        var lastDiskFlushMs = startedMs
        var lastUiFlushMs = startedMs
        val claimedIds = ConcurrentHashMap.newKeySet<Long>()

        batchJob = scope.launch {
            _state.value = AnalyzerUiState(
                isRunning = true, isBatch = true,
                currentTitle = prioTodo.firstOrNull()?.title ?: restTodo.firstOrNull()?.title.orEmpty(),
                done = 0, total = total, tracksPerSec = 0f
            )
            try {
                val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                val activeWorkers = if (am?.isLowRamDevice == true) 1 else workerCount
                coroutineScope {
                    repeat(activeWorkers) {
                        launch {
                            while (isActive) {
                                var isPriority = false
                                var next: Track? = null
                                while (true) {
                                    val p = priorityQueue.pollFirst()
                                    if (p != null) {
                                        if (claimedIds.add(p.id)) { next = p; isPriority = true; break }
                                        continue
                                    }
                                    val n = normalQueue.pollFirst() ?: break
                                    if (claimedIds.add(n.id)) { next = n; isPriority = false; break }
                                }
                                val t = next ?: break
                                if (!isPriority) {
                                    val djSt = DjEngine.state.value
                                    if (djSt.isMixing) delay(400L)
                                    else if (djSt.isPlaying) delay(80L)
                                }
                                val meta = analyzeWithRetry(app, t)
                                val d = doneCount.incrementAndGet()
                                val tot = totalCount.get().coerceAtLeast(d)
                                val elapsedSec = ((System.currentTimeMillis() - startedMs) / 1000f).coerceAtLeast(0.4f)
                                val speed = if (d >= 2) d / elapsedSec else 0f

                                var flushDiskSnap: Map<String, JSONObject>? = null
                                var flushUiSnap: Map<String, JSONObject>? = null
                                synchronized(flushLock) {
                                    val now = System.currentTimeMillis()
                                    if (meta != null) {
                                        val k = TrackRepository.indexKey(t)
                                        diskBuf[k] = meta
                                        uiBuf[k] = meta
                                    } else {
                                        failedIds.add(t.id)
                                    }
                                    if (isPriority || uiBuf.size >= 10 || now - lastUiFlushMs >= 1500L) {
                                        if (uiBuf.isNotEmpty()) {
                                            flushUiSnap = LinkedHashMap(uiBuf)
                                            uiBuf.clear()
                                            lastUiFlushMs = now
                                        }
                                    }
                                    if (diskBuf.size >= 40 || now - lastDiskFlushMs >= 12_000L) {
                                        if (diskBuf.isNotEmpty()) {
                                            flushDiskSnap = LinkedHashMap(diskBuf)
                                            diskBuf.clear()
                                            lastDiskFlushMs = now
                                        }
                                    }
                                }
                                flushUiSnap?.let { DjEngine.applyAnalyzedTracks(it) }
                                flushDiskSnap?.let { TrackRepository.mergeIndexEntries(app, it) }

                                _state.value = AnalyzerUiState(
                                    isRunning = true, isBatch = true,
                                    currentTitle = t.title, done = d, total = tot, tracksPerSec = speed, failedCount = failedIds.size
                                )
                            }
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    var remDisk: Map<String, JSONObject>? = null
                    var remUi: Map<String, JSONObject>? = null
                    synchronized(flushLock) {
                        if (uiBuf.isNotEmpty()) { remUi = LinkedHashMap(uiBuf); uiBuf.clear() }
                        if (diskBuf.isNotEmpty()) { remDisk = LinkedHashMap(diskBuf); diskBuf.clear() }
                    }
                    remUi?.let { DjEngine.applyAnalyzedTracks(it) }
                    remDisk?.let { TrackRepository.mergeIndexEntries(app, it) }
                    _state.value = AnalyzerUiState(failedCount = failedIds.size)
                    DjEngine.onBatchAnalysisFinished()
                }
            }
        }
    }

    fun stopBatch(userInitiated: Boolean = true) {
        if (userInitiated) userStoppedThisSession = true
        batchJob?.cancel()
        batchJob = null
    }

    suspend fun analyzeSingle(ctx: Context, track: Track): JSONObject? =
        withContext(dispatcher) { analyzeWithRetry(ctx.applicationContext, track) }

    private suspend fun analyzeWithRetry(ctx: Context, track: Track): JSONObject? {
        val first = try {
            analyzeTrack(ctx, track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (first != null) return first
        delay(120L)
        return try {
            analyzeTrack(ctx, track)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun analyzeTrack(ctx: Context, track: Track): JSONObject? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (track.uri.scheme == "file" && !track.uri.path.isNullOrBlank()) extractor.setDataSource(track.uri.path!!)
            else extractor.setDataSource(ctx, track.uri, null)
            var audioIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioIdx = i; fmt = f; break
                }
            }
            if (audioIdx < 0 || fmt == null) return null
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(audioIdx)

            var sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000) else 44100
            var channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1) else 2
            var pcmEnc = AudioFormat.ENCODING_PCM_16BIT
            val durUs = (if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else track.durationMs * 1000L)
                .coerceAtLeast(track.durationMs * 1000L)
                .coerceAtLeast(15_000_000L)
            val effectiveDurUs = minOf(durUs, MAX_DECODE_US)

            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            val wfWindows = FloatBuf((effectiveDurUs / 50_000L).toInt().coerceIn(320, 12400))
            val env100ms = FloatBuf((effectiveDurUs / 100_000L).toInt().coerceIn(160, 6200))
            val hopFullE = FloatBuf(8192)
            val hopLowE = FloatBuf(8192)
            val lufsBlocks = DoubleBuf(2048)
            val chroma = DoubleArray(12)

            var wfSqSum = 0.0; var wfPeakMax = 0f; var wfCount = 0
            var wfWindowSamples = (sampleRate / 20).coerceAtLeast(400)
            var samplesPer100ms = (sampleRate / 10).coerceAtLeast(800)
            var envSqSum = 0.0; var envCount = 0
            var hopSqFull = 0.0; var hopSqLow = 0.0; var hopCount = 0
            var lpState = 0.0
            var lpAlpha = 1.0 - exp(-2.0 * PI * 180.0 / sampleRate)

            val keyBuf = FloatArray(KEY_WIN)
            var keyFill = 0; var decimAcc = 0f; var decimCnt = 0
            var keyWindows = 0; var keyCooldown = 0
            var keyStartSample = ((effectiveDurUs * 0.16 / 1_000_000.0) * sampleRate).toLong()
            var keyEndSample = ((effectiveDurUs * 0.84 / 1_000_000.0) * sampleRate).toLong()
            var totalMonoSamples = 0L

            var lufsSqSum = 0.0; var maxPeak = 0f
            val tp1 = FloatArray(2); val tp2 = FloatArray(2); val tp3 = FloatArray(2)
            var kB0 = 1.0; var kB1 = 0.0; var kB2 = 0.0; var kA1 = 0.0; var kA2 = 0.0; var kHpR = 0.994
            val kZ1 = DoubleArray(2); val kZ2 = DoubleArray(2); val kHpX = DoubleArray(2); val kHpY = DoubleArray(2)
            fun updateKw(fs: Double) {
                val a = 10.0.pow(4.0 / 40.0); val w0 = 2.0 * PI * 1681.0 / fs
                val cs = cos(w0); val sn = sin(w0); val al = sn / (2.0 * 0.7071); val t = 2.0 * sqrt(a) * al
                val a0 = (a + 1.0) - (a - 1.0) * cs + t
                kB0 = (a * ((a + 1.0) + (a - 1.0) * cs + t)) / a0; kB1 = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cs)) / a0
                kB2 = (a * ((a + 1.0) + (a - 1.0) * cs - t)) / a0; kA1 = (2.0 * ((a - 1.0) - (a + 1.0) * cs)) / a0
                kA2 = ((a + 1.0) - (a - 1.0) * cs - t) / a0; kHpR = exp(-2.0 * PI * 38.0 / fs)
            }
            updateKw(sampleRate.toDouble())

            var shortScratch = ShortArray(0)
            var floatScratch = FloatArray(0)
            var byteScratch = ByteArray(0)
            val bufInfo = MediaCodec.BufferInfo()
            var inputDone = false; var outputDone = false; var timedOut = false
            val startedAt = System.currentTimeMillis()
            val inv32768 = 1f / 32768f

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startedAt > 35_000L) { timedOut = true; break }

                var fed = 0
                while (!inputDone && fed < 4) {
                    val inIdx = dec.dequeueInputBuffer(0L)
                    if (inIdx < 0) break
                    val inBuf = dec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        val sz = extractor.readSampleData(inBuf, 0)
                        val pts = extractor.sampleTime
                        if (sz < 0 || pts > MAX_DECODE_US) {
                            dec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIdx, 0, sz, pts.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                    fed++
                }

                var drained = 0
                while (!outputDone) {
                    val outIdx = dec.dequeueOutputBuffer(bufInfo, if (drained == 0) 2_000L else 0L)
                    when {
                        outIdx >= 0 -> {
                            drained++
                            val outBuf = dec.getOutputBuffer(outIdx)
                            if (outBuf != null && bufInfo.size > 0 && bufInfo.offset + bufInfo.size <= outBuf.capacity()) {
                                outBuf.position(bufInfo.offset)
                                outBuf.limit(bufInfo.offset + bufInfo.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                val bytesPerSample = when (pcmEnc) {
                                    AudioFormat.ENCODING_PCM_FLOAT, PCM_32_INT -> 4
                                    PCM_24_PACKED -> 3
                                    else -> 2
                                }
                                val frameCount = bufInfo.size / (bytesPerSample * channels)
                                val totalSamples = frameCount * channels

                                if (totalSamples > 0) {
                                    if (pcmEnc == AudioFormat.ENCODING_PCM_16BIT && channels == 2) {
                                        if (shortScratch.size < totalSamples) shortScratch = ShortArray(totalSamples)
                                        outBuf.asShortBuffer().get(shortScratch, 0, totalSamples)
                                        var z1L = kZ1[0]; var z2L = kZ2[0]; var z1R = kZ1[1]; var z2R = kZ2[1]
                                        var hxL = kHpX[0]; var hyL = kHpY[0]; var hxR = kHpX[1]; var hyR = kHpY[1]
                                        var t1L = tp1[0]; var t2L = tp2[0]; var t3L = tp3[0]
                                        var t1R = tp1[1]; var t2R = tp2[1]; var t3R = tp3[1]
                                        val kb0 = kB0; val kb1 = kB1; val kb2 = kB2; val ka1 = kA1; val ka2 = kA2; val khp = kHpR
                                        val lpa = lpAlpha; val wfWinN = wfWindowSamples; val envWinN = samplesPer100ms
                                        val kStart = keyStartSample; val kEnd = keyEndSample
                                        val srD = sampleRate.toDouble(); val srKeyCool = (sampleRate * 0.9).toInt()
                                        val ss = shortScratch

                                        var f = 0
                                        while (f < frameCount) {
                                            val base = f shl 1
                                            val sL = ss[base] * inv32768
                                            val sR = ss[base + 1] * inv32768
                                            val aL = abs(sL); if (aL > maxPeak) maxPeak = aL
                                            val aR = abs(sR); if (aR > maxPeak) maxPeak = aR
                                            val tpGuard = maxPeak * 0.78f
                                            if (aL > tpGuard || abs(t1L) > tpGuard || abs(t2L) > tpGuard) {
                                                val midL = abs(0.5625f * (t1L + t2L) - 0.0625f * (sL + t3L))
                                                if (midL > maxPeak) maxPeak = midL
                                            }
                                            t3L = t2L; t2L = t1L; t1L = sL
                                            if (aR > tpGuard || abs(t1R) > tpGuard || abs(t2R) > tpGuard) {
                                                val midR = abs(0.5625f * (t1R + t2R) - 0.0625f * (sR + t3R))
                                                if (midR > maxPeak) maxPeak = midR
                                            }
                                            t3R = t2R; t2R = t1R; t1R = sR

                                            val xL = sL.toDouble()
                                            val y1L = kb0 * xL + z1L; z1L = kb1 * xL - ka1 * y1L + z2L; z2L = kb2 * xL - ka2 * y1L
                                            val hpL = y1L - hxL + khp * hyL; hxL = y1L; hyL = hpL
                                            val xR = sR.toDouble()
                                            val y1R = kb0 * xR + z1R; z1R = kb1 * xR - ka1 * y1R + z2R; z2R = kb2 * xR - ka2 * y1R
                                            val hpR = y1R - hxR + khp * hyR; hxR = y1R; hyR = hpR
                                            lufsSqSum += hpL * hpL + hpR * hpR

                                            val mono = (sL + sR) * 0.5f
                                            val sq = (mono * mono).toDouble()
                                            val am = abs(mono)
                                            wfSqSum += sq; if (am > wfPeakMax) wfPeakMax = am
                                            if (++wfCount >= wfWinN) {
                                                wfWindows.add(0.82f * sqrt(wfSqSum / wfCount).toFloat() + 0.18f * wfPeakMax)
                                                wfSqSum = 0.0; wfPeakMax = 0f; wfCount = 0
                                            }
                                            envSqSum += sq
                                            if (++envCount >= envWinN) {
                                                env100ms.add(sqrt(envSqSum / envCount).toFloat())
                                                val blkP = lufsSqSum / envCount
                                                if (blkP > 1e-7) lufsBlocks.add(blkP)
                                                envSqSum = 0.0; lufsSqSum = 0.0; envCount = 0
                                            }
                                            lpState += lpa * (mono - lpState)
                                            hopSqFull += sq; hopSqLow += lpState * lpState
                                            if (++hopCount >= HOP_SAMPLES) {
                                                hopFullE.add((hopSqFull / HOP_SAMPLES).toFloat())
                                                hopLowE.add((hopSqLow / HOP_SAMPLES).toFloat())
                                                hopSqFull = 0.0; hopSqLow = 0.0; hopCount = 0
                                            }
                                            if (keyWindows < 24 && totalMonoSamples in kStart..kEnd) {
                                                if (keyCooldown > 0) keyCooldown--
                                                else {
                                                    decimAcc += mono
                                                    if (++decimCnt >= KEY_DECIM) {
                                                        keyBuf[keyFill] = (decimAcc * (1f / KEY_DECIM)) * hannWin[keyFill]
                                                        keyFill++; decimAcc = 0f; decimCnt = 0
                                                        if (keyFill >= KEY_WIN) {
                                                            accumulateChroma(keyBuf, srD / KEY_DECIM, chroma)
                                                            keyFill = 0; keyWindows++; keyCooldown = srKeyCool
                                                        }
                                                    }
                                                }
                                            }
                                            totalMonoSamples++; f++
                                        }
                                        kZ1[0] = z1L; kZ2[0] = z2L; kZ1[1] = z1R; kZ2[1] = z2R
                                        kHpX[0] = hxL; kHpY[0] = hyL; kHpX[1] = hxR; kHpY[1] = hyR
                                        tp1[0] = t1L; tp2[0] = t2L; tp3[0] = t3L
                                        tp1[1] = t1R; tp2[1] = t2R; tp3[1] = t3R
                                    } else {
                                        when (pcmEnc) {
                                            AudioFormat.ENCODING_PCM_FLOAT -> {
                                                if (floatScratch.size < totalSamples) floatScratch = FloatArray(totalSamples)
                                                outBuf.asFloatBuffer().get(floatScratch, 0, totalSamples)
                                            }
                                            PCM_24_PACKED -> {
                                                val needBytes = totalSamples * 3
                                                if (byteScratch.size < needBytes) byteScratch = ByteArray(needBytes)
                                                outBuf.get(byteScratch, 0, needBytes)
                                            }
                                            PCM_32_INT -> {
                                                val needBytes = totalSamples * 4
                                                if (byteScratch.size < needBytes) byteScratch = ByteArray(needBytes)
                                                outBuf.get(byteScratch, 0, needBytes)
                                            }
                                            else -> {
                                                if (shortScratch.size < totalSamples) shortScratch = ShortArray(totalSamples)
                                                outBuf.asShortBuffer().get(shortScratch, 0, totalSamples)
                                            }
                                        }

                                        val invCh = 1f / channels
                                        for (f in 0 until frameCount) {
                                            var mono = 0f; var kwPow = 0.0
                                            val base = f * channels
                                            for (c in 0 until channels) {
                                                val sIdx = base + c
                                                val smp = when (pcmEnc) {
                                                    AudioFormat.ENCODING_PCM_FLOAT -> floatScratch[sIdx]
                                                    PCM_24_PACKED -> {
                                                        val bi = sIdx * 3
                                                        val v = (byteScratch[bi].toInt() and 0xFF) or
                                                            ((byteScratch[bi + 1].toInt() and 0xFF) shl 8) or
                                                            (byteScratch[bi + 2].toInt() shl 16)
                                                        v / 8388608f
                                                    }
                                                    PCM_32_INT -> {
                                                        val bi = sIdx * 4
                                                        val v = (byteScratch[bi].toInt() and 0xFF) or
                                                            ((byteScratch[bi + 1].toInt() and 0xFF) shl 8) or
                                                            ((byteScratch[bi + 2].toInt() and 0xFF) shl 16) or
                                                            (byteScratch[bi + 3].toInt() shl 24)
                                                        (v / 2147483648.0).toFloat()
                                                    }
                                                    else -> shortScratch[sIdx] * inv32768
                                                }
                                                val aS = abs(smp); if (aS > maxPeak) maxPeak = aS
                                                mono += smp
                                                if (c < 2) {
                                                    val tpGuard = maxPeak * 0.78f
                                                    if (aS > tpGuard || abs(tp1[c]) > tpGuard || abs(tp2[c]) > tpGuard) {
                                                        val midTp = abs(0.5625f * (tp1[c] + tp2[c]) - 0.0625f * (smp + tp3[c]))
                                                        if (midTp > maxPeak) maxPeak = midTp
                                                    }
                                                    tp3[c] = tp2[c]; tp2[c] = tp1[c]; tp1[c] = smp
                                                    val xd = smp.toDouble()
                                                    val y1 = kB0 * xd + kZ1[c]; kZ1[c] = kB1 * xd - kA1 * y1 + kZ2[c]; kZ2[c] = kB2 * xd - kA2 * y1
                                                    val hp = y1 - kHpX[c] + kHpR * kHpY[c]; kHpX[c] = y1; kHpY[c] = hp
                                                    kwPow += hp * hp
                                                }
                                            }
                                            mono *= invCh; lufsSqSum += if (channels == 1) kwPow * 2.0 else kwPow

                                            val sq = (mono * mono).toDouble(); val am = abs(mono)
                                            wfSqSum += sq; if (am > wfPeakMax) wfPeakMax = am
                                            if (++wfCount >= wfWindowSamples) {
                                                wfWindows.add(0.82f * sqrt(wfSqSum / wfCount).toFloat() + 0.18f * wfPeakMax)
                                                wfSqSum = 0.0; wfPeakMax = 0f; wfCount = 0
                                            }
                                            envSqSum += sq
                                            if (++envCount >= samplesPer100ms) {
                                                env100ms.add(sqrt(envSqSum / envCount).toFloat())
                                                val blkP = lufsSqSum / envCount
                                                if (blkP > 1e-7) lufsBlocks.add(blkP)
                                                envSqSum = 0.0; lufsSqSum = 0.0; envCount = 0
                                            }
                                            lpState += lpAlpha * (mono - lpState)
                                            hopSqFull += sq; hopSqLow += lpState * lpState
                                            if (++hopCount >= HOP_SAMPLES) {
                                                hopFullE.add((hopSqFull / HOP_SAMPLES).toFloat())
                                                hopLowE.add((hopSqLow / HOP_SAMPLES).toFloat())
                                                hopSqFull = 0.0; hopSqLow = 0.0; hopCount = 0
                                            }
                                            if (keyWindows < 24 && totalMonoSamples in keyStartSample..keyEndSample) {
                                                if (keyCooldown > 0) keyCooldown--
                                                else {
                                                    decimAcc += mono
                                                    if (++decimCnt >= KEY_DECIM) {
                                                        keyBuf[keyFill] = (decimAcc / KEY_DECIM) * hannWin[keyFill]
                                                        keyFill++; decimAcc = 0f; decimCnt = 0
                                                        if (keyFill >= KEY_WIN) {
                                                            accumulateChroma(keyBuf, sampleRate.toDouble() / KEY_DECIM, chroma)
                                                            keyFill = 0; keyWindows++; keyCooldown = (sampleRate * 0.9).toInt()
                                                        }
                                                    }
                                                }
                                            }
                                            totalMonoSamples++
                                        }
                                    }
                                }
                            }
                            val eos = (bufInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            dec.releaseOutputBuffer(outIdx, false)
                            if (eos) outputDone = true
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = dec.outputFormat
                            if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                                wfWindowSamples = (sampleRate / 20).coerceAtLeast(400)
                                samplesPer100ms = (sampleRate / 10).coerceAtLeast(800)
                                keyStartSample = ((effectiveDurUs * 0.16 / 1_000_000.0) * sampleRate).toLong()
                                keyEndSample = ((effectiveDurUs * 0.84 / 1_000_000.0) * sampleRate).toLong()
                                lpAlpha = 1.0 - exp(-2.0 * PI * 180.0 / sampleRate); updateKw(sampleRate.toDouble())
                            }
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                pcmEnc = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        else -> break
                    }
                }
            }

            if (timedOut || totalMonoSamples < sampleRate * 5L) return null
            if (wfCount > 0) wfWindows.add(0.82f * sqrt(wfSqSum / wfCount).toFloat() + 0.18f * wfPeakMax)

            val decodedWfSec = (totalMonoSamples.toDouble() / sampleRate).coerceAtLeast(1.0)
            val fullTrackSec = (track.durationMs / 1000.0).coerceAtLeast(decodedWfSec)
            val waveBars = if (fullTrackSec > decodedWfSec * 1.03) {
                val headCount = ((decodedWfSec / fullTrackSec) * WAVE_BARS).roundToInt().coerceIn(8, WAVE_BARS)
                val head = resampleWaveform(wfWindows.data, wfWindows.size, headCount)
                FloatArray(WAVE_BARS) { i -> if (i < headCount) head[i] else 0f }
            } else {
                resampleWaveform(wfWindows.data, wfWindows.size, WAVE_BARS)
            }
            val peaksStr = encodePeaks(waveBars)

            var lufsMean = 0.04
            val lbN = lufsBlocks.size
            if (lbN > 0) {
                val lb = lufsBlocks.data
                var s1 = 0.0; for (i in 0 until lbN) s1 += lb[i]
                val m1 = s1 / lbN; val gate = m1 * 0.1
                var s2 = 0.0; var c2 = 0
                for (i in 0 until lbN) if (lb[i] >= gate) { s2 += lb[i]; c2++ }
                lufsMean = if (c2 > 0) s2 / c2 else m1
            }
            val lufs = (-0.691 + 10.0 * log10(lufsMean.coerceAtLeast(1e-7))).coerceIn(-26.0, -3.0)
            val durSec = (track.durationMs / 1000.0).coerceAtLeast(totalMonoSamples.toDouble() / sampleRate)
            val (cueInSec, rawCueOut) = estimateCues(env100ms.data, env100ms.size, durSec)
            val cueOutSec = if (durUs > MAX_DECODE_US) durSec else rawCueOut

            val hopRate = sampleRate.toDouble() / HOP_SAMPLES
            val hopN = minOf(hopLowE.size, hopFullE.size)
            val (bpm, fluxActivity) = estimateBpmAndFlux(hopLowE.data, hopFullE.data, hopN, hopRate)
            val beatMs = estimateBeatPhaseMs(hopLowE.data, hopFullE.data, hopN, hopRate, bpm)
            val (introBass, outroBass) = estimateIntroOutroBass(hopLowE.data, hopLowE.size, hopRate, cueInSec, cueOutSec)
            val decodedSec = (hopN / hopRate).coerceAtMost(durSec)
            val (midOutSec, earlyInSec) = estimateStructurePoints(
                hopLowE.data, hopFullE.data, hopN, hopRate, bpm, beatMs, cueInSec, cueOutSec, durSec, decodedSec
            )

            val loudNorm = ((lufs + 22.0) / 15.0).coerceIn(0.0, 1.0)
            val energy = (0.65 * loudNorm + 0.35 * fluxActivity).coerceIn(0.10, 0.98)
            val key = if (keyWindows >= 4) estimateCamelotKey(chroma) else ""

            return JSONObject().apply {
                put("bpm", (bpm * 10.0).roundToInt() / 10.0)
                put("key", key)
                put("energy", (energy * 100.0).roundToInt() / 100.0)
                put("lufs", (lufs * 10.0).roundToInt() / 10.0)
                put("cue_in", (cueInSec * 10.0).roundToInt() / 10.0)
                put("cue_out", (cueOutSec * 10.0).roundToInt() / 10.0)
                put("peaks", peaksStr)
                put("wf_v", WAVE_VER)
                put("beat_ms", beatMs)
                put("intro_bass", (introBass * 100.0).roundToInt() / 100.0)
                put("outro_bass", (outroBass * 100.0).roundToInt() / 100.0)
                put("peak", (maxPeak.toDouble().coerceIn(0.05, 1.5) * 1000.0).roundToInt() / 1000.0)
                put("mid_out", (midOutSec * 100.0).roundToInt() / 100.0)
                put("early_in", (earlyInSec * 100.0).roundToInt() / 100.0)
                put("struct_v", STRUCT_VER)
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleWaveform(windows: FloatArray, n: Int, bars: Int): FloatArray {
        val out = FloatArray(bars)
        if (n == 0) return out
        if (n <= bars) {
            for (b in 0 until bars) out[b] = windows[(b.toFloat() / bars * n).toInt().coerceIn(0, n - 1)]
            return out
        }
        for (b in 0 until bars) {
            val i0 = (b * n) / bars
            val i1 = (((b + 1) * n) / bars).coerceIn(i0 + 1, n)
            var sq = 0.0; var pk = 0f
            for (i in i0 until i1) { val v = windows[i]; sq += v * v; if (v > pk) pk = v }
            out[b] = 0.72f * sqrt(sq / (i1 - i0)).toFloat() + 0.28f * pk
        }
        return out
    }

    private fun encodePeaks(raw: FloatArray): String {
        val tmp = FloatArray(raw.size); var actN = 0
        for (v in raw) if (v > 0.004f) tmp[actN++] = v
        if (actN == 0) return "1".repeat(raw.size)
        val active = tmp.copyOf(actN); active.sort()
        val p97 = active[(actN * 0.97f).toInt().coerceIn(0, actN - 1)].coerceAtLeast(0.03f)
        val p08 = active[(actN * 0.08f).toInt().coerceIn(0, actN - 1)]
        val floor = (p08 * 0.72f).coerceAtMost(p97 * 0.68f)
        val span = (p97 - floor).coerceAtLeast(0.01f)
        val sb = StringBuilder(raw.size)
        for (v in raw) {
            val idx = if (v <= 0.004f) 1 else {
                val combined = (v / p97).coerceIn(0f, 1f) * 0.55f + ((v - floor) / span).coerceIn(0f, 1f) * 0.45f
                (1 + (combined.pow(1.42f) * 34f).roundToInt()).coerceIn(1, 35)
            }
            sb.append(if (idx < 10) ('0' + idx) else ('a' + (idx - 10)))
        }
        return sb.toString()
    }

    private fun estimateCues(env: FloatArray, n: Int, durSec: Double): Pair<Double, Double> {
        if (n < 30) return 0.0 to durSec
        val sorted = env.copyOf(n); sorted.sort()
        val ref = sorted[(n * 0.78).toInt().coerceIn(0, n - 1)].coerceAtLeast(0.02f)
        val inThresh = maxOf(0.015f, ref * 0.12f)
        val outThresh = maxOf(0.018f, ref * 0.16f)
        var inIdx = 0; val maxInIdx = minOf(n / 5, 220)
        while (inIdx < maxInIdx && env[inIdx] < inThresh) inIdx++
        val cueIn = if (inIdx >= 12) (inIdx - 2).coerceAtLeast(0) * 0.1 else 0.0
        var outIdx = n - 1; val minOutIdx = (n * 0.72).toInt().coerceAtLeast(n - 320).coerceAtLeast(0)
        while (outIdx > minOutIdx && env[outIdx] < outThresh) outIdx--
        val cueOut = ((outIdx + 8).coerceAtMost(n) * 0.1).coerceIn(durSec * 0.72, durSec)
        return cueIn to cueOut
    }

    private fun estimateBpmAndFlux(lowE: FloatArray, fullE: FloatArray, n: Int, hopRate: Double): Pair<Double, Double> {
        if (n < 300) return 120.0 to 0.5
        val maxHops = (hopRate * 55.0).toInt().coerceAtMost(n)
        val start = ((n - maxHops) / 2).coerceAtLeast(0)
        val len = (n - start).coerceAtMost(maxHops)
        val onset = FloatArray(len)
        var prevL = ln(1.0 + 400.0 * lowE[start]); var prevF = ln(1.0 + 400.0 * fullE[start]); var sumOnset = 0.0
        for (i in 1 until len) {
            val curL = ln(1.0 + 400.0 * lowE[start + i]); val curF = ln(1.0 + 400.0 * fullE[start + i])
            val v = (0.65 * (curL - prevL).coerceAtLeast(0.0) + 0.35 * (curF - prevF).coerceAtLeast(0.0)).toFloat()
            onset[i] = v; sumOnset += v; prevL = curL; prevF = curF
        }
        val mean = (sumOnset / len).toFloat()
        for (i in onset.indices) onset[i] = (onset[i] - mean).coerceAtLeast(0f)

        val minLag = floor(hopRate * 60.0 / 188.0).toInt().coerceAtLeast(10)
        val maxLag = ceil(hopRate * 60.0 / 72.0).toInt().coerceAtMost(len / 3)
        if (maxLag <= minLag + 2) return 120.0 to 0.5

        val acf = DoubleArray(maxLag * 2 + 2)
        val acfLimit = minOf(maxLag * 2 + 1, len / 2)
        for (lag in minLag..acfLimit) {
            var s = 0.0; val end = len - lag; var i = 0
            while (i < end) { s += onset[i] * onset[i + lag]; i++ }
            acf[lag] = s / end
        }
        var bestLag = minLag; var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val bpm = (hopRate * 60.0) / lag
            val prior = 0.85 + 0.15 * exp(-((bpm - 128.0) / 55.0).pow(2))
            val dbl = if (lag * 2 <= acfLimit) acf[lag * 2] else 0.0
            val score = (acf[lag] + 0.45 * dbl) * prior
            if (score > bestScore) { bestScore = score; bestLag = lag }
        }
        var refinedLag = bestLag.toDouble()
        if (bestLag in (minLag + 1) until maxLag) {
            val y1 = acf[bestLag - 1]; val y2 = acf[bestLag]; val y3 = acf[bestLag + 1]
            val denom = (y1 - 2.0 * y2 + y3)
            if (abs(denom) > 1e-9) refinedLag += (0.5 * (y1 - y3) / denom).coerceIn(-0.5, 0.5)
        }
        return ((hopRate * 60.0) / refinedLag).coerceIn(68.0, 192.0) to (mean * 2.4).coerceIn(0.0, 1.0)
    }

    private fun estimateBeatPhaseMs(lowE: FloatArray, fullE: FloatArray, n: Int, hopRate: Double, bpm: Double): Long {
        if (n < 200 || bpm <= 0.0) return 0L
        val maxHops = (hopRate * 50.0).toInt().coerceAtMost(n)
        val start = ((n - maxHops) / 2).coerceAtLeast(0)
        val len = (n - start).coerceAtMost(maxHops)
        val periodHops = hopRate * 60.0 / bpm
        val bins = periodHops.roundToInt().coerceIn(8, 256)
        val acc = DoubleArray(bins)
        var prevL = ln(1.0 + 400.0 * lowE[start]); var prevF = ln(1.0 + 400.0 * fullE[start])
        for (i in 1 until len) {
            val curL = ln(1.0 + 400.0 * lowE[start + i]); val curF = ln(1.0 + 400.0 * fullE[start + i])
            val v = 0.78 * (curL - prevL).coerceAtLeast(0.0) + 0.22 * (curF - prevF).coerceAtLeast(0.0)
            prevL = curL; prevF = curF
            if (v > 0.0) acc[((((start + i).toDouble() % periodHops) / periodHops).coerceIn(0.0, 0.9999) * bins).toInt().coerceIn(0, bins - 1)] += v
        }
        var bestB = 0; var bestV = -1.0
        for (b in 0 until bins) {
            val sm = 0.25 * acc[(b - 1 + bins) % bins] + 0.50 * acc[b] + 0.25 * acc[(b + 1) % bins]
            if (sm > bestV) { bestV = sm; bestB = b }
        }
        val periodMs = 60_000.0 / bpm
        return ((bestB.toDouble() / bins) * periodMs).roundToLong().coerceIn(0L, periodMs.roundToLong())
    }

    private fun estimateIntroOutroBass(lowE: FloatArray, n: Int, hopRate: Double, cueInSec: Double, cueOutSec: Double): Pair<Double, Double> {
        if (n < 100) return 0.5 to 0.5
        val sampleStep = (n / 300).coerceAtLeast(1)
        val sampled = FloatArray((n + sampleStep - 1) / sampleStep)
        var sCnt = 0; var i = 0
        while (i < n && sCnt < sampled.size) { sampled[sCnt++] = lowE[i]; i += sampleStep }
        val sorted = sampled.copyOf(sCnt); sorted.sort()
        val refAmp = sqrt(sorted[(sCnt * 0.78).toInt().coerceIn(0, sCnt - 1)].toDouble().coerceAtLeast(1e-6))
        fun avgAmp(sSec: Double, eSec: Double): Double {
            val a = (sSec * hopRate).toInt().coerceIn(0, n - 1)
            val b = (eSec * hopRate).toInt().coerceIn(a + 1, n)
            var sum = 0.0; for (k in a until b) sum += lowE[k].toDouble()
            return sqrt((sum / (b - a)).coerceAtLeast(0.0))
        }
        return (avgAmp(cueInSec, cueInSec + 11.0) / refAmp).coerceIn(0.05, 1.0) to
            (avgAmp((cueOutSec - 11.0).coerceAtLeast(0.0), cueOutSec) / refAmp).coerceIn(0.05, 1.0)
    }

    private fun estimateStructurePoints(
        lowE: FloatArray,
        fullE: FloatArray,
        n: Int,
        hopRate: Double,
        bpm: Double,
        beatMs: Long,
        cueInSec: Double,
        cueOutSec: Double,
        durSec: Double,
        decodedSec: Double
    ): Pair<Double, Double> {
        if (n < 200 || hopRate <= 1.0 || durSec < 45.0) return 0.0 to 0.0

        val prefLow = DoubleArray(n + 1)
        val prefFull = DoubleArray(n + 1)
        for (i in 0 until n) {
            prefLow[i + 1] = prefLow[i] + lowE[i].toDouble()
            prefFull[i + 1] = prefFull[i] + fullE[i].toDouble()
        }
        fun winAmp(pref: DoubleArray, sSec: Double, eSec: Double): Double {
            val a = (sSec * hopRate).toInt().coerceIn(0, n - 1)
            val b = (eSec * hopRate).toInt().coerceIn(a + 1, n)
            return sqrt(((pref[b] - pref[a]) / (b - a)).coerceAtLeast(0.0))
        }

        val step = (n / 300).coerceAtLeast(1)
        val sLen = (n + step - 1) / step
        val sLow = FloatArray(sLen)
        val sFull = FloatArray(sLen)
        var cnt = 0; var idx = 0
        while (idx < n && cnt < sLen) {
            sLow[cnt] = lowE[idx]; sFull[cnt] = fullE[idx]; cnt++; idx += step
        }
        val sortedLow = sLow.copyOf(cnt).apply { sort() }
        val sortedFull = sFull.copyOf(cnt).apply { sort() }
        val refLow = sqrt(sortedLow[(cnt * 0.80).toInt().coerceIn(0, cnt - 1)].toDouble().coerceAtLeast(1e-6))
        val refFull = sqrt(sortedFull[(cnt * 0.80).toInt().coerceIn(0, cnt - 1)].toDouble().coerceAtLeast(1e-6))

        val effBpm = if (bpm in 65.0..205.0) bpm else 124.0
        val beatSec = beatMs.coerceAtLeast(0L) / 1000.0
        val barSec = (60.0 / effBpm) * 4.0

        var midOutSec = 0.0
        if (durSec >= 85.0 && decodedSec >= durSec * 0.50) {
            val winStart = maxOf(durSec * 0.42, cueInSec + 32.0)
            val winEnd = minOf(durSec * 0.68, cueOutSec - 20.0, decodedSec - 8.0)
            if (winEnd > winStart + barSec) {
                val kStart = ceil((winStart - beatSec) / barSec).toInt().coerceAtLeast(1)
                val kEnd = floor((winEnd - beatSec) / barSec).toInt()
                var bestT = 0.0
                var bestScore = Double.NEGATIVE_INFINITY
                val centerSec = durSec * 0.54
                val spreadSec = (durSec * 0.14).coerceAtLeast(12.0)
                for (k in kStart..kEnd) {
                    val t = beatSec + k * barSec
                    if (t < winStart || t > winEnd) continue
                    val prevFull = (winAmp(prefFull, (t - 8.0).coerceAtLeast(0.0), t) / refFull).coerceIn(0.0, 1.6)
                    val nextFull = (winAmp(prefFull, t, (t + 6.0).coerceAtMost(decodedSec)) / refFull).coerceIn(0.0, 1.6)
                    val prevLow = (winAmp(prefLow, (t - 8.0).coerceAtLeast(0.0), t) / refLow).coerceIn(0.0, 1.6)
                    val nextLow = (winAmp(prefLow, t, (t + 6.0).coerceAtMost(decodedSec)) / refLow).coerceIn(0.0, 1.6)

                    val dropFull = (prevFull - nextFull).coerceAtLeast(-0.3)
                    val dropLow = (prevLow - nextLow).coerceAtLeast(-0.3)
                    val quietNext = (1.0 - nextFull).coerceIn(0.0, 1.0)
                    val bassFreeNext = (1.0 - nextLow).coerceIn(0.0, 1.0)
                    val phraseBonus = when {
                        k % 8 == 0 -> 0.24
                        k % 4 == 0 -> 0.16
                        k % 2 == 0 -> 0.05
                        else -> 0.0
                    }
                    val centerBias = 0.18 * exp(-((t - centerSec) / spreadSec).pow(2))
                    val score = 1.45 * dropLow + 1.15 * dropFull + 0.90 * bassFreeNext + 0.55 * quietNext + phraseBonus + centerBias
                    if (score > bestScore) {
                        bestScore = score
                        bestT = t
                    }
                }
                if (bestT > 0.0) midOutSec = bestT
            }
        }

        var earlyInSec = 0.0
        val searchMax = minOf(durSec * 0.42, decodedSec - 8.0, 100.0)
        if (searchMax > cueInSec + 18.0) {
            var firstDenseSec = -1.0
            var tScan = cueInSec + 1.0
            while (tScan <= searchMax) {
                val wFull = winAmp(prefFull, tScan, (tScan + 3.0).coerceAtMost(decodedSec)) / refFull
                val wLow = winAmp(prefLow, tScan, (tScan + 3.0).coerceAtMost(decodedSec)) / refLow
                if (wFull >= 0.46 && wLow >= 0.42) {
                    firstDenseSec = tScan
                    break
                }
                tScan += 0.5
            }
            if (firstDenseSec > cueInSec + 16.0) {
                val eightBars = 8.0 * barSec
                val leadBack = if (eightBars <= firstDenseSec - cueInSec - 2.0) eightBars else 4.0 * barSec
                val rawEarly = (firstDenseSec - leadBack).coerceAtLeast(cueInSec + 4.0)
                val kEarly = ((rawEarly - beatSec) / barSec).roundToInt().coerceAtLeast(0)
                val snapped = (beatSec + kEarly * barSec).coerceIn(cueInSec + 4.0, (firstDenseSec - 2.0).coerceAtLeast(cueInSec + 4.0))
                if (snapped >= cueInSec + 6.0 && snapped < durSec * 0.36) {
                    earlyInSec = snapped
                }
            }
        }
        return midOutSec to earlyInSec
    }

    private fun accumulateChroma(win: FloatArray, fs: Double, chroma: DoubleArray) {
        for (p in pitchFreqs.indices) {
            val omega = 2.0 * PI * pitchFreqs[p] / fs; val coeff = 2.0 * cos(omega)
            var s1 = 0.0; var s2 = 0.0
            for (i in win.indices) { val s0 = win[i] + coeff * s1 - s2; s2 = s1; s1 = s0 }
            chroma[p % 12] += sqrt((s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0.0))
        }
    }

    private fun estimateCamelotKey(chroma: DoubleArray): String {
        val cMean = chroma.average(); var cVar = 0.0
        for (v in chroma) cVar += (v - cMean) * (v - cMean)
        if (cVar < 1e-9) return ""
        fun corr(profile: DoubleArray, shift: Int): Double {
            val pMean = profile.average(); var num = 0.0; var pVar = 0.0
            for (i in 0 until 12) { val x = chroma[(i + shift) % 12] - cMean; val y = profile[i] - pMean; num += x * y; pVar += y * y }
            return num / sqrt(cVar * pVar)
        }
        var bestKey = ""; var bestR = 0.34
        for (root in 0 until 12) {
            val rMaj = corr(majorProfile, root); if (rMaj > bestR) { bestR = rMaj; bestKey = majorCamelot[root] }
            val rMin = corr(minorProfile, root); if (rMin > bestR) { bestR = rMin; bestKey = minorCamelot[root] }
        }
        return bestKey
    }
}
