package com.aidj.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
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
import kotlinx.coroutines.flow.update
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.text.Normalizer
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

@Immutable
data class OnnxModelUiState(
    val isInstalled: Boolean = false,
    val modelSizeBytes: Long = 0L,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val customUrl: String = "",
    val lastError: String? = null
)

object OnnxCtcAligner {
    private const val MODEL_FILE = "w2v2_ctc_int8.onnx"
    private const val VOCAB_FILE = "w2v2_vocab.json"
    private const val PREF_NAME = "ai_dj_onnx_fa"
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L
    private const val TARGET_SR = 16000

    private val MODEL_URLS = listOf(
        "https://huggingface.co/Xenova/wav2vec2-base-960h/resolve/main/onnx/model_quantized.onnx",
        "https://huggingface.co/onnx-community/wav2vec2-base-960h-ONNX/resolve/main/onnx/model_quantized.onnx",
        "https://hf-mirror.com/Xenova/wav2vec2-base-960h/resolve/main/onnx/model_quantized.onnx",
        "https://hf-mirror.com/onnx-community/wav2vec2-base-960h-ONNX/resolve/main/onnx/model_quantized.onnx"
    )
    private val VOCAB_URLS = listOf(
        "https://huggingface.co/Xenova/wav2vec2-base-960h/resolve/main/vocab.json",
        "https://hf-mirror.com/Xenova/wav2vec2-base-960h/resolve/main/vocab.json"
    )
    private const val DEFAULT_W2V2_VOCAB =
        """{"<pad>":0,"<s>":1,"</s>":2,"<unk>":3,"|":4,"E":5,"T":6,"A":7,"O":8,"N":9,"I":10,"H":11,"S":12,"R":13,"D":14,"L":15,"U":16,"M":17,"W":18,"C":19,"F":20,"G":21,"Y":22,"P":23,"B":24,"V":25,"K":26,"'":27,"X":28,"J":29,"Q":30,"Z":31}"""

    private val _modelState = MutableStateFlow(OnnxModelUiState())
    val modelState = _modelState.asStateFlow()

    private val dlScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dlClient by lazy { AppHttp.withTimeouts(15, 60, 15) }
    private var dlJob: Job? = null
    @Volatile private var initialized = false

    private fun modelDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, "onnx_models").apply { mkdirs() }

    private fun modelFile(ctx: Context): File = File(modelDir(ctx), MODEL_FILE)
    private fun vocabFile(ctx: Context): File = File(modelDir(ctx), VOCAB_FILE)

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        val f = modelFile(app)
        val ok = f.exists() && f.length() > 10_000_000L
        val custom = app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString("custom_url", "") ?: ""
        initialized = true
        _modelState.update {
            it.copy(
                isInstalled = ok,
                modelSizeBytes = if (ok) f.length() else 0L,
                customUrl = custom
            )
        }
    }

    fun isModelInstalled(ctx: Context): Boolean {
        if (!initialized) init(ctx)
        val f = modelFile(ctx)
        return f.exists() && f.length() > 10_000_000L
    }

    fun setCustomUrl(ctx: Context, url: String) {
        val clean = url.trim()
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString("custom_url", clean).apply()
        _modelState.update { it.copy(customUrl = clean) }
    }

    fun deleteModel(ctx: Context) {
        val app = ctx.applicationContext
        cancelDownload()
        runCatching { modelFile(app).delete() }
        runCatching { File(modelDir(app), "$MODEL_FILE.part").delete() }
        runCatching { vocabFile(app).delete() }
        _modelState.update {
            it.copy(isInstalled = false, modelSizeBytes = 0L, downloadProgress = 0f, lastError = null)
        }
    }

    fun cancelDownload() {
        dlJob?.cancel()
        dlJob = null
        _modelState.update { it.copy(isDownloading = false, downloadProgress = 0f) }
    }

    fun downloadModel(ctx: Context) {
        val app = ctx.applicationContext
        init(app)
        if (_modelState.value.isDownloading) return
        dlJob?.cancel()
        _modelState.update {
            it.copy(isDownloading = true, downloadProgress = 0f, downloadedBytes = 0L, totalBytes = 0L, lastError = null)
        }
        dlJob = dlScope.launch {
            val dir = modelDir(app)
            val dst = modelFile(app)
            val tmp = File(dir, "$MODEL_FILE.part")
            val custom = _modelState.value.customUrl.trim()
            val urls = buildList {
                if (custom.startsWith("http://", true) || custom.startsWith("https://", true)) add(custom)
                addAll(MODEL_URLS)
            }
            var lastErr = "Download failed"
            var success = false
            try {
                for (url in urls) {
                    ensureActive()
                    val r = tryDownloadSingle(url, tmp)
                    if (r.isSuccess) { success = true; break }
                    lastErr = r.exceptionOrNull()?.message?.take(120) ?: "HTTP error"
                }
                if (!success) error(lastErr)

                // Fetch vocab.json (fallback to standard wav2vec2 vocab)
                var vocabTxt: String? = null
                for (vu in VOCAB_URLS) {
                    vocabTxt = runCatching {
                        val req = Request.Builder().url(vu).header("User-Agent", "Resona/6.2").build()
                        dlClient.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) resp.body?.string()?.takeIf { it.trimStart().startsWith("{") } else null
                        }
                    }.getOrNull()
                    if (vocabTxt != null) break
                }
                vocabFile(app).writeText(vocabTxt ?: DEFAULT_W2V2_VOCAB, Charsets.UTF_8)

                if (dst.exists()) dst.delete()
                if (!tmp.renameTo(dst)) { tmp.copyTo(dst, overwrite = true); tmp.delete() }
                _modelState.update {
                    it.copy(
                        isInstalled = true,
                        modelSizeBytes = dst.length(),
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedBytes = dst.length(),
                        totalBytes = dst.length(),
                        lastError = null
                    )
                }
                val en = AppStrings.current().isEn
                AppToast.show(if (en) "Neural CTC model ready!" else "Нейросеть CTC готова к работе!")
            } catch (e: CancellationException) {
                runCatching { tmp.delete() }
                _modelState.update { it.copy(isDownloading = false, downloadProgress = 0f) }
                throw e
            } catch (e: Exception) {
                runCatching { tmp.delete() }
                val msg = e.message?.take(120) ?: lastErr
                _modelState.update { it.copy(isDownloading = false, downloadProgress = 0f, lastError = msg) }
                AppToast.show(msg, isError = true)
            }
        }
    }

    private suspend fun tryDownloadSingle(url: String, tmp: File): Result<Unit> = runCatching {
        runCatching { tmp.delete() }
        val req = Request.Builder().url(url).header("User-Agent", "Resona/6.2").build()
        dlClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val body = resp.body ?: error("Empty response")
            val total = body.contentLength().takeIf { it > 0L } ?: 95_000_000L
            val buf = ByteArray(65536)
            var readTotal = 0L
            var lastUiMs = 0L
            body.byteStream().use { ins ->
                FileOutputStream(tmp).use { fos ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = ins.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastUiMs >= 100L) {
                            lastUiMs = now
                            val p = (readTotal.toFloat() / total.toFloat()).coerceIn(0f, 0.99f)
                            _modelState.update { it.copy(downloadedBytes = readTotal, totalBytes = total, downloadProgress = p) }
                        }
                    }
                }
            }
            if (readTotal < 10_000_000L) error("Incomplete model ($readTotal B)")
        }
    }

    private class VocabInfo(
        val map: Map<String, Int>,
        val blankId: Int,
        val spaceId: Int,
        val upperCase: Boolean,
        val hasCyrillic: Boolean
    )

    private fun loadVocab(ctx: Context): VocabInfo {
        val raw = runCatching {
            val f = vocabFile(ctx)
            if (f.exists() && f.length() > 16L) f.readText(Charsets.UTF_8) else DEFAULT_W2V2_VOCAB
        }.getOrDefault(DEFAULT_W2V2_VOCAB)
        val obj = runCatching { JSONObject(raw) }.getOrElse { JSONObject(DEFAULT_W2V2_VOCAB) }
        val map = HashMap<String, Int>(obj.length())
        val keys = obj.keys()
        var hasCyr = false
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optInt(k, 0)
            if (k.length == 1 && k[0] in '\u0400'..'\u04FF') hasCyr = true
        }
        val blankId = map["<pad>"] ?: map["<blank>"] ?: map[""] ?: 0
        val spaceId = map["|"] ?: map[" "] ?: -1
        val upper = map.containsKey("E") && !map.containsKey("e")
        return VocabInfo(map, blankId, spaceId, upper, hasCyr)
    }

    private class PcmBuf(cap: Int = 160_000) {
        var data = FloatArray(cap)
        var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }
        fun trim(): FloatArray = if (size == data.size) data else data.copyOf(size)
    }

    private suspend fun decodeMono16k(ctx: Context, track: Track): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            if (track.uri.scheme == "file" && !track.uri.path.isNullOrBlank()) {
                extractor.setDataSource(track.uri.path!!)
            } else {
                extractor.setDataSource(ctx, track.uri, null)
            }
            var audioIdx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { audioIdx = i; fmt = f; break }
            }
            if (audioIdx < 0 || fmt == null) return null
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(audioIdx)

            var sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000) else 44100
            var ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1) else 2
            var enc = AudioFormat.ENCODING_PCM_16BIT

            val dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            dec.configure(fmt, null, null, 0)
            dec.start()

            val estSamples = ((track.durationMs.coerceIn(10_000L, 600_000L) / 1000.0) * TARGET_SR).toInt() + 16_000
            val out = PcmBuf(estSamples.coerceAtMost(10_000_000))

            var hpAlpha = 1.0 - exp(-2.0 * PI * 120.0 / sr)
            var lpAlpha = 1.0 - exp(-2.0 * PI * 7200.0 / sr)
            var step = sr.toDouble() / TARGET_SR.toDouble()
            var hpState = 0.0
            var lpState = 0.0
            var prevS = 0.0
            var inPos = 0.0
            var nextOut = 0.0
            var firstSample = true

            var shortBuf = ShortArray(0)
            var floatBuf = FloatArray(0)
            var byteBuf = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            val startedAt = System.currentTimeMillis()
            val inv16 = 1f / 32768f

            while (!outDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startedAt > 45_000L) break

                var fed = 0
                while (!inDone && fed < 4) {
                    val iIdx = dec.dequeueInputBuffer(0L)
                    if (iIdx < 0) break
                    val iBuf = dec.getInputBuffer(iIdx)
                    if (iBuf != null) {
                        val sz = extractor.readSampleData(iBuf, 0)
                        val pts = extractor.sampleTime
                        if (sz < 0 || pts > MAX_DECODE_US) {
                            dec.queueInputBuffer(iIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            dec.queueInputBuffer(iIdx, 0, sz, pts.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                    }
                    fed++
                }

                var drained = 0
                while (!outDone) {
                    val oIdx = dec.dequeueOutputBuffer(info, if (drained == 0) 2_000L else 0L)
                    when {
                        oIdx >= 0 -> {
                            drained++
                            val oBuf = dec.getOutputBuffer(oIdx)
                            if (oBuf != null && info.size > 0 && info.offset + info.size <= oBuf.capacity()) {
                                oBuf.position(info.offset)
                                oBuf.limit(info.offset + info.size)
                                oBuf.order(ByteOrder.LITTLE_ENDIAN)
                                val bps = when (enc) {
                                    AudioFormat.ENCODING_PCM_FLOAT, PCM_32_INT -> 4
                                    PCM_24_PACKED -> 3
                                    else -> 2
                                }
                                val frames = info.size / (bps * ch)
                                val tot = frames * ch
                                if (tot > 0) {
                                    when (enc) {
                                        AudioFormat.ENCODING_PCM_FLOAT -> {
                                            if (floatBuf.size < tot) floatBuf = FloatArray(tot)
                                            oBuf.asFloatBuffer().get(floatBuf, 0, tot)
                                        }
                                        PCM_24_PACKED -> {
                                            val nb = tot * 3
                                            if (byteBuf.size < nb) byteBuf = ByteArray(nb)
                                            oBuf.get(byteBuf, 0, nb)
                                        }
                                        PCM_32_INT -> {
                                            val nb = tot * 4
                                            if (byteBuf.size < nb) byteBuf = ByteArray(nb)
                                            oBuf.get(byteBuf, 0, nb)
                                        }
                                        else -> {
                                            if (shortBuf.size < tot) shortBuf = ShortArray(tot)
                                            oBuf.asShortBuffer().get(shortBuf, 0, tot)
                                        }
                                    }
                                    fun smp(idx: Int): Float = when (enc) {
                                        AudioFormat.ENCODING_PCM_FLOAT -> floatBuf[idx]
                                        PCM_24_PACKED -> {
                                            val bi = idx * 3
                                            val raw = (byteBuf[bi].toInt() and 0xFF) or
                                                ((byteBuf[bi + 1].toInt() and 0xFF) shl 8) or
                                                ((byteBuf[bi + 2].toInt() and 0xFF) shl 16)
                                            ((raw shl 8) shr 8) / 8388608f
                                        }
                                        PCM_32_INT -> {
                                            val bi = idx * 4
                                            val raw = (byteBuf[bi].toInt() and 0xFF) or
                                                ((byteBuf[bi + 1].toInt() and 0xFF) shl 8) or
                                                ((byteBuf[bi + 2].toInt() and 0xFF) shl 16) or
                                                ((byteBuf[bi + 3].toInt() and 0xFF) shl 24)
                                            (raw / 2147483648.0).toFloat()
                                        }
                                        else -> shortBuf[idx] * inv16
                                    }
                                    var f = 0
                                    while (f < frames) {
                                        val b = f * ch
                                        val sL = smp(b)
                                        val sR = if (ch >= 2) smp(b + 1) else sL
                                        val mid = (sL + sR) * 0.5
                                        hpState += hpAlpha * (mid - hpState)
                                        val hp = mid - hpState
                                        lpState += lpAlpha * (hp - lpState)
                                        val curS = lpState
                                        if (firstSample) {
                                            prevS = curS; firstSample = false
                                            out.add(curS.toFloat())
                                            nextOut = step
                                        } else {
                                            while (nextOut <= inPos) {
                                                val frac = (nextOut - (inPos - 1.0)).coerceIn(0.0, 1.0)
                                                out.add((prevS + (curS - prevS) * frac).toFloat())
                                                nextOut += step
                                            }
                                            prevS = curS
                                        }
                                        inPos += 1.0
                                        f++
                                    }
                                }
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            dec.releaseOutputBuffer(oIdx, false)
                            if (eos) outDone = true
                        }
                        oIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val of = dec.outputFormat
                            if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                                hpAlpha = 1.0 - exp(-2.0 * PI * 120.0 / sr)
                                lpAlpha = 1.0 - exp(-2.0 * PI * 7200.0 / sr)
                                step = sr.toDouble() / TARGET_SR.toDouble()
                            }
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            }
                        }
                        else -> break
                    }
                }
            }
            return if (out.size >= TARGET_SR * 2) out.trim() else null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private data class LineWindow(
        val lineIndices: List<Int>,
        val startMs: Long,
        val endMs: Long
    )

    suspend fun alignWithOnnx(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        onProgress: (Float) -> Unit
    ): TrackLyrics {
        val app = ctx.applicationContext
        val mFile = modelFile(app)
        require(mFile.exists() && mFile.length() > 10_000_000L) { "ONNX model not installed" }

        onProgress(0.03f)
        val pcm16k = decodeMono16k(app, track) ?: error("Could not decode audio")
        val audioDurMs = (pcm16k.size.toLong() * 1000L) / TARGET_SR
        val vocab = loadVocab(app)
        onProgress(0.14f)

        val lines = baseLyrics.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }

        val realIndices = lines.indices.filter { !lines[it].isInterlude && lines[it].text.isNotBlank() && lines[it].startMs >= 0L }
        if (realIndices.isEmpty()) return baseLyrics

        // Group consecutive lines into ~14-18s windows for fast & OOM-safe Transformer inference
        val windows = ArrayList<LineWindow>()
        var wLines = ArrayList<Int>()
        var wFirstStart = -1L
        var wLastEnd = -1L
        for (idx in realIndices) {
            val ln = lines[idx]
            val capEnd = nextRealStart[idx].takeIf { it > ln.startMs + 200L } ?: (ln.startMs + 6_500L)
            val estEnd = minOf(capEnd, ln.startMs + 10_000L)
            if (wLines.isEmpty()) {
                wLines.add(idx); wFirstStart = ln.startMs; wLastEnd = estEnd
            } else {
                val spanIfAdded = estEnd - wFirstStart
                val gap = ln.startMs - wLastEnd
                if (spanIfAdded <= 16_000L && gap <= 4_000L) {
                    wLines.add(idx); wLastEnd = maxOf(wLastEnd, estEnd)
                } else {
                    windows.add(LineWindow(wLines, (wFirstStart - 900L).coerceAtLeast(0L), (wLastEnd + 900L).coerceAtMost(audioDurMs)))
                    wLines = ArrayList<Int>().apply { add(idx) }
                    wFirstStart = ln.startMs; wLastEnd = estEnd
                }
            }
        }
        if (wLines.isNotEmpty()) {
            windows.add(LineWindow(wLines, (wFirstStart - 900L).coerceAtLeast(0L), (wLastEnd + 900L).coerceAtMost(audioDurMs)))
        }

        val outLines = lines.toMutableList()
        var hasSubWord = false
        val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(threads)
            opts.setInterOpNumThreads(1)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)

            env.createSession(mFile.absolutePath, opts).use { session ->
                val inputName = session.inputNames.firstOrNull() ?: "input_values"
                var prevAlignedEndMs = 0L

                windows.forEachIndexed { wIdx, win ->
                    currentCoroutineContext().ensureActive()
                    val sIdx = ((win.startMs * TARGET_SR) / 1000L).toInt().coerceIn(0, pcm16k.size - 1)
                    val eIdx = ((win.endMs * TARGET_SR) / 1000L).toInt().coerceIn(sIdx + 400, pcm16k.size)
                    val winLen = eIdx - sIdx
                    if (winLen < 800) return@forEachIndexed

                    val seg = FloatArray(winLen)
                    var sum = 0.0
                    for (i in 0 until winLen) {
                        val v = pcm16k[sIdx + i]
                        seg[i] = v; sum += v
                    }
                    val mean = sum / winLen
                    var varSum = 0.0
                    for (i in 0 until winLen) {
                        val d = seg[i] - mean
                        varSum += d * d
                    }
                    val invStd = (1.0 / sqrt(varSum / winLen + 1e-7)).toFloat()
                    val meanF = mean.toFloat()
                    for (i in 0 until winLen) seg[i] = (seg[i] - meanF) * invStd

                    val (tFrames, vocabSize, logProbs) = OnnxTensor.createTensor(
                        env, FloatBuffer.wrap(seg), longArrayOf(1L, winLen.toLong())
                    ).use { inTensor ->
                        session.run(mapOf(inputName to inTensor)).use { res ->
                            val outT = res[0] as OnnxTensor
                            val sh = outT.info.shape
                            val tDim = if (sh.size >= 3) sh[1].toInt() else sh[0].toInt()
                            val vDim = if (sh.size >= 3) sh[2].toInt() else sh[1].toInt()
                            val dup = outT.floatBuffer.duplicate()
                            dup.rewind()
                            val rawLogits = FloatArray(tDim * vDim)
                            dup.get(rawLogits)
                            computeLogSoftmax(rawLogits, tDim, vDim)
                            Triple(tDim, vDim, rawLogits)
                        }
                    }

                    val winDurMs = (winLen * 1000.0) / TARGET_SR.toDouble()
                    val msPerFrame = winDurMs / tFrames.coerceAtLeast(1)
                    val frameRms = computeFrameRms(pcm16k, sIdx, winLen, tFrames)

                    for (lIdx in win.lineIndices) {
                        val ln = lines[lIdx]
                        val nextSt = nextRealStart[lIdx]
                        val searchStartMs = minOf(
                            ln.startMs + 140L,
                            maxOf(win.startMs, maxOf(prevAlignedEndMs - 60L, ln.startMs - 550L))
                        ).coerceAtLeast(win.startMs)
                        val rawEndCap = if (nextSt > ln.startMs + 250L) nextSt + 300L else (ln.startMs + 9_500L)
                        val searchEndMs = minOf(win.endMs, rawEndCap, ln.startMs + 13_500L)
                            .coerceAtLeast(searchStartMs + 250L)

                        val f0 = ((searchStartMs - win.startMs) / msPerFrame).toInt().coerceIn(0, tFrames - 1)
                        val f1 = ((searchEndMs - win.startMs) / msPerFrame).toInt().coerceIn(f0 + 1, tFrames)

                        val syls = alignLineCtc(
                            text = ln.text,
                            lineStartMs = ln.startMs,
                            lineEndCapMs = minOf(win.endMs, if (nextSt > ln.startMs + 200L) nextSt else ln.startMs + 9_000L),
                            winStartMs = win.startMs,
                            msPerFrame = msPerFrame,
                            f0 = f0,
                            f1 = f1,
                            logProbs = logProbs,
                            vSize = vocabSize,
                            frameRms = frameRms,
                            vocab = vocab
                        )
                        if (syls.isNotEmpty()) {
                            if (syls.dropLast(1).any { !it.spaceAfter }) hasSubWord = true
                            val newStart = syls.first().startMs
                            val newEnd = syls.last().endMs.coerceAtLeast(newStart + 150L)
                            outLines[lIdx] = ln.copy(
                                startMs = minOf(ln.startMs, newStart),
                                endMs = maxOf(ln.endMs, newEnd),
                                syllables = syls
                            )
                            prevAlignedEndMs = newEnd
                        }
                    }

                    onProgress(0.14f + 0.84f * ((wIdx + 1).toFloat() / windows.size.coerceAtLeast(1)))
                }
            }
        }

        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = baseLyrics.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("CTC", true)) baseSrc else "$baseSrc · Neural CTC"
        return TrackLyrics(outLines, syncType, newSrc, baseLyrics.credits)
    }

    private fun computeLogSoftmax(arr: FloatArray, tFrames: Int, vSize: Int) {
        for (t in 0 until tFrames) {
            val off = t * vSize
            var maxV = Float.NEGATIVE_INFINITY
            for (v in 0 until vSize) {
                val x = arr[off + v]
                if (x > maxV) maxV = x
            }
            var sumExp = 0.0
            for (v in 0 until vSize) sumExp += exp((arr[off + v] - maxV).toDouble())
            val lse = maxV + ln(sumExp.coerceAtLeast(1e-12)).toFloat()
            for (v in 0 until vSize) arr[off + v] = arr[off + v] - lse
        }
    }

    private fun computeFrameRms(pcm: FloatArray, startIdx: Int, len: Int, tFrames: Int): FloatArray {
        val out = FloatArray(tFrames)
        var peak = 1e-4f
        for (t in 0 until tFrames) {
            val a = startIdx + (t.toLong() * len / tFrames).toInt()
            val b = (startIdx + ((t + 1).toLong() * len / tFrames).toInt()).coerceIn(a + 1, startIdx + len)
            var sq = 0.0
            for (i in a until b) { val x = pcm[i]; sq += x * x }
            val r = sqrt(sq / (b - a)).toFloat()
            out[t] = r
            if (r > peak) peak = r
        }
        val inv = 1f / peak
        for (t in 0 until tFrames) out[t] = (out[t] * inv).coerceIn(0f, 1f)
        return out
    }

    private data class SylUnit(val text: String, val spaceAfter: Boolean)

    private val DIACRITICS_RX = Regex("""\p{Mn}+""")

    private fun toModelString(raw: String, vocab: VocabInfo): String {
        val src = if (!vocab.hasCyrillic && raw.any { it in '\u0400'..'\u04FF' }) {
            buildString(raw.length * 2) {
                for (ch in raw) {
                    when (ch.lowercaseChar()) {
                        'а' -> append('a'); 'б' -> append('b'); 'в' -> append('v')
                        'г' -> append('g'); 'д' -> append('d'); 'е', 'э' -> append('e')
                        'ё' -> append("yo"); 'ж' -> append("zh"); 'з' -> append('z')
                        'и', 'й', 'ы' -> append('i'); 'к' -> append('k'); 'л' -> append('l')
                        'м' -> append('m'); 'н' -> append('n'); 'о' -> append('o')
                        'п' -> append('p'); 'р' -> append('r'); 'с' -> append('s')
                        'т' -> append('t'); 'у' -> append('u'); 'ф' -> append('f')
                        'х' -> append('h'); 'ц' -> append("ts"); 'ч' -> append("ch")
                        'ш', 'щ' -> append("sh"); 'ю' -> append("yu"); 'я' -> append("ya")
                        'ъ', 'ь' -> {}
                        else -> append(ch)
                    }
                }
            }
        } else raw
        val norm = DIACRITICS_RX.replace(Normalizer.normalize(src, Normalizer.Form.NFD), "")
            .replace('’', '\'')
        return if (vocab.upperCase) norm.uppercase(Locale.US) else norm.lowercase(Locale.US)
    }

    private fun alignLineCtc(
        text: String,
        lineStartMs: Long,
        lineEndCapMs: Long,
        winStartMs: Long,
        msPerFrame: Double,
        f0: Int,
        f1: Int,
        logProbs: FloatArray,
        vSize: Int,
        frameRms: FloatArray,
        vocab: VocabInfo
    ): List<LyricSyllable> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()

        val sylUnits = ArrayList<SylUnit>(words.size * 2)
        val charTokens = ArrayList<Int>(text.length + 12)
        val charSylIdx = ArrayList<Int>(text.length + 12)

        words.forEachIndexed { wIdx, word ->
            val parts = LyricsEditorCodec.splitWordAuto(word).ifEmpty { listOf(word) }
            parts.forEachIndexed { pIdx, part ->
                val isLastPart = pIdx == parts.lastIndex
                val isLastWord = wIdx == words.lastIndex
                val sIdx = sylUnits.size
                sylUnits.add(SylUnit(part, isLastPart && !isLastWord))
                val mapped = toModelString(part, vocab)
                for (ch in mapped) {
                    val tid = vocab.map[ch.toString()]
                    if (tid != null && tid in 0 until vSize && tid != vocab.blankId) {
                        charTokens.add(tid)
                        charSylIdx.add(sIdx)
                    }
                }
            }
            if (wIdx < words.lastIndex && vocab.spaceId in 0 until vSize) {
                charTokens.add(vocab.spaceId)
                charSylIdx.add(-1)
            }
        }

        val nSyl = sylUnits.size
        val cLen = charTokens.size
        val tLen = f1 - f0

        fun fallbackProportional(): List<LyricSyllable> {
            val span = (lineEndCapMs - lineStartMs).coerceIn(240L, 5500L)
            val totalChars = sylUnits.sumOf { it.text.length.coerceAtLeast(1) }.coerceAtLeast(1)
            var acc = 0
            return List(nSyl) { k ->
                val s = lineStartMs + (span * acc) / totalChars
                acc += sylUnits[k].text.length.coerceAtLeast(1)
                val e = if (k == nSyl - 1) (lineStartMs + span) else (lineStartMs + (span * acc) / totalChars)
                LyricSyllable(sylUnits[k].text, s, maxOf(s + 50L, e), sylUnits[k].spaceAfter)
            }
        }

        if (cLen == 0) return fallbackProportional()
        var repeats = 0
        for (i in 1 until cLen) if (charTokens[i] == charTokens[i - 1]) repeats++
        if (tLen <= cLen + repeats + 1 || cLen > 240) return fallbackProportional()

        // CTC Trellis: S = 2*C + 1 (even = blank, odd = character)
        val sCount = 2 * cLen + 1
        val stateTok = IntArray(sCount) { s -> if ((s and 1) == 0) vocab.blankId else charTokens[s ushr 1] }

        var prevDp = FloatArray(sCount) { -1e9f }
        var curDp = FloatArray(sCount) { -1e9f }
        val back = ShortArray(tLen * sCount)

        prevDp[0] = logProbs[f0 * vSize + vocab.blankId]
        prevDp[1] = logProbs[f0 * vSize + stateTok[1]]

        for (t in 1 until tLen) {
            val lpOff = (f0 + t) * vSize
            val bOff = t * sCount
            curDp.fill(-1e9f)

            for (s in 0 until sCount) {
                var best = prevDp[s]
                var bp = s
                if (s >= 1 && prevDp[s - 1] > best) {
                    best = prevDp[s - 1]; bp = s - 1
                }
                if (s >= 2 && (s and 1) == 1 && stateTok[s] != stateTok[s - 2] && prevDp[s - 2] > best) {
                    best = prevDp[s - 2]; bp = s - 2
                }
                curDp[s] = best + logProbs[lpOff + stateTok[s]]
                back[bOff + s] = bp.toShort()
            }
            val sw = prevDp; prevDp = curDp; curDp = sw
        }

        val endS = if (prevDp[sCount - 1] >= prevDp[sCount - 2]) sCount - 1 else sCount - 2
        if (prevDp[endS] < -1e8f) return fallbackProportional()

        val path = IntArray(tLen)
        var curS = endS
        for (t in tLen - 1 downTo 0) {
            path[t] = curS
            if (t > 0) curS = back[t * sCount + curS].toInt()
        }

        val sylFirstF = IntArray(nSyl) { -1 }
        val sylLastF = IntArray(nSyl) { -1 }
        for (t in 0 until tLen) {
            val s = path[t]
            if ((s and 1) == 1) {
                val k = charSylIdx[s ushr 1]
                if (k >= 0) {
                    if (sylFirstF[k] < 0) sylFirstF[k] = t
                    sylLastF[k] = t
                }
            }
        }

        // Fill any punctuation-only syllable without vocab tokens
        for (k in 0 until nSyl) {
            if (sylFirstF[k] < 0) {
                val p = (k - 1 downTo 0).firstOrNull { sylLastF[it] >= 0 }?.let { sylLastF[it] } ?: 0
                val nx = (k + 1 until nSyl).firstOrNull { sylFirstF[it] >= 0 }?.let { sylFirstF[it] } ?: p
                sylFirstF[k] = p; sylLastF[k] = maxOf(p, nx)
            }
        }

        // Compute vocal RMS reference for the sung span to accurately hold final sung vowels
        val sungLo = sylFirstF.minOrNull()?.coerceAtLeast(0) ?: 0
        val sungHi = sylLastF.maxOrNull()?.coerceAtMost(tLen - 1) ?: (tLen - 1)
        var linePeakRms = 0.12f
        for (t in sungLo..sungHi) {
            val r = frameRms[f0 + t]
            if (r > linePeakRms) linePeakRms = r
        }
        val tailThresh = linePeakRms * 0.28f

        val starts = LongArray(nSyl)
        val ends = LongArray(nSyl)
        for (k in 0 until nSyl) {
            // Slight 25 ms perceptual lead so highlight lands right on consonant attack
            val rawS = winStartMs + ((f0 + sylFirstF[k]) * msPerFrame).toLong() - 25L
            val minS = if (k == 0) maxOf(0L, winStartMs) else starts[k - 1] + 40L
            starts[k] = maxOf(minS, rawS)
        }

        for (k in 0 until nSyl) {
            val unit = sylUnits[k]
            val spikeEndF = sylLastF[k] + 1
            if (k < nSyl - 1) {
                val nextStartMs = starts[k + 1]
                if (!unit.spaceAfter) {
                    ends[k] = maxOf(starts[k] + 55L, nextStartMs)
                } else {
                    val gapMs = nextStartMs - (winStartMs + ((f0 + spikeEndF) * msPerFrame).toLong())
                    if (gapMs <= 340L) {
                        ends[k] = maxOf(starts[k] + 65L, nextStartMs - 15L)
                    } else {
                        var extF = spikeEndF
                        val maxExtF = minOf(sylFirstF[k + 1], spikeEndF + 45)
                        while (extF < maxExtF && frameRms[f0 + extF] >= tailThresh) extF++
                        val extMs = winStartMs + ((f0 + extF) * msPerFrame).toLong() + 45L
                        ends[k] = extMs.coerceIn(starts[k] + 75L, nextStartMs - 20L)
                    }
                }
            } else {
                var extF = spikeEndF
                val maxExtF = minOf(tLen, spikeEndF + 65)
                while (extF < maxExtF && frameRms[f0 + extF] >= tailThresh) extF++
                val extMs = winStartMs + ((f0 + extF) * msPerFrame).toLong() + 80L
                ends[k] = extMs.coerceIn(starts[k] + 110L, maxOf(starts[k] + 120L, lineEndCapMs))
            }
        }

        return List(nSyl) { k ->
            LyricSyllable(sylUnits[k].text, starts[k], maxOf(starts[k] + 50L, ends[k]), sylUnits[k].spaceAfter)
        }
    }
}
