package com.aidj.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

object LyricsForcedAligner {
    private const val CACHE_VER = 2
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L
    private const val FFT_N = 1024

    private val alignMutex = Mutex()
    private val _alignProgress = MutableStateFlow(0f)
    val alignProgress = _alignProgress.asStateFlow()
    private val memCache = LruCache<Long, Pair<String, TrackLyrics>>(12)
    private val hannWin = DoubleArray(FFT_N) { i -> 0.5 * (1.0 - cos(2.0 * PI * i / (FFT_N - 1))) }
    private val bitRev = IntArray(FFT_N).apply {
        for (i in 0 until FFT_N) {
            var x = i; var r = 0
            for (b in 0 until 10) { r = (r shl 1) or (x and 1); x = x ushr 1 }
            this[i] = r
        }
    }
    private val cosTab = DoubleArray(FFT_N / 2) { i -> cos(-2.0 * PI * i / FFT_N) }
    private val sinTab = DoubleArray(FFT_N / 2) { i -> sin(-2.0 * PI * i / FFT_N) }
    @Volatile var lastFallbackNote: String = ""
        private set

    private fun formatFallbackNote(ex: Throwable?): String {
        val raw = ex?.message?.trim().orEmpty()
        val en = AppStrings.current().isEn
        return when {
            "(503)" in raw -> if (en) "Gemini 503: busy" else "Gemini 503: перегружен"
            "(429)" in raw -> if (en) "Gemini 429: rate limit" else "Gemini 429: лимит"
            "(401)" in raw || "(403)" in raw -> if (en) "Gemini: bad key" else "Gemini: ошибка ключа"
            "(404)" in raw -> if (en) "Gemini 404: model" else "Gemini 404: нет модели"
            "(500)" in raw || "(502)" in raw || "(504)" in raw -> if (en) "Gemini server error" else "Ошибка сервера Gemini"
            else -> raw.take(64)
        }
    }

    fun cleanupLegacyOnnxAsync(ctx: Context) {
        val dir = File(ctx.applicationContext.filesDir, "onnx_models")
        if (!dir.exists()) return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            runCatching { dir.deleteRecursively() }
        }
    }

    fun trimMemory(aggressive: Boolean) {
        memCache.trimToSize(if (aggressive) 0 else 4)
    }

    private fun alignDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, "lyrics_aligned").apply { mkdirs() }

    private fun activeEngineTag(): String =
        if (GeminiAudioAligner.isConfigured()) "gem5" else "v$CACHE_VER"

    private fun alignFile(ctx: Context, trackId: Long, tag: String = activeEngineTag()): File =
        File(alignDir(ctx), "${trackId}_${tag}.json")

    fun getCached(ctx: Context, trackId: Long, expectedHash: String): TrackLyrics? {
        val tag = activeEngineTag()
        val memKey = "$tag:$expectedHash"
        memCache.get(trackId)?.let { (h, lyr) -> if (h == memKey) return lyr }
        val f = alignFile(ctx, trackId, tag)
        if (!f.exists() || f.length() < 16L) return null
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            val o = JSONObject(raw)
            if (o.optString("eng", "") != tag) return null
            if (o.optString("hash", "") != expectedHash) return null
            TrackLyrics.fromJson(raw)?.takeIf { it.hasLyrics && it.isRichSynced }
        }.getOrNull()?.also { memCache.put(trackId, memKey to it) }
    }

    fun invalidate(ctx: Context, trackId: Long) {
        memCache.remove(trackId)
        runCatching {
            val dir = alignDir(ctx)
            File(dir, "${trackId}_gem5.json").delete()
            File(dir, "${trackId}_gem4.json").delete()
            File(dir, "${trackId}_ctc3.json").delete()
            File(dir, "${trackId}_v$CACHE_VER.json").delete()
            File(dir, "${trackId}_v1.json").delete()
        }
    }

    fun cacheStats(ctx: Context): Pair<Int, Long> {
        val files = alignDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    fun clearAllCache(ctx: Context): Int {
        memCache.evictAll()
        var removed = 0
        alignDir(ctx).listFiles()?.forEach { f -> if (f.isFile && f.delete()) removed++ }
        return removed
    }

    private fun saveCache(ctx: Context, trackId: Long, tag: String, hash: String, lyrics: TrackLyrics) {
        runCatching {
            val dir = alignDir(ctx)
            File(dir, "${trackId}_v1.json").delete()
            File(dir, "${trackId}_ctc3.json").delete()
            File(dir, "${trackId}_gem4.json").delete()
            val f = alignFile(ctx, trackId, tag)
            val tmp = File(f.parentFile, f.name + ".tmp")
            val payload = lyrics.toJson().put("ver", CACHE_VER).put("eng", tag).put("hash", hash).toString()
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }

    suspend fun align(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        forceRefresh: Boolean = false
    ): Result<TrackLyrics> = withContext(Dispatchers.Default) {
        val app = ctx.applicationContext
        val hash = LyricsTranslator.contentHash(baseLyrics)
        if (!forceRefresh) {
            getCached(app, track.id, hash)?.let {
                lastFallbackNote = ""
                return@withContext Result.success(it)
            }
        } else {
            invalidate(app, track.id)
        }
        alignMutex.withLock {
            if (!forceRefresh) {
                getCached(app, track.id, hash)?.let {
                    lastFallbackNote = ""
                    return@withLock Result.success(it)
                }
            }
            val prevPrio = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            _alignProgress.value = 0.03f
            lastFallbackNote = ""
            try {
                var aligned: TrackLyrics? = null
                var usedTag = "v$CACHE_VER"
                if (GeminiAudioAligner.isConfigured()) {
                    val gRes = runCatching {
                        GeminiAudioAligner.alignWithGemini(app, track, baseLyrics) { p ->
                            _alignProgress.value = p.coerceIn(0f, 0.99f)
                        }
                    }
                    aligned = gRes.getOrNull()
                    if (aligned != null) {
                        usedTag = "gem5"
                    } else {
                        val ex = gRes.exceptionOrNull()
                        if (ex is CancellationException) throw ex
                        lastFallbackNote = formatFallbackNote(ex)
                        android.util.Log.w("ResonaAlign", "Gemini audio align fallback to DSP", ex)
                    }
                }
                if (aligned == null) {
                    _alignProgress.value = 0.30f
                    val feats = extractVocalFeatures(app, track)
                        ?: return@withLock Result.failure(IllegalStateException("Could not decode audio"))
                    _alignProgress.value = 0.80f
                    aligned = runHsmmAlignment(baseLyrics, feats)
                    usedTag = "v$CACHE_VER"
                }
                saveCache(app, track.id, usedTag, hash, aligned)
                memCache.put(track.id, "$usedTag:$hash" to aligned)
                _alignProgress.value = 1f
                Result.success(aligned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                _alignProgress.value = 0f
                if (prevPrio != null) runCatching { Process.setThreadPriority(prevPrio) }
            }
        }
    }

    private class VocalFeatures(
        val vocE: FloatArray,
        val vocGlobalProb: FloatArray,
        val onsetNorm: FloatArray,
        val sibNorm: FloatArray,
        val tonal: FloatArray,
        val center: FloatArray,
        val count: Int
    )

    private class FloatArr(cap: Int = 8192) {
        var data = FloatArray(cap)
        var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }
    }

    private fun runComplexFft(re: DoubleArray, im: DoubleArray) {
        var size = 2
        while (size <= FFT_N) {
            val half = size ushr 1
            val tabStep = FFT_N / size
            var i = 0
            while (i < FFT_N) {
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
    }

    private suspend fun extractVocalFeatures(ctx: Context, track: Track): VocalFeatures? {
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

            val vocEList = FloatArr(24_000)
            val sibList = FloatArr(24_000)
            val fluxList = FloatArr(24_000)
            val tonalList = FloatArr(24_000)
            val centerList = FloatArr(24_000)

            val ringL = FloatArray(FFT_N)
            val ringR = FloatArray(FFT_N)
            var ringPos = 0
            var hopCnt = 0
            var hopSamples = (sr / 100).coerceAtLeast(80)

            val fftRe = DoubleArray(FFT_N)
            val fftIm = DoubleArray(FFT_N)
            val prevVocLog = DoubleArray(FFT_N / 2)
            val prevBassLog = DoubleArray(FFT_N / 2)

            var bLowEnd = ((220.0 * FFT_N) / sr).toInt().coerceIn(2, 60)
            var bVocStart = ((260.0 * FFT_N) / sr).toInt().coerceIn(3, 120)
            var bToneEnd = ((2800.0 * FFT_N) / sr).toInt().coerceIn(bVocStart + 4, FFT_N / 2 - 2)
            var bVocEnd = ((3400.0 * FFT_N) / sr).toInt().coerceIn(bToneEnd, FFT_N / 2 - 2)
            var bSibStart = ((3600.0 * FFT_N) / sr).toInt().coerceIn(bVocEnd, FFT_N / 2 - 2)
            var bSibEnd = ((minOf(8200.0, sr * 0.45) * FFT_N) / sr).toInt().coerceIn(bSibStart + 1, FFT_N / 2 - 1)

            fun updateBins() {
                hopSamples = (sr / 100).coerceAtLeast(80)
                bLowEnd = ((220.0 * FFT_N) / sr).toInt().coerceIn(2, 60)
                bVocStart = ((260.0 * FFT_N) / sr).toInt().coerceIn(3, 120)
                bToneEnd = ((2800.0 * FFT_N) / sr).toInt().coerceIn(bVocStart + 4, FFT_N / 2 - 2)
                bVocEnd = ((3400.0 * FFT_N) / sr).toInt().coerceIn(bToneEnd, FFT_N / 2 - 2)
                bSibStart = ((3600.0 * FFT_N) / sr).toInt().coerceIn(bVocEnd, FFT_N / 2 - 2)
                bSibEnd = ((minOf(8200.0, sr * 0.45) * FFT_N) / sr).toInt().coerceIn(bSibStart + 1, FFT_N / 2 - 1)
            }

            fun analyzeStftFrame() {
                val invNorm = 2.0 / FFT_N
                val mask = FFT_N - 1
                for (i in 0 until FFT_N) {
                    val srcIdx = (ringPos + i) and mask
                    val j = bitRev[i]
                    val w = hannWin[i]
                    fftRe[j] = ringL[srcIdx] * w
                    fftIm[j] = ringR[srcIdx] * w
                }
                runComplexFft(fftRe, fftIm)

                var bassFlux = 0.0
                for (k in 1..bLowEnd) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2])
                    val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2])
                    val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val mMag = sqrt(mr * mr + mi * mi) * invNorm
                    val lg = ln(1.0 + 110.0 * mMag)
                    val d = lg - prevBassLog[k]
                    if (d > 0.0) bassFlux += d
                    prevBassLog[k] = lg
                }

                var vocPowSum = 0.0
                var sideVocSum = 0.0
                var vocFlux = 0.0
                var geoSum = 0.0
                var arithSum = 0.0
                var nTone = 0
                for (k in bVocStart..bVocEnd) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2])
                    val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2])
                    val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val srC = 0.5 * (lr - rr); val siC = 0.5 * (li - ri)
                    val mPow = (mr * mr + mi * mi) * invNorm * invNorm
                    val sPow = (srC * srC + siC * siC) * invNorm * invNorm
                    val wMask = mPow / (mPow + 1.85 * sPow + 1e-12)
                    val vMag = sqrt(mPow) * wMask
                    val vPow = vMag * vMag
                    vocPowSum += vPow
                    sideVocSum += sPow

                    val lg = ln(1.0 + 360.0 * vMag)
                    val d = lg - prevVocLog[k]
                    if (d > 0.0) vocFlux += d
                    prevVocLog[k] = lg

                    if (k <= bToneEnd) {
                        geoSum += ln(vPow + 1e-12)
                        arithSum += vPow
                        nTone++
                    }
                }

                var sibPowSum = 0.0
                for (k in bSibStart..bSibEnd) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2])
                    val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2])
                    val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val srC = 0.5 * (lr - rr); val siC = 0.5 * (li - ri)
                    val mPow = (mr * mr + mi * mi) * invNorm * invNorm
                    val sPow = (srC * srC + siC * siC) * invNorm * invNorm
                    val wMask = mPow / (mPow + 1.5 * sPow + 1e-12)
                    sibPowSum += mPow * wMask * wMask
                }

                val nVoc = (bVocEnd - bVocStart + 1).coerceAtLeast(1)
                val nSib = (bSibEnd - bSibStart + 1).coerceAtLeast(1)
                val nLow = bLowEnd.coerceAtLeast(1)
                val flatness = if (nTone > 0 && arithSum > 1e-11) {
                    (exp(geoSum / nTone) / (arithSum / nTone)).coerceIn(0.0, 1.0)
                } else 1.0
                val pureFlux = ((vocFlux / nVoc) - 0.30 * (bassFlux / nLow)).coerceAtLeast(0.0)

                vocEList.add(ln(1.0 + 180.0 * sqrt(vocPowSum / nVoc)).toFloat())
                sibList.add(ln(1.0 + 260.0 * sqrt(sibPowSum / nSib)).toFloat())
                fluxList.add(pureFlux.toFloat())
                tonalList.add((1.0 - flatness).toFloat())
                centerList.add((vocPowSum / (vocPowSum + sideVocSum * 0.9 + 1e-11)).toFloat())
            }

            var shortBuf = ShortArray(0)
            var floatBuf = FloatArray(0)
            var byteBuf = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            val startedAt = System.currentTimeMillis()
            val inv16 = 1f / 32768f

            while (!outDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startedAt > 55_000L) break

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
                                    fun sampleAt(idx: Int): Float = when (enc) {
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
                                    val rMask = FFT_N - 1
                                    var f = 0
                                    while (f < frames) {
                                        val b = f * ch
                                        val sL = sampleAt(b)
                                        val sR = if (ch >= 2) sampleAt(b + 1) else sL
                                        ringL[ringPos] = sL
                                        ringR[ringPos] = sR
                                        ringPos = (ringPos + 1) and rMask
                                        if (++hopCnt >= hopSamples) {
                                            hopCnt = 0
                                            analyzeStftFrame()
                                        }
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
                                updateBins()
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

            val n = vocEList.size
            if (n < 100) return null

            val smoothV = FloatArray(n)
            for (i in 0 until n) {
                val m2 = vocEList.data[(i - 2).coerceAtLeast(0)]
                val m1 = vocEList.data[(i - 1).coerceAtLeast(0)]
                val c = vocEList.data[i]
                val p1 = vocEList.data[(i + 1).coerceAtMost(n - 1)]
                val p2 = vocEList.data[(i + 2).coerceAtMost(n - 1)]
                smoothV[i] = 0.10f * m2 + 0.22f * m1 + 0.36f * c + 0.22f * p1 + 0.10f * p2
            }

            val sV = smoothV.copyOf().apply { sort() }
            val vLo = sV[(n * 0.22f).toInt().coerceIn(0, n - 1)]
            val vHi = sV[(n * 0.90f).toInt().coerceIn(0, n - 1)]
            val vSpan = (vHi - vLo).coerceAtLeast(0.08f)

            val sF = fluxList.data.copyOf(n).apply { sort() }
            val f96 = sF[(n * 0.96f).toInt().coerceIn(0, n - 1)].coerceAtLeast(0.02f)

            val sS = sibList.data.copyOf(n).apply { sort() }
            val sibLo = sS[(n * 0.30f).toInt().coerceIn(0, n - 1)]
            val sibHi = sS[(n * 0.96f).toInt().coerceIn(0, n - 1)]
            val sibSpan = (sibHi - sibLo).coerceAtLeast(0.05f)

            val gProb = FloatArray(n)
            val onsetN = FloatArray(n)
            val sibN = FloatArray(n)
            val ton = FloatArray(n)
            val cen = FloatArray(n)
            for (i in 0 until n) {
                val eNorm = ((smoothV[i] - vLo) / vSpan).coerceIn(0f, 1.15f)
                val tVal = tonalList.data[i].coerceIn(0f, 1f)
                val cVal = centerList.data[i].coerceIn(0f, 1f)
                val tFactor = 0.55f + 0.45f * ((tVal - 0.25f) / 0.65f).coerceIn(0f, 1f)
                val cFactor = 0.65f + 0.35f * cVal
                gProb[i] = (eNorm * tFactor * cFactor).coerceIn(0f, 1f)
                onsetN[i] = (fluxList.data[i] / f96).coerceIn(0f, 1.5f)
                sibN[i] = ((sibList.data[i] - sibLo) / sibSpan).coerceIn(0f, 1.4f)
                ton[i] = tVal
                cen[i] = cVal
            }
            return VocalFeatures(smoothV, gProb, onsetN, sibN, ton, cen, n)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private data class TokenSpec(
        val text: String,
        val spaceAfter: Boolean,
        val isWordStart: Boolean,
        val weight: Float,
        val hasPauseAfter: Boolean,
        val hasSibilant: Boolean,
        val isPlosiveStart: Boolean,
        val isStretchable: Boolean
    )

    private val SIB_CHARS = setOf(
        's', 'z', 'f', 'x', 'c', 'h',
        'с', 'з', 'ш', 'щ', 'ч', 'ц', 'ф', 'х', 'ж'
    )
    private val PLOSIVE_CHARS = setOf(
        'p', 't', 'k', 'b', 'd', 'g',
        'п', 'т', 'к', 'б', 'д', 'г'
    )
    private val VOCALIZATIONS = setOf(
        "oh", "ooh", "ah", "aah", "eh", "uh", "mm", "hmm", "yeah", "yea", "whoa", "woah", "hey", "la", "na", "da",
        "о", "оо", "а", "аа", "э", "у", "мм", "хм", "ла", "на", "да", "эй"
    )

    private fun tokenizeLine(text: String): List<TokenSpec> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<TokenSpec>(words.size * 2)
        val pauseChars = setOf(',', ';', ':', '.', '!', '?', '—', '–')
        words.forEachIndexed { wIdx, rawWord ->
            val parts = LyricsEditorCodec.splitWordAuto(rawWord).ifEmpty { listOf(rawWord) }
            parts.forEachIndexed { pIdx, part ->
                val isLastPart = pIdx == parts.lastIndex
                val isLastWord = wIdx == words.lastIndex
                var vowels = 0; var cons = 0; var sibs = 0
                var firstLetter = '\u0000'
                for (ch in part) {
                    if (ch.isLetter()) {
                        val lc = ch.lowercaseChar()
                        if (firstLetter == '\u0000') firstLetter = lc
                        if (LyricsEditorCodec.isVowel(ch)) vowels++ else cons++
                        if (lc in SIB_CHARS) sibs++
                    }
                }
                val lettersOnly = part.filter { it.isLetter() }.lowercase()
                val isVoc = lettersOnly in VOCALIZATIONS || (lettersOnly.length >= 2 && lettersOnly.all { LyricsEditorCodec.isVowel(it) })
                val hasPause = isLastPart && !isLastWord && part.lastOrNull() in pauseChars
                val stretch = (isLastWord && isLastPart) || hasPause || isVoc
                val w = 0.55f + 0.55f * vowels.coerceAtLeast(1) + 0.12f * cons +
                    (if (isLastWord && isLastPart) 0.40f else 0f) +
                    (if (isVoc) 0.35f else 0f)
                out.add(
                    TokenSpec(
                        text = part,
                        spaceAfter = isLastPart && !isLastWord,
                        isWordStart = pIdx == 0,
                        weight = w,
                        hasPauseAfter = hasPause,
                        hasSibilant = sibs > 0,
                        isPlosiveStart = firstLetter in PLOSIVE_CHARS,
                        isStretchable = stretch
                    )
                )
            }
        }
        return out
    }

    private fun estimateSongMsPerWeight(lines: List<LyricLine>, nextRealStart: LongArray): Float {
        val ratios = ArrayList<Float>(lines.size)
        for (i in lines.indices) {
            val ln = lines[i]
            if (ln.isInterlude || ln.text.isBlank() || ln.startMs < 0L) continue
            val nxt = nextRealStart[i]
            if (nxt <= ln.startMs + 800L) continue
            val span = nxt - ln.startMs
            if (span !in 1000L..8500L) continue
            val toks = tokenizeLine(ln.text)
            if (toks.size < 4) continue
            val wSum = toks.sumOf { it.weight.toDouble() }.toFloat()
            if (wSum >= 4f) ratios.add(span / wSum)
        }
        if (ratios.size < 3) return 155f
        ratios.sort()
        val q35 = ratios[(ratios.size * 0.35f).toInt().coerceIn(0, ratios.lastIndex)]
        return q35.coerceIn(105f, 235f)
    }

    private fun runHsmmAlignment(base: TrackLyrics, feats: VocalFeatures): TrackLyrics {
        val lines = base.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }
        val songMsPerW = estimateSongMsPerWeight(lines, nextRealStart)

        var hasSubWord = false
        val outLines = ArrayList<LyricLine>(lines.size)
        for (i in lines.indices) {
            val ln = lines[i]
            if (ln.isInterlude || ln.text.isBlank() || ln.startMs < 0L) {
                outLines.add(ln)
                continue
            }
            val toks = tokenizeLine(ln.text)
            if (toks.isEmpty()) {
                outLines.add(ln)
                continue
            }
            if (toks.dropLast(1).any { !it.spaceAfter }) hasSubWord = true

            val capEnd = nextRealStart[i].takeIf { it > ln.startMs + 200L } ?: (ln.startMs + 8_500L)
            val winEnd = minOf(capEnd, ln.startMs + 14_000L).coerceAtLeast(ln.startMs + 240L)
            val syls = alignLineHsmm(ln.startMs, winEnd, toks, feats, songMsPerW)
            val newEnd = syls.lastOrNull()?.endMs?.coerceAtLeast(ln.startMs + 150L) ?: winEnd
            outLines.add(ln.copy(endMs = maxOf(ln.endMs, newEnd), syllables = syls))
        }

        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = base.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("Align", true)) baseSrc else "$baseSrc · Forced Align"
        return TrackLyrics(outLines, syncType, newSrc, base.credits)
    }

    private fun proportionalSyllables(startMs: Long, endMs: Long, toks: List<TokenSpec>): List<LyricSyllable> {
        val span = (endMs - startMs).coerceAtLeast(120L)
        val totalW = toks.sumOf { it.weight.toDouble() }.coerceAtLeast(1.0)
        var acc = 0.0
        return List(toks.size) { k ->
            val s = startMs + ((acc / totalW) * span).toLong()
            acc += toks[k].weight
            val e = if (k == toks.lastIndex) endMs else (startMs + ((acc / totalW) * span).toLong())
            LyricSyllable(toks[k].text, s, maxOf(s + 50L, e), toks[k].spaceAfter)
        }
    }

    private fun alignLineHsmm(
        startMs: Long,
        endMs: Long,
        toks: List<TokenSpec>,
        feats: VocalFeatures,
        songMsPerW: Float
    ): List<LyricSyllable> {
        val m = toks.size
        if (m == 0) return emptyList()
        val f0 = (startMs / 10L).toInt().coerceIn(0, feats.count - 1)
        val f1 = (endMs / 10L).toInt().coerceIn(f0 + 1, feats.count)
        val len = f1 - f0
        if (m > 64 || len < m * 4 || len > 1450) {
            val cappedEnd = minOf(endMs, startMs + (toks.sumOf { it.weight.toDouble() } * songMsPerW * 1.4).toLong().coerceAtLeast(500L))
            return proportionalSyllables(startMs, cappedEnd, toks)
        }

        // Local + global hybrid vocal activity probability
        val locE = FloatArray(len) { j -> feats.vocE[f0 + j] }
        val sortedE = locE.copyOf().apply { sort() }
        val p18 = sortedE[(len * 0.18f).toInt().coerceIn(0, len - 1)]
        val p88 = sortedE[(len * 0.88f).toInt().coerceIn(0, len - 1)]
        val spanE = (p88 - p18).coerceAtLeast(0.08f)

        val pVoc = FloatArray(len)
        val pSil = FloatArray(len)
        val prefVoc = FloatArray(len + 1)
        val prefSil = FloatArray(len + 1)
        val prefSib = FloatArray(len + 1)
        var activeFrames = 0

        for (j in 0 until len) {
            val gIdx = f0 + j
            val locNorm = ((locE[j] - p18) / spanE).coerceIn(0f, 1.1f)
            val tFac = 0.55f + 0.45f * ((feats.tonal[gIdx] - 0.25f) / 0.65f).coerceIn(0f, 1f)
            val cFac = 0.65f + 0.35f * feats.center[gIdx]
            val locProb = (locNorm * tFac * cFac).coerceIn(0f, 1f)
            val v = (0.58f * locProb + 0.42f * feats.vocGlobalProb[gIdx]).coerceIn(0f, 1f)
            pVoc[j] = v
            pSil[j] = 1f - v
            if (v >= 0.38f) activeFrames++
            prefVoc[j + 1] = prefVoc[j] + v
            prefSil[j + 1] = prefSil[j] + (1f - v)
            prefSib[j + 1] = prefSib[j] + feats.sibNorm[gIdx]
        }

        val totalW = toks.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        val natFrames = (totalW * (songMsPerW / 10f)).coerceIn(m * 6f, len.toFloat())
        val estSung = (0.68f * natFrames + 0.32f * activeFrames.toFloat().coerceIn(m * 6f, len.toFloat()))
            .coerceIn(m * 6f, len.toFloat())

        val expD = FloatArray(m) { k -> (estSung * (toks[k].weight / totalW)).coerceIn(7f, 80f) }
        val minD = IntArray(m) { k -> (expD[k] * 0.42f).toInt().coerceIn(5, 16) }
        var sumMin = minD.sum()
        if (sumMin > len) {
            val sc = len.toFloat() / sumMin.toFloat()
            for (k in 0 until m) minD[k] = (minD[k] * sc).toInt().coerceAtLeast(2)
            sumMin = minD.sum()
            if (sumMin > len) return proportionalSyllables(startMs, endMs, toks)
        }
        val maxD = IntArray(m) { k ->
            val mult = if (toks[k].isStretchable) 3.8f else 2.5f
            val cap = if (toks[k].isStretchable) 220 else 105
            (expD[k] * mult).toInt().coerceIn(minD[k] + 8, minOf(len, cap))
        }

        val minRem = IntArray(m + 1)
        for (k in m - 1 downTo 0) minRem[k] = minRem[k + 1] + minD[k]

        val stride = len + 1
        var dpEnd = FloatArray(stride) { -1e9f }
        var nextDpEnd = FloatArray(stride) { -1e9f }
        val dpStart = FloatArray(stride) { -1e9f }
        val sylBack = ShortArray(m * stride) { -1 }
        val gapBack = ShortArray(m * stride) { -1 }

        // Step 0: optional leading silence/instrumental before first syllable
        val maxLead = minOf(85, (len - sumMin).coerceAtLeast(0))
        for (t0 in 0..maxLead) {
            dpStart[t0] = prefSil[t0] * 0.50f - prefVoc[t0] * 0.62f - t0 * 0.015f
            gapBack[t0] = 0
        }

        for (k in 0 until m) {
            if (k > 0) {
                dpStart.fill(-1e9f)
                val prevSp = toks[k - 1].spaceAfter
                val maxGap = if (!prevSp) 0 else if (toks[k - 1].hasPauseAfter) 125 else 55
                val gOff = k * stride
                val tLo = minRem[0] - minRem[k]
                val tHi = len - minRem[k]
                for (t in tLo..tHi) {
                    var best = dpEnd[t]
                    var bestPrev = t
                    if (maxGap > 0) {
                        val gMax = minOf(maxGap, t - tLo)
                        for (g in 3..gMax) {
                            val tp = t - g
                            val b = dpEnd[tp]
                            if (b < -1e8f) continue
                            val sc = b + (prefSil[t] - prefSil[tp]) * 0.52f -
                                (prefVoc[t] - prefVoc[tp]) * 0.62f - 1.15f - g * 0.012f
                            if (sc > best) { best = sc; bestPrev = tp }
                        }
                    }
                    dpStart[t] = best
                    gapBack[gOff + t] = bestPrev.toShort()
                }
            }

            nextDpEnd.fill(-1e9f)
            val sOff = k * stride
            val loD = minD[k]; val hiD = maxD[k]
            val eD = expD[k]
            val durCoeff = if (toks[k].isStretchable) 3.4f else 8.8f
            val onsetW = (if (k == 0) 2.2f else if (toks[k].isWordStart) 2.6f else 1.45f) *
                (if (toks[k].isPlosiveStart) 1.20f else 1.0f)
            val hasSib = toks[k].hasSibilant
            val tStartLo = minRem[0] - minRem[k]
            val tStartHi = len - minRem[k]
            val remAfter = minRem[k + 1]

            for (ts in tStartLo..tStartHi) {
                val baseSc = dpStart[ts]
                if (baseSc < -1e8f) continue
                val gIdx = (f0 + ts).coerceIn(0, feats.count - 1)
                val onsetSc = feats.onsetNorm[gIdx] * onsetW
                val teLo = (ts + loD).coerceAtMost(len - remAfter)
                val teHi = (ts + hiD).coerceAtMost(len - remAfter)
                for (te in teLo..teHi) {
                    val d = (te - ts).toFloat()
                    val vSum = prefVoc[te] - prefVoc[ts]
                    val sSum = prefSil[te] - prefSil[ts]
                    val emit = vSum * 0.55f - sSum * 0.35f
                    val sibSc = if (hasSib) ((prefSib[te] - prefSib[ts]) / d) * 2.1f else 0f
                    val r = ln((d / eD).coerceIn(0.18f, 5.5f))
                    val penCoeff = if (d > eD) durCoeff else 8.8f
                    val sc = baseSc + onsetSc + emit + sibSc - penCoeff * r * r
                    if (sc > nextDpEnd[te]) {
                        nextDpEnd[te] = sc
                        sylBack[sOff + te] = ts.toShort()
                    }
                }
            }
            val swap = dpEnd; dpEnd = nextDpEnd; nextDpEnd = swap
        }

        // Trailing instrumental / silence after final syllable
        var bestT = -1
        var bestFinal = -1e9f
        for (t in sumMin..len) {
            val b = dpEnd[t]
            if (b < -1e8f) continue
            val trailSil = prefSil[len] - prefSil[t]
            val trailVoc = prefVoc[len] - prefVoc[t]
            val sc = b + trailSil * 0.50f - trailVoc * 0.60f
            if (sc > bestFinal) { bestFinal = sc; bestT = t }
        }
        if (bestT < 0) {
            val cappedEnd = minOf(endMs, startMs + (estSung * 10f).toLong())
            return proportionalSyllables(startMs, cappedEnd, toks)
        }

        val starts = IntArray(m)
        val ends = IntArray(m)
        var curEnd = bestT
        for (k in m - 1 downTo 0) {
            val st = sylBack[k * stride + curEnd].toInt()
            if (st < 0) {
                val cappedEnd = minOf(endMs, startMs + (estSung * 10f).toLong())
                return proportionalSyllables(startMs, cappedEnd, toks)
            }
            starts[k] = st
            ends[k] = curEnd
            curEnd = if (k > 0) gapBack[k * stride + st].toInt() else 0
            if (curEnd < 0) {
                val cappedEnd = minOf(endMs, startMs + (estSung * 10f).toLong())
                return proportionalSyllables(startMs, cappedEnd, toks)
            }
        }

        return List(m) { k ->
            val sMs = startMs + starts[k] * 10L
            val eMs = maxOf(sMs + 60L, startMs + ends[k] * 10L)
            LyricSyllable(toks[k].text, sMs, eMs, toks[k].spaceAfter)
        }
    }
}
