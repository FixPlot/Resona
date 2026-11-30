package com.aidj.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

@Immutable
data class AnalyzerUiState(
    val isRunning: Boolean = false,
    val isBatch: Boolean = false,
    val currentTitle: String = "",
    val done: Int = 0,
    val total: Int = 0
)

object TrackAnalyzer {
    private val _state = MutableStateFlow(AnalyzerUiState())
    val state = _state.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val failedIds = ConcurrentHashMap.newKeySet<Long>()
    private var batchJob: Job? = null
    private var upcomingJob: Job? = null

    private const val WAVE_BARS = 240
    private const val WAVE_VER = 2
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val HOP_SAMPLES = 512
    private const val KEY_WIN = 1024
    private const val KEY_DECIM = 4
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L // cap at 10 min per file

    private val hannWin = FloatArray(KEY_WIN) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (KEY_WIN - 1)))).toFloat()
    }
    private val pitchFreqs = DoubleArray(36) { i ->
        440.0 * 2.0.pow(((48 + i) - 69) / 12.0) // C3..B5
    }
    private val majorProfile = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
    private val minorProfile = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
    private val majorCamelot = arrayOf("8B", "3B", "10B", "5B", "12B", "7B", "2B", "9B", "4B", "11B", "6B", "1B")
    private val minorCamelot = arrayOf("5A", "12A", "7A", "2A", "9A", "4A", "11A", "6A", "1A", "8A", "3A", "10A")

    fun needsAnalysis(t: Track): Boolean = !t.isRadio && (t.bpm <= 0f || t.waveform.length < 16 || t.beatMs < 0L || t.peak <= 0f || t.wfVer < WAVE_VER) && t.id !in failedIds

    fun analyzeUpcoming(ctx: Context, candidates: List<Track>) {
        if (batchJob?.isActive == true) return
        val todo = candidates.filter { needsAnalysis(it) }.distinctBy { it.id }
        if (todo.isEmpty()) return
        val app = ctx.applicationContext
        upcomingJob?.cancel()
        upcomingJob = scope.launch {
            val saved = LinkedHashMap<String, JSONObject>()
            try {
                for (t in todo) {
                    ensureActive()
                    _state.value = AnalyzerUiState(isRunning = true, isBatch = false, currentTitle = t.title, done = 0, total = todo.size)
                    val meta = runCatching { analyzeTrack(app, t) }.getOrNull()
                    if (meta != null) {
                        saved[t.fileName] = meta
                        DjEngine.applyAnalyzedTrack(t.fileName, meta)
                    } else {
                        failedIds.add(t.id)
                    }
                    delay(40L) // Yield lightly to audio thread
                }
            } finally {
                if (saved.isNotEmpty()) TrackRepository.mergeIndexEntries(app, saved)
                if (batchJob?.isActive != true) _state.value = AnalyzerUiState()
            }
        }
    }

    fun startBatchAnalysis(ctx: Context, allTracks: List<Track>) {
        if (batchJob?.isActive == true) return
        upcomingJob?.cancel()
        failedIds.clear()
        val todo = allTracks.filter { !it.isRadio && (it.bpm <= 0f || it.waveform.length < 16 || it.beatMs < 0L || it.peak <= 0f || it.wfVer < WAVE_VER) }
        if (todo.isEmpty()) return

        val app = ctx.applicationContext
        batchJob = scope.launch {
            val buffer = LinkedHashMap<String, JSONObject>()
            var done = 0
            try {
                for (t in todo) {
                    ensureActive()
                    _state.value = AnalyzerUiState(isRunning = true, isBatch = true, currentTitle = t.title, done = done, total = todo.size)
                    val meta = runCatching { analyzeTrack(app, t) }.getOrNull()
                    if (meta != null) {
                        buffer[t.fileName] = meta
                        DjEngine.applyAnalyzedTrack(t.fileName, meta)
                    } else {
                        failedIds.add(t.id)
                    }
                    done++
                    _state.value = AnalyzerUiState(isRunning = true, isBatch = true, currentTitle = t.title, done = done, total = todo.size)
                    if (buffer.size >= 5) {
                        TrackRepository.mergeIndexEntries(app, LinkedHashMap(buffer))
                        buffer.clear()
                    }
                    delay(20L)
                }
            } finally {
                if (buffer.isNotEmpty()) TrackRepository.mergeIndexEntries(app, buffer)
                _state.value = AnalyzerUiState()
            }
        }
    }

    fun stopBatch() {
        batchJob?.cancel()
        batchJob = null
    }

    suspend fun analyzeSingle(ctx: Context, track: Track): JSONObject? =
        withContext(Dispatchers.IO) { runCatching { analyzeTrack(ctx.applicationContext, track) }.getOrNull() }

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

            // Streaming accumulators (50ms RMS+peak windows for true Poweramp dynamics)
            val wfWindows = ArrayList<Float>((effectiveDurUs / 50_000L).toInt().coerceIn(320, 12400))
            val env100ms = ArrayList<Float>((effectiveDurUs / 100_000L).toInt().coerceIn(160, 6200))
            val hopFullE = ArrayList<Float>(8192)
            val hopLowE = ArrayList<Float>(8192)
            val chroma = DoubleArray(12)

            var wfSqSum = 0.0
            var wfPeakMax = 0f
            var wfCount = 0
            var wfWindowSamples = (sampleRate / 20).coerceAtLeast(400)
            var envSqSum = 0.0
            var envCount = 0
            var hopSqFull = 0.0
            var hopSqLow = 0.0
            var hopCount = 0
            var lpState = 0.0
            var lpAlpha = 1.0 - exp(-2.0 * PI * 180.0 / sampleRate)

            // Key analysis: collect up to 24 windows of 1024 decimated mono samples from middle of track
            val keyBuf = FloatArray(KEY_WIN)
            var keyFill = 0
            var decimAcc = 0f
            var decimCnt = 0
            var keyWindows = 0
            var keyCooldown = 0
            var keyStartSample = ((effectiveDurUs * 0.16 / 1_000_000.0) * sampleRate).toLong()
            var keyEndSample = ((effectiveDurUs * 0.84 / 1_000_000.0) * sampleRate).toLong()
            var totalMonoSamples = 0L

            val lufsBlocks = ArrayList<Double>(2048)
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
            var inputDone = false
            var outputDone = false
            var timedOut = false
            val startedAt = System.currentTimeMillis()

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startedAt > 35_000L) {
                    timedOut = true
                    break
                }

                if (!inputDone) {
                    val inIdx = dec.dequeueInputBuffer(8_000L)
                    if (inIdx >= 0) {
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
                    }
                }

                val outIdx = dec.dequeueOutputBuffer(bufInfo, 8_000L)
                when {
                    outIdx >= 0 -> {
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
                            val frameBytes = bytesPerSample * channels
                            val frameCount = bufInfo.size / frameBytes
                            val totalSamples = frameCount * channels
                            val samplesPer100ms = (sampleRate / 10).coerceAtLeast(800)

                            if (totalSamples > 0) {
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
                                        else -> shortScratch[sIdx] / 32768f
                                    }
                                    val aS = abs(smp); if (aS > maxPeak) maxPeak = aS
                                    mono += smp
                                    if (c < 2) {
                                        val midTp = abs(0.5625f * (tp1[c] + tp2[c]) - 0.0625f * (smp + tp3[c]))
                                        if (midTp > maxPeak) maxPeak = midTp
                                        tp3[c] = tp2[c]; tp2[c] = tp1[c]; tp1[c] = smp
                                        val xd = smp.toDouble()
                                        val y1 = kB0 * xd + kZ1[c]; kZ1[c] = kB1 * xd - kA1 * y1 + kZ2[c]; kZ2[c] = kB2 * xd - kA2 * y1
                                        val hp = y1 - kHpX[c] + kHpR * kHpY[c]; kHpX[c] = y1; kHpY[c] = hp
                                        kwPow += hp * hp
                                    }
                                }
                                mono *= invCh; lufsSqSum += if (channels == 1) kwPow * 2.0 else kwPow

                                val sq = (mono * mono).toDouble()
                                val am = abs(mono)

                                // 1. 50ms RMS+peak waveform window (exact full-track coverage)
                                wfSqSum += sq
                                if (am > wfPeakMax) wfPeakMax = am
                                wfCount++
                                if (wfCount >= wfWindowSamples) {
                                    val rms = sqrt(wfSqSum / wfCount).toFloat()
                                    wfWindows.add(0.82f * rms + 0.18f * wfPeakMax)
                                    wfSqSum = 0.0; wfPeakMax = 0f; wfCount = 0
                                }

                                // 2. 100ms envelope (for LUFS & Cue In/Out)
                                envSqSum += sq
                                envCount++
                                if (envCount >= samplesPer100ms) {
                                    env100ms.add(sqrt(envSqSum / envCount).toFloat())
                                    val blkP = lufsSqSum / envCount
                                    if (blkP > 1e-7) lufsBlocks.add(blkP)
                                    envSqSum = 0.0; lufsSqSum = 0.0; envCount = 0
                                }

                                // 3. 512-sample onset hops (kick-focused lowpass + fullband)
                                lpState += lpAlpha * (mono - lpState)
                                hopSqFull += sq
                                hopSqLow += lpState * lpState
                                hopCount++
                                if (hopCount >= HOP_SAMPLES) {
                                    hopFullE.add((hopSqFull / hopCount).toFloat())
                                    hopLowE.add((hopSqLow / hopCount).toFloat())
                                    hopSqFull = 0.0
                                    hopSqLow = 0.0
                                    hopCount = 0
                                }

                                // 4. Chromagram windows for Camelot key
                                if (keyWindows < 24 && totalMonoSamples in keyStartSample..keyEndSample) {
                                    if (keyCooldown > 0) {
                                        keyCooldown--
                                    } else {
                                        decimAcc += mono
                                        decimCnt++
                                        if (decimCnt >= KEY_DECIM) {
                                            keyBuf[keyFill++] = (decimAcc / KEY_DECIM) * hannWin[keyFill - 1]
                                            decimAcc = 0f; decimCnt = 0
                                            if (keyFill >= KEY_WIN) {
                                                accumulateChroma(keyBuf, sampleRate.toDouble() / KEY_DECIM, chroma)
                                                keyFill = 0
                                                keyWindows++
                                                keyCooldown = (sampleRate * 0.9).toInt()
                                            }
                                        }
                                    }
                                }
                                totalMonoSamples++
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
                }
            }

            if (timedOut || totalMonoSamples < sampleRate * 5L) return null
            if (wfCount > 0) {
                val rms = sqrt(wfSqSum / wfCount).toFloat()
                wfWindows.add(0.82f * rms + 0.18f * wfPeakMax)
            }

            // --- Compute final metrics ---
            val waveBars = resampleWaveform(wfWindows, WAVE_BARS)
            val peaksStr = encodePeaks(waveBars)
            val lufsMean = if (lufsBlocks.isNotEmpty()) { val m1 = lufsBlocks.average(); val g2 = lufsBlocks.filter { it >= m1 * 0.1 }; if (g2.isNotEmpty()) g2.average() else m1 } else 0.04
            val lufs = (-0.691 + 10.0 * log10(lufsMean.coerceAtLeast(1e-7))).coerceIn(-26.0, -3.0)

            val durSec = (track.durationMs / 1000.0).coerceAtLeast(totalMonoSamples.toDouble() / sampleRate)
            val (cueInSec, cueOutSec) = estimateCues(env100ms, durSec)

            val hopRate = sampleRate.toDouble() / HOP_SAMPLES
            val (bpm, fluxActivity) = estimateBpmAndFlux(hopLowE, hopFullE, hopRate)
            val beatMs = estimateBeatPhaseMs(hopLowE, hopFullE, hopRate, bpm)
            val (introBass, outroBass) = estimateIntroOutroBass(hopLowE, hopRate, cueInSec, cueOutSec)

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
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleWaveform(windows: List<Float>, bars: Int): FloatArray {
        val out = FloatArray(bars)
        val n = windows.size
        if (n == 0) return out
        if (n <= bars) {
            for (b in 0 until bars) {
                out[b] = windows[(b.toFloat() / bars * n).toInt().coerceIn(0, n - 1)]
            }
            return out
        }
        for (b in 0 until bars) {
            val i0 = (b * n) / bars
            val i1 = (((b + 1) * n) / bars).coerceIn(i0 + 1, n)
            var sq = 0.0
            var pk = 0f
            for (i in i0 until i1) {
                val v = windows[i]
                sq += v * v
                if (v > pk) pk = v
            }
            val rms = sqrt(sq / (i1 - i0)).toFloat()
            out[b] = 0.72f * rms + 0.28f * pk
        }
        return out
    }

    private fun encodePeaks(raw: FloatArray): String {
        val active = raw.filter { it > 0.004f }.sorted()
        if (active.isEmpty()) return "1".repeat(raw.size)
        val p97 = active[(active.size * 0.97f).toInt().coerceIn(0, active.lastIndex)].coerceAtLeast(0.03f)
        val p08 = active[(active.size * 0.08f).toInt().coerceIn(0, active.lastIndex)]
        val floor = (p08 * 0.72f).coerceAtMost(p97 * 0.68f)
        val span = (p97 - floor).coerceAtLeast(0.01f)
        val sb = StringBuilder(raw.size)
        for (v in raw) {
            val idx = if (v <= 0.004f) {
                1
            } else {
                val norm = (v / p97).coerceIn(0f, 1f)
                val stretched = ((v - floor) / span).coerceIn(0f, 1f)
                val combined = norm * 0.55f + stretched * 0.45f
                val shaped = combined.pow(1.42f)
                (1 + (shaped * 34f).roundToInt()).coerceIn(1, 35)
            }
            sb.append(if (idx < 10) ('0' + idx) else ('a' + (idx - 10)))
        }
        return sb.toString()
    }

    private fun estimateCues(env: List<Float>, durSec: Double): Pair<Double, Double> {
        if (env.size < 30) return 0.0 to durSec
        val sorted = env.sorted()
        val ref = sorted[(sorted.size * 0.78).toInt().coerceIn(0, sorted.lastIndex)].coerceAtLeast(0.02f)
        val inThresh = maxOf(0.015f, ref * 0.12f)
        val outThresh = maxOf(0.018f, ref * 0.16f)

        var inIdx = 0
        val maxInIdx = minOf(env.size / 5, 220) // up to 22s
        while (inIdx < maxInIdx && env[inIdx] < inThresh) inIdx++
        val cueIn = if (inIdx >= 12) (inIdx - 2).coerceAtLeast(0) * 0.1 else 0.0

        var outIdx = env.lastIndex
        val minOutIdx = (env.size * 0.72).toInt().coerceAtLeast(env.size - 320).coerceAtLeast(0)
        while (outIdx > minOutIdx && env[outIdx] < outThresh) outIdx--
        val cueOut = ((outIdx + 8).coerceAtMost(env.size) * 0.1).coerceIn(durSec * 0.72, durSec)

        return cueIn to cueOut
    }

    private fun estimateBpmAndFlux(lowE: List<Float>, fullE: List<Float>, hopRate: Double): Pair<Double, Double> {
        val n = minOf(lowE.size, fullE.size)
        if (n < 300) return 120.0 to 0.5

        // Use up to 55 seconds from the core of the track
        val maxHops = (hopRate * 55.0).toInt().coerceAtMost(n)
        val start = ((n - maxHops) / 2).coerceAtLeast(0)
        val len = (n - start).coerceAtMost(maxHops)
        val onset = FloatArray(len)
        var prevL = ln(1.0 + 400.0 * lowE[start])
        var prevF = ln(1.0 + 400.0 * fullE[start])
        var sumOnset = 0.0
        for (i in 1 until len) {
            val curL = ln(1.0 + 400.0 * lowE[start + i])
            val curF = ln(1.0 + 400.0 * fullE[start + i])
            val dL = (curL - prevL).coerceAtLeast(0.0)
            val dF = (curF - prevF).coerceAtLeast(0.0)
            val v = (0.65 * dL + 0.35 * dF).toFloat()
            onset[i] = v
            sumOnset += v
            prevL = curL; prevF = curF
        }
        val mean = (sumOnset / len).toFloat()
        for (i in onset.indices) onset[i] = (onset[i] - mean).coerceAtLeast(0f)

        val minLag = floor(hopRate * 60.0 / 188.0).toInt().coerceAtLeast(10)
        val maxLag = ceil(hopRate * 60.0 / 72.0).toInt().coerceAtMost(len / 3)
        if (maxLag <= minLag + 2) return 120.0 to 0.5

        val acf = DoubleArray(maxLag * 2 + 2)
        val acfLimit = minOf(maxLag * 2 + 1, len / 2)
        for (lag in minLag..acfLimit) {
            var s = 0.0
            val end = len - lag
            var i = 0
            while (i < end) {
                s += onset[i] * onset[i + lag]
                i++
            }
            acf[lag] = s / end
        }

        var bestLag = minLag
        var bestScore = Double.NEGATIVE_INFINITY
        for (lag in minLag..maxLag) {
            val bpm = (hopRate * 60.0) / lag
            // Subtle human tempo prior (favors 88..178 BPM without blocking DnB or hip-hop)
            val prior = 0.85 + 0.15 * exp(-((bpm - 128.0) / 55.0).pow(2))
            val dbl = if (lag * 2 <= acfLimit) acf[lag * 2] else 0.0
            val score = (acf[lag] + 0.45 * dbl) * prior
            if (score > bestScore) {
                bestScore = score
                bestLag = lag
            }
        }

        // Parabolic interpolation around peak lag
        var refinedLag = bestLag.toDouble()
        if (bestLag in (minLag + 1) until maxLag) {
            val y1 = acf[bestLag - 1]; val y2 = acf[bestLag]; val y3 = acf[bestLag + 1]
            val denom = (y1 - 2.0 * y2 + y3)
            if (abs(denom) > 1e-9) {
                val shift = (0.5 * (y1 - y3) / denom).coerceIn(-0.5, 0.5)
                refinedLag += shift
            }
        }
        val bpm = ((hopRate * 60.0) / refinedLag).coerceIn(68.0, 192.0)
        val fluxActivity = (mean * 2.4).coerceIn(0.0, 1.0)
        return bpm to fluxActivity
    }


    private fun estimateBeatPhaseMs(lowE: List<Float>, fullE: List<Float>, hopRate: Double, bpm: Double): Long {
        val n = minOf(lowE.size, fullE.size)
        if (n < 200 || bpm <= 0.0) return 0L
        val maxHops = (hopRate * 50.0).toInt().coerceAtMost(n)
        val start = ((n - maxHops) / 2).coerceAtLeast(0)
        val len = (n - start).coerceAtMost(maxHops)
        val periodHops = hopRate * 60.0 / bpm
        val bins = periodHops.roundToInt().coerceIn(8, 256)
        val acc = DoubleArray(bins)

        var prevL = ln(1.0 + 400.0 * lowE[start])
        var prevF = ln(1.0 + 400.0 * fullE[start])
        for (i in 1 until len) {
            val curL = ln(1.0 + 400.0 * lowE[start + i])
            val curF = ln(1.0 + 400.0 * fullE[start + i])
            val v = 0.78 * (curL - prevL).coerceAtLeast(0.0) + 0.22 * (curF - prevF).coerceAtLeast(0.0)
            prevL = curL; prevF = curF
            if (v > 0.0) {
                val frac = (((start + i).toDouble() % periodHops) / periodHops).coerceIn(0.0, 0.9999)
                val b = (frac * bins).toInt().coerceIn(0, bins - 1)
                acc[b] += v
            }
        }
        var bestB = 0; var bestV = -1.0
        for (b in 0 until bins) {
            val sm = 0.25 * acc[(b - 1 + bins) % bins] + 0.50 * acc[b] + 0.25 * acc[(b + 1) % bins]
            if (sm > bestV) { bestV = sm; bestB = b }
        }
        val periodMs = 60_000.0 / bpm
        return ((bestB.toDouble() / bins) * periodMs).roundToLong().coerceIn(0L, periodMs.roundToLong())
    }

    private fun estimateIntroOutroBass(lowE: List<Float>, hopRate: Double, cueInSec: Double, cueOutSec: Double): Pair<Double, Double> {
        if (lowE.size < 100) return 0.5 to 0.5
        val sampleStep = (lowE.size / 300).coerceAtLeast(1)
        val sampled = ArrayList<Float>(320)
        var i = 0
        while (i < lowE.size) { sampled.add(lowE[i]); i += sampleStep }
        sampled.sort()
        val refAmp = sqrt(sampled[(sampled.size * 0.78).toInt().coerceIn(0, sampled.lastIndex)].toDouble().coerceAtLeast(1e-6))

        fun avgAmp(sSec: Double, eSec: Double): Double {
            val a = (sSec * hopRate).toInt().coerceIn(0, lowE.lastIndex)
            val b = (eSec * hopRate).toInt().coerceIn(a + 1, lowE.size)
            var sum = 0.0
            for (k in a until b) sum += lowE[k].toDouble()
            return sqrt((sum / (b - a)).coerceAtLeast(0.0))
        }
        val inBass = (avgAmp(cueInSec, cueInSec + 11.0) / refAmp).coerceIn(0.05, 1.0)
        val outBass = (avgAmp((cueOutSec - 11.0).coerceAtLeast(0.0), cueOutSec) / refAmp).coerceIn(0.05, 1.0)
        return inBass to outBass
    }

    private fun accumulateChroma(win: FloatArray, fs: Double, chroma: DoubleArray) {
        for (p in pitchFreqs.indices) {
            val omega = 2.0 * PI * pitchFreqs[p] / fs
            val coeff = 2.0 * cos(omega)
            var s1 = 0.0; var s2 = 0.0
            for (i in win.indices) {
                val s0 = win[i] + coeff * s1 - s2
                s2 = s1; s1 = s0
            }
            val mag = sqrt((s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0.0))
            chroma[p % 12] += mag
        }
    }

    private fun estimateCamelotKey(chroma: DoubleArray): String {
        val cMean = chroma.average()
        var cVar = 0.0
        for (v in chroma) cVar += (v - cMean) * (v - cMean)
        if (cVar < 1e-9) return ""

        fun corr(profile: DoubleArray, shift: Int): Double {
            val pMean = profile.average()
            var num = 0.0; var pVar = 0.0
            for (i in 0 until 12) {
                val x = chroma[(i + shift) % 12] - cMean
                val y = profile[i] - pMean
                num += x * y; pVar += y * y
            }
            return num / sqrt(cVar * pVar)
        }

        var bestKey = ""
        var bestR = 0.34
        for (root in 0 until 12) {
            val rMaj = corr(majorProfile, root)
            if (rMaj > bestR) { bestR = rMaj; bestKey = majorCamelot[root] }
            val rMin = corr(minorProfile, root)
            if (rMin > bestR) { bestR = rMin; bestKey = minorCamelot[root] }
        }
        return bestKey
    }
}
