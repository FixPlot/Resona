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
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

object LyricsForcedAligner {
    private const val CACHE_VER = 7
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L
    private const val FFT_N = 1024

    private val alignMutex = Mutex()
    private val _alignProgress = MutableStateFlow(0f)
    val alignProgress = _alignProgress.asStateFlow()
    private val _alignStatus = MutableStateFlow("")
    val alignStatus = _alignStatus.asStateFlow()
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
    private val ENGINE_TAG = "v$CACHE_VER"
    private val PC_ENGINE_TAG = "v${CACHE_VER}_pc"

    fun activeEngineTag(): String {
        val pl = PluginManager.findActivePlugin(ResonaPluginContract.CAP_LYRICS_ALIGN) ?: return ENGINE_TAG
        val sid = pl.id.filter { it.isLetterOrDigit() || it == '_' }.ifBlank { "plug" }
        val sver = pl.versionName.filter { it.isLetterOrDigit() || it == '_' }.ifBlank { "1" }
        val st = PluginManager.findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT)
        val stTag = if (st != null && PluginManager.isUseStemsForLyrics()) {
            val sm = PluginManager.getStemModel().filter { it.isLetterOrDigit() }.ifBlank { "fast" }
            "_st_${sm}"
        } else ""
        return "${ENGINE_TAG}_p_${sid}_${sver}${stTag}"
    }

    fun resultEngineLabel(lyrics: TrackLyrics): String {
        val src = lyrics.source
        val pref = if (src.contains("PC ·", ignoreCase = true) || src.contains("· PC", ignoreCase = true)) "PC · " else ""
        val core = when {
            src.contains("Neural Stem + Duet", ignoreCase = true) -> "Neural Stem + Duet"
            src.contains("Neural Stem", ignoreCase = true) -> "Neural Stem"
            src.contains("Neural Hybrid + Duet", ignoreCase = true) -> "Neural Hybrid + Duet"
            src.contains("Neural Hybrid", ignoreCase = true) -> "Neural Hybrid"
            src.contains("Neural CTC + Duet", ignoreCase = true) -> "Neural CTC + Duet"
            src.contains("Neural", ignoreCase = true) -> "Neural CTC"
            else -> "DSP"
        }
        val wh = if (src.contains("Whisper", ignoreCase = true)) " + Whisper" else ""
        val bg = if (src.contains("+ BG", ignoreCase = true)) " + BG" else ""
        return pref + core + wh + bg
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

    private fun alignFile(ctx: Context, trackId: Long, engTag: String = activeEngineTag()): File =
        File(alignDir(ctx), "${trackId}_${engTag}.json")

    fun clearMemoryCache() {
        memCache.evictAll()
    }

    fun getMemCached(trackId: Long, expectedHash: String): TrackLyrics? {
        val eng = activeEngineTag()
        val memKey = "$eng:$expectedHash"
        val pcKey = "$PC_ENGINE_TAG:$expectedHash"
        return memCache.get(trackId)?.takeIf { it.first == pcKey || it.first == memKey }?.second
    }

    private fun getCachedForEngine(ctx: Context, trackId: Long, expectedHash: String, eng: String): TrackLyrics? {
        val memKey = "$eng:$expectedHash"
        memCache.get(trackId)?.let { (h, lyr) -> if (h == memKey) return lyr }
        val f = alignFile(ctx, trackId, eng)
        if (!f.exists() || f.length() < 16L) return null
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            val o = JSONObject(raw)
            if (o.optString("eng", "") != eng) return null
            if (o.optString("hash", "") != expectedHash) return null
            TrackLyrics.fromJson(raw)?.takeIf { it.hasLyrics && it.isRichSynced }
        }.getOrNull()
    }

    fun getCached(ctx: Context, trackId: Long, expectedHash: String): TrackLyrics? {
        val eng = activeEngineTag()
        val memKey = "$eng:$expectedHash"
        val pcKey = "$PC_ENGINE_TAG:$expectedHash"
        memCache.get(trackId)?.let { (h, lyr) -> if (h == pcKey || h == memKey) return lyr }
        getCachedForEngine(ctx, trackId, expectedHash, PC_ENGINE_TAG)?.let {
            memCache.put(trackId, pcKey to it)
            return it
        }
        return getCachedForEngine(ctx, trackId, expectedHash, eng)?.also {
            memCache.put(trackId, memKey to it)
        }
    }

    fun invalidate(ctx: Context, trackId: Long) {
        memCache.remove(trackId)
        runCatching {
            val prefix = "${trackId}_"
            alignDir(ctx).listFiles { f -> f.isFile && f.name.startsWith(prefix) && f.name.endsWith(".json") }
                ?.forEach { it.delete() }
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

    private fun saveCache(ctx: Context, trackId: Long, hash: String, lyrics: TrackLyrics, engTag: String = ENGINE_TAG) {
        runCatching {
            val dir = alignDir(ctx)
            File(dir, "${trackId}_v1.json").delete()
            File(dir, "${trackId}_ctc3.json").delete()
            File(dir, "${trackId}_gem4.json").delete()
            File(dir, "${trackId}_gem5.json").delete()
            File(dir, "${trackId}_v6.json").delete()
            File(dir, "${trackId}_v5.json").delete()
            File(dir, "${trackId}_v4.json").delete()
            File(dir, "${trackId}_v3.json").delete()
            File(dir, "${trackId}_v2.json").delete()
            val f = alignFile(ctx, trackId, engTag)
            val tmp = File(f.parentFile, f.name + ".tmp")
            val payload = lyrics.toJson().put("ver", CACHE_VER).put("eng", engTag).put("hash", hash).toString()
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }

    suspend fun transcribeOnPc(
        ctx: Context,
        track: Track
    ): Result<TrackLyrics> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        if (!PhoneConnectManager.isPcOffloadAvailable()) {
            val en = AppStrings.current().isEn
            return@withContext Result.failure(IllegalStateException(if (en) "Resona PC is not connected" else "Resona на ПК не подключена"))
        }
        alignMutex.withLock {
            _alignProgress.value = 0.04f
            val en0 = AppStrings.current().isEn
            _alignStatus.value = if (en0) "PC · Connecting..." else "ПК · Подключение..."
            try {
                val res = PhoneConnectManager.requestPcTranscribe(
                    ctx = app,
                    track = track,
                    onStage = { stg ->
                        val isEn = AppStrings.current().isEn
                        _alignStatus.value = when (stg) {
                            "connecting" -> if (isEn) "PC · Connecting..." else "ПК · Подключение..."
                            "uploading" -> if (isEn) "PC · Uploading track..." else "ПК · Отправка трека..."
                            "fetching_audio" -> if (isEn) "PC · Fetching audio..." else "ПК · Загрузка трека..."
                            "downloading_models" -> if (isEn) "PC · Downloading AI models..." else "ПК · Скачивание моделей..."
                            "downloading_whisper" -> if (isEn) "PC · Downloading Whisper (~580 MB)..." else "ПК · Скачивание Whisper (~580 МБ)..."
                            "stems_hq" -> if (isEn) "PC · Isolating vocals (HQ)..." else "ПК · Вокал (HQ)..."
                            "stems_fast", "stems" -> if (isEn) "PC · Isolating vocals..." else "ПК · Выделение вокала..."
                            "whisper" -> if (isEn) "PC · Whisper transcription..." else "ПК · Распознавание (Whisper)..."
                            "align" -> if (isEn) "PC · Aligning syllables..." else "ПК · Слоги (CTC)..."
                            "duet_bg" -> if (isEn) "PC · Duet & BG vocals..." else "ПК · Дуэт и БВ..."
                            else -> if (isEn) "PC · Processing..." else "ПК · Обработка..."
                        }
                    }
                ) { p -> _alignProgress.value = p.coerceIn(0.04f, 0.98f) }
                val lyr = res.getOrNull()
                    ?: return@withLock Result.failure(res.exceptionOrNull() ?: IllegalStateException("Whisper failed"))
                invalidate(app, track.id)
                LyricsLoader.saveGeneratedLyrics(app, track.id, lyr)
                _alignProgress.value = 1f
                Result.success(lyr)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                _alignProgress.value = 0f
                _alignStatus.value = ""
            }
        }
    }

    suspend fun align(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        forceRefresh: Boolean = false
    ): Result<TrackLyrics> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val hash = LyricsTranslator.contentHash(baseLyrics)
        if (!forceRefresh) {
            getCached(app, track.id, hash)?.let {
                return@withContext Result.success(it)
            }
        } else {
            invalidate(app, track.id)
        }
        alignMutex.withLock {
            if (!forceRefresh) {
                getCached(app, track.id, hash)?.let {
                    return@withLock Result.success(it)
                }
            }
            _alignProgress.value = 0.06f
            try {
                if (PhoneConnectManager.isPcOffloadAvailable()) {
                    val en = AppStrings.current().isEn
                    _alignStatus.value = if (en) "PC · Connecting..." else "ПК · Подключение..."
                    var dlToastShown = false
                    val pcRes = PhoneConnectManager.requestPcLyricsAlign(
                        ctx = app,
                        track = track,
                        baseLyrics = baseLyrics,
                        useStems = true,
                        stemModel = "hq",
                        onStage = { stg ->
                            val isEn = AppStrings.current().isEn
                            _alignStatus.value = when (stg) {
                                "connecting" -> if (isEn) "PC · Connecting..." else "ПК · Подключение..."
                                "uploading" -> if (isEn) "PC · Uploading track..." else "ПК · Отправка трека..."
                                "fetching_audio" -> if (isEn) "PC · Fetching audio..." else "ПК · Загрузка трека..."
                                "downloading_models" -> if (isEn) "PC · Downloading AI models..." else "ПК · Скачивание моделей..."
                                "stems_hq" -> if (isEn) "PC · Isolating vocals (HQ)..." else "ПК · Вокал (HQ)..."
                                "stems_fast", "stems" -> if (isEn) "PC · Isolating vocals..." else "ПК · Выделение вокала..."
                                "decoding" -> if (isEn) "PC · Decoding audio..." else "ПК · Декодирование..."
                                "align" -> if (isEn) "PC · Aligning syllables..." else "ПК · Слоги (CTC)..."
                                "downloading_whisper" -> if (isEn) "PC · Downloading Whisper (~580 MB)..." else "ПК · Скачивание Whisper (~580 МБ)..."
                                "whisper" -> if (isEn) "PC · Whisper transcription..." else "ПК · Распознавание (Whisper)..."
                                "whisper_gaps" -> if (isEn) "PC · Filling gaps (Whisper)..." else "ПК · Поиск пропусков (Whisper)..."
                                "duet_bg" -> if (isEn) "PC · Duet & BG vocals..." else "ПК · Дуэт и БВ..."
                                else -> if (isEn) "PC · Processing..." else "ПК · Обработка..."
                            }
                            if (stg == "downloading_models" && !dlToastShown) {
                                dlToastShown = true
                                AppToast.show(
                                    if (isEn) "PC is downloading AI models (first time)..."
                                    else "ПК скачивает нейросети (один раз)...",
                                    durationMs = 3500L
                                )
                            }
                        }
                    ) { p -> _alignProgress.value = p.coerceIn(0.06f, 0.98f) }
                    val pcAligned = pcRes.getOrNull()
                    if (pcAligned != null) {
                        saveCache(app, track.id, hash, pcAligned, PC_ENGINE_TAG)
                        memCache.put(track.id, "$PC_ENGINE_TAG:$hash" to pcAligned)
                        _alignProgress.value = 1f
                        return@withLock Result.success(pcAligned)
                    } else {
                        val reason = pcRes.exceptionOrNull()?.message?.take(60).orEmpty()
                        val en = AppStrings.current().isEn
                        AppToast.show(
                            if (en) "PC Offload failed ($reason) · running on phone"
                            else "Сбой ПК-оффлоада ($reason) · считаю на телефоне",
                            isError = true
                        )
                    }
                }
                val hasPlugin = PluginManager.findActivePlugin(ResonaPluginContract.CAP_LYRICS_ALIGN) != null
                if (hasPlugin) {
                    val isUnsynced = baseLyrics.syncType == LyricSyncType.UNSYNCED
                    val hasStemPlugin = PluginManager.findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT) != null &&
                        PluginManager.isUseStemsForLyrics()
                    var isolatedVocalUri: android.net.Uri? = null
                    if (hasStemPlugin) {
                        _alignStatus.value = if (AppStrings.current().isEn) "Phone · Isolating vocals..." else "Телефон · Вокал..."
                        val stRes = PluginManager.requestStemSeparation(
                            ctx = app, track = track,
                            wantVocals = true, wantInst = true, vocalsOnly16k = false
                        ) { sp -> _alignProgress.value = (0.06f + sp * 0.44f).coerceIn(0.06f, 0.50f) }
                        val stOk = stRes?.getOrNull()
                        if (stOk?.vocalsUri != null) {
                            isolatedVocalUri = stOk.vocalsUri
                        } else if (stRes != null && stRes.isFailure) {
                            val r = stRes.exceptionOrNull()?.message?.take(60).orEmpty()
                            val en = AppStrings.current().isEn
                            AppToast.show(if (en) "Stem Engine error ($r) · raw mix" else "Сбой Stem Engine ($r) · обычный микс", isError = true)
                        }
                    }
                    val useStem = isolatedVocalUri != null
                    var dspGuide: TrackLyrics? = null
                    if (!isUnsynced) {
                        dspGuide = if (!forceRefresh && !useStem) getCachedForEngine(app, track.id, hash, ENGINE_TAG) else null
                        if (dspGuide == null) {
                            _alignProgress.value = if (useStem) 0.53f else 0.10f
                            val guideFeats = extractVocalFeatures(app, track, isolatedVocalUri)
                            if (guideFeats != null) {
                                _alignProgress.value = if (useStem) 0.60f else 0.22f
                                dspGuide = runHsmmAlignment(track, baseLyrics, guideFeats)
                                if (!useStem) saveCache(app, track.id, hash, dspGuide, ENGINE_TAG)
                            }
                        }
                    }
                    val pStart = when {
                        useStem && isUnsynced -> 0.52f
                        useStem -> 0.62f
                        isUnsynced -> 0.08f
                        else -> 0.25f
                    }
                    val pEnd = if (isUnsynced) 0.84f else 0.96f
                    _alignStatus.value = if (AppStrings.current().isEn) "Phone · Neural syllables..." else "Телефон · Слоги (CTC)..."
                    val pluginInput = dspGuide ?: baseLyrics
                    val pluginRes = PluginManager.requestLyricsAlignment(
                        ctx = app, track = track, baseLyrics = pluginInput,
                        audioUriOverride = isolatedVocalUri, isIsolatedVocal = useStem
                    ) { p ->
                        _alignProgress.value = (pStart + p * (pEnd - pStart)).coerceIn(pStart, pEnd)
                    }
                    if (pluginRes != null) {
                        val pluginAligned = pluginRes.getOrNull()
                        if (pluginAligned != null) {
                            var finalLyrics = pluginAligned
                            if (isUnsynced) {
                                _alignProgress.value = 0.86f
                                val uFeats = extractVocalFeatures(app, track, isolatedVocalUri)
                                if (uFeats != null) {
                                    _alignProgress.value = 0.94f
                                    finalLyrics = refineUnsyncedWithHsmm(track, pluginAligned, uFeats)
                                }
                            }
                            val pEng = activeEngineTag()
                            saveCache(app, track.id, hash, finalLyrics, pEng)
                            memCache.put(track.id, "$pEng:$hash" to finalLyrics)
                            _alignProgress.value = 1f
                            return@withLock Result.success(finalLyrics)
                        } else {
                            val reason = pluginRes.exceptionOrNull()?.message?.take(70).orEmpty()
                            if (isUnsynced) {
                                return@withLock Result.failure(IllegalStateException(reason.ifBlank { "Plugin alignment failed" }))
                            }
                            val en = AppStrings.current().isEn
                            AppToast.show(
                                if (en) "Plugin error ($reason) · using DSP" else "Сбой плагина ($reason) · откат на DSP",
                                isError = true
                            )
                            if (dspGuide != null) {
                                memCache.put(track.id, "$ENGINE_TAG:$hash" to dspGuide)
                                _alignProgress.value = 1f
                                return@withLock Result.success(dspGuide)
                            }
                        }
                    }
                }
                if (baseLyrics.syncType == LyricSyncType.UNSYNCED) {
                    val en = AppStrings.current().isEn
                    return@withLock Result.failure(IllegalStateException(
                        if (en) "Unsynced lyrics require an active neural plugin"
                        else "Для обычного текста нужен активный нейро-плагин"
                    ))
                }
                _alignStatus.value = if (AppStrings.current().isEn) "DSP alignment..." else "DSP-синхронизация..."
                val feats = extractVocalFeatures(app, track)
                    ?: return@withLock Result.failure(IllegalStateException("Could not decode audio"))
                _alignProgress.value = 0.78f
                val aligned = runHsmmAlignment(track, baseLyrics, feats)
                saveCache(app, track.id, hash, aligned, ENGINE_TAG)
                memCache.put(track.id, "$ENGINE_TAG:$hash" to aligned)
                _alignProgress.value = 1f
                Result.success(aligned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                _alignProgress.value = 0f
                _alignStatus.value = ""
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
        val melNorm: FloatArray,
        val pitchHz: FloatArray,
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

    private fun median5(a0: Float, a1: Float, a2: Float, a3: Float, a4: Float): Float {
        var x0 = a0; var x1 = a1; var x2 = a2; var x3 = a3; var t: Float
        if (x0 > x1) { t = x0; x0 = x1; x1 = t }
        if (x2 > x3) { t = x2; x2 = x3; x3 = t }
        if (x0 > x2) { t = x0; x0 = x2; x2 = t; t = x1; x1 = x3; x3 = t }
        x0 = a4
        if (x0 > x1) { t = x0; x0 = x1; x1 = t }
        if (x0 > x2) { t = x0; x0 = x2; x2 = t; t = x1; x1 = x3; x3 = t }
        return if (x1 < x2) x1 else x2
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

    private suspend fun extractVocalFeatures(ctx: Context, track: Track, uriOverride: android.net.Uri? = null): VocalFeatures? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val srcUri = uriOverride ?: track.uri
            if (srcUri.scheme == "file" && !srcUri.path.isNullOrBlank()) {
                extractor.setDataSource(srcUri.path!!)
            } else {
                extractor.setDataSource(ctx, srcUri, null)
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
            val harmList = FloatArr(24_000)
            val pitchList = FloatArr(24_000)
            val melRawList = FloatArr(24_000 * 12)

            val ringL = FloatArray(FFT_N)
            val ringR = FloatArray(FFT_N)
            var ringPos = 0; var hopCnt = 0
            var hopSamples = (sr / 100).coerceAtLeast(80)

            val fftRe = DoubleArray(FFT_N)
            val fftIm = DoubleArray(FFT_N)
            val prevVocLog = DoubleArray(FFT_N / 2)
            val prevBassLog = DoubleArray(FFT_N / 2)
            val vocBinPow = DoubleArray(FFT_N / 2)
            val bMelEdges = IntArray(13)

            var bLowEnd = 5; var bVocStart = 6; var bToneEnd = 65
            var bVocEnd = 79; var bSibStart = 83; var bSibEnd = 190

            fun updateBins() {
                hopSamples = (sr / 100).coerceAtLeast(80)
                bLowEnd = ((220.0 * FFT_N) / sr).toInt().coerceIn(2, 60)
                bVocStart = ((240.0 * FFT_N) / sr).toInt().coerceIn(3, 120)
                bToneEnd = ((2800.0 * FFT_N) / sr).toInt().coerceIn(bVocStart + 4, FFT_N / 2 - 2)
                bVocEnd = ((3600.0 * FFT_N) / sr).toInt().coerceIn(bToneEnd, FFT_N / 2 - 2)
                bSibStart = ((3700.0 * FFT_N) / sr).toInt().coerceIn(bVocEnd, FFT_N / 2 - 2)
                bSibEnd = ((minOf(8200.0, sr * 0.45) * FFT_N) / sr).toInt().coerceIn(bSibStart + 1, FFT_N / 2 - 1)
                val mLo = ln(1.0 + 240.0 / 700.0); val mHi = ln(1.0 + 3600.0 / 700.0)
                for (b in 0..12) {
                    val hz = 700.0 * (exp(mLo + (mHi - mLo) * (b / 12.0)) - 1.0)
                    bMelEdges[b] = ((hz * FFT_N) / sr).toInt().coerceIn(bVocStart, bVocEnd)
                }
            }
            updateBins()

            fun analyzeStftFrame() {
                val invNorm = 2.0 / FFT_N; val mask = FFT_N - 1
                for (i in 0 until FFT_N) {
                    val si = (ringPos + i) and mask; val j = bitRev[i]; val w = hannWin[i]
                    fftRe[j] = ringL[si] * w; fftIm[j] = ringR[si] * w
                }
                runComplexFft(fftRe, fftIm)

                var bassFlux = 0.0
                for (k in 1..bLowEnd) {
                    val k2 = FFT_N - k
                    val mr = 0.25 * (fftRe[k] + fftRe[k2] + fftIm[k] + fftIm[k2])
                    val mi = 0.25 * (fftIm[k] - fftIm[k2] + fftRe[k2] - fftRe[k])
                    val lg = ln(1.0 + 110.0 * sqrt(mr * mr + mi * mi) * invNorm)
                    val d = lg - prevBassLog[k]; if (d > 0.0) bassFlux += d; prevBassLog[k] = lg
                }

                for (k in 2 until bVocStart) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2]); val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2]); val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val srC = 0.5 * (lr - rr); val siC = 0.5 * (li - ri)
                    val mPow = (mr * mr + mi * mi) * invNorm * invNorm
                    val sPow = (srC * srC + siC * siC) * invNorm * invNorm
                    val vM = sqrt(mPow) * (mPow / (mPow + 1.85 * sPow + 1e-12))
                    vocBinPow[k] = vM * vM
                }
                var vocPowSum = 0.0; var sideVocSum = 0.0; var vocFlux = 0.0
                var geoSum = 0.0; var arithSum = 0.0; var nTone = 0
                for (k in bVocStart..bVocEnd) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2]); val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2]); val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val srC = 0.5 * (lr - rr); val siC = 0.5 * (li - ri)
                    val mPow = (mr * mr + mi * mi) * invNorm * invNorm
                    val sPow = (srC * srC + siC * siC) * invNorm * invNorm
                    val vMag = sqrt(mPow) * (mPow / (mPow + 1.85 * sPow + 1e-12))
                    val vPow = vMag * vMag
                    vocBinPow[k] = vPow; vocPowSum += vPow; sideVocSum += sPow
                    val lg = ln(1.0 + 360.0 * vMag)
                    val d = lg - prevVocLog[k]; if (d > 0.0) vocFlux += d; prevVocLog[k] = lg
                    if (k <= bToneEnd) { geoSum += ln(vPow + 1e-12); arithSum += vPow; nTone++ }
                }

                for (b in 0 until 12) {
                    val kLo = bMelEdges[b]; val kHi = maxOf(kLo, bMelEdges[b + 1])
                    var bSum = 0.0; for (k in kLo..kHi) bSum += vocBinPow[k]
                    melRawList.add(ln(1.0 + 320.0 * sqrt(bSum / (kHi - kLo + 1).coerceAtLeast(1))).toFloat())
                }

                val k0Min = maxOf(2, ((105.0 * FFT_N) / sr).toInt())
                val k0Max = minOf((bVocEnd - 1) / 3, ((480.0 * FFT_N) / sr).toInt())
                var harmRatio = 0.5; var bestK0 = 0
                if (k0Max >= k0Min && vocPowSum > 1e-11) {
                    var bestH = 0.0
                    for (k0 in k0Min..k0Max) {
                        var hSum = 0.0
                        for (h in 1..4) {
                            val hk = h * k0
                            if (hk in 2 until bVocEnd) {
                                val hw = if (h == 1) 0.72 else 1.0
                                hSum += hw * maxOf(vocBinPow[hk - 1], vocBinPow[hk], vocBinPow[hk + 1])
                            }
                        }
                        if (hSum > bestH) { bestH = hSum; bestK0 = k0 }
                    }
                    harmRatio = (bestH / (vocPowSum + 1e-12)).coerceIn(0.0, 1.0)
                }

                var sibPowSum = 0.0
                for (k in bSibStart..bSibEnd) {
                    val k2 = FFT_N - k
                    val lr = 0.5 * (fftRe[k] + fftRe[k2]); val li = 0.5 * (fftIm[k] - fftIm[k2])
                    val rr = 0.5 * (fftIm[k] + fftIm[k2]); val ri = 0.5 * (fftRe[k2] - fftRe[k])
                    val mr = 0.5 * (lr + rr); val mi = 0.5 * (li + ri)
                    val srC = 0.5 * (lr - rr); val siC = 0.5 * (li - ri)
                    val mPow = (mr * mr + mi * mi) * invNorm * invNorm
                    val sPow = (srC * srC + siC * siC) * invNorm * invNorm
                    val wM = mPow / (mPow + 1.5 * sPow + 1e-12)
                    sibPowSum += mPow * wM * wM
                }

                val nVoc = (bVocEnd - bVocStart + 1).coerceAtLeast(1)
                val nSib = (bSibEnd - bSibStart + 1).coerceAtLeast(1)
                val flat = if (nTone > 0 && arithSum > 1e-11) (exp(geoSum / nTone) / (arithSum / nTone)).coerceIn(0.0, 1.0) else 1.0
                val pFlux = ((vocFlux / nVoc) - 0.30 * (bassFlux / bLowEnd.coerceAtLeast(1))).coerceAtLeast(0.0)
                vocEList.add(ln(1.0 + 180.0 * sqrt(vocPowSum / nVoc)).toFloat())
                sibList.add(ln(1.0 + 260.0 * sqrt(sibPowSum / nSib)).toFloat())
                fluxList.add(pFlux.toFloat()); tonalList.add((1.0 - flat).toFloat())
                centerList.add((vocPowSum / (vocPowSum + sideVocSum * 0.9 + 1e-11)).toFloat())
                harmList.add(harmRatio.toFloat())
                pitchList.add(if (bestK0 > 0 && harmRatio > 0.22) (bestK0 * sr.toFloat() / FFT_N) else 0f)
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

            val melRaw = melRawList.data
            val melNorm = FloatArray(n * 12)
            val hpssBoost = FloatArray(n)
            val tmp12 = FloatArray(12)
            for (i in 0 until n) {
                val base = i * 12
                val i0 = (i - 2).coerceAtLeast(0) * 12; val i1m = (i - 1).coerceAtLeast(0) * 12
                val i3 = (i + 1).coerceAtMost(n - 1) * 12; val i4 = (i + 2).coerceAtMost(n - 1) * 12
                for (b in 0 until 12) tmp12[b] = melRaw[base + b]
                tmp12.sort()
                val perc = (tmp12[5] + tmp12[6]) * 0.5f
                var sq = 0f; var hSum = 0f; var rSum = 0f
                for (b in 0 until 12) {
                    val rv = melRaw[base + b]
                    val hv = median5(melRaw[i0 + b], melRaw[i1m + b], rv, melRaw[i3 + b], melRaw[i4 + b])
                    val clean = rv * ((hv * hv) / (hv * hv + 0.85f * perc * perc + 1e-6f))
                    melNorm[base + b] = clean; sq += clean * clean; hSum += clean; rSum += rv
                }
                hpssBoost[i] = if (rSum > 1e-4f) (hSum / rSum).coerceIn(0.25f, 1f) else 1f
                val invL2 = 1f / (sqrt(sq) + 0.25f)
                for (b in 0 until 12) melNorm[base + b] *= invL2
            }

            val gProb = FloatArray(n); val sibN = FloatArray(n)
            val ton = FloatArray(n); val cen = FloatArray(n)
            for (i in 0 until n) {
                val eN = ((smoothV[i] - vLo) / vSpan).coerceIn(0f, 1.15f)
                val tv = tonalList.data[i].coerceIn(0f, 1f)
                val cv = centerList.data[i].coerceIn(0f, 1f)
                val hv = harmList.data[i].coerceIn(0f, 1f)
                val tF = 0.55f + 0.45f * ((tv - 0.25f) / 0.65f).coerceIn(0f, 1f)
                val cF = 0.65f + 0.35f * cv
                val hF = 0.68f + 0.32f * ((hv - 0.18f) / 0.55f).coerceIn(0f, 1f)
                gProb[i] = (eN * tF * cF * hF * hpssBoost[i]).coerceIn(0f, 1f)
                sibN[i] = ((sibList.data[i] - sibLo) / sibSpan).coerceIn(0f, 1.4f)
                ton[i] = tv; cen[i] = cv
            }

            val melDelta = FloatArray(n)
            for (i in 1 until n - 1) {
                var diff = 0f
                for (b in 0 until 12) {
                    var bef = 0f; var cb = 0
                    for (k in (i - 3).coerceAtLeast(0) until i) { bef += melNorm[k * 12 + b]; cb++ }
                    var aft = 0f; var ca = 0
                    for (k in (i + 1)..(i + 3).coerceAtMost(n - 1)) { aft += melNorm[k * 12 + b]; ca++ }
                    if (cb > 0 && ca > 0) diff += abs(aft / ca - bef / cb)
                }
                melDelta[i] = diff * (0.20f + 0.80f * maxOf(gProb[i], gProb[(i + 1).coerceAtMost(n - 1)]))
            }
            val sD = melDelta.copyOf().apply { sort() }
            val d95 = sD[(n * 0.95f).toInt().coerceIn(0, n - 1)].coerceAtLeast(0.05f)
            val onsetN = FloatArray(n) { i ->
                (0.55f * (fluxList.data[i] * hpssBoost[i] / f96) + 0.45f * (melDelta[i] / d95)).coerceIn(0f, 1.5f)
            }
            return VocalFeatures(smoothV, gProb, onsetN, sibN, ton, cen, melNorm, pitchList.data.copyOf(n), n)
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
        val isStretchable: Boolean,
        val isShortFunc: Boolean = false,
        val isHyphenChain: Boolean = false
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
        "oh", "ooh", "ah", "aah", "eh", "uh", "mm", "mmm", "hmm", "yeah", "yea", "whoa", "woah", "hey", "la", "na", "da",
        "о", "оо", "ооо", "а", "аа", "ааа", "э", "у", "мм", "ммм", "хм", "ла", "на", "да", "эй"
    )
    private val SHORT_FUNC_WORDS = setOf(
        "в", "с", "к", "и", "а", "у", "о", "не", "но", "же", "бы", "то", "на", "по", "за", "из", "от", "до", "ни", "ли", "во", "со", "ко",
        "a", "an", "to", "of", "in", "on", "at", "by", "or", "if", "as", "is", "it", "be", "the", "and", "for", "but"
    )

    private fun tokenizeLine(text: String): List<TokenSpec> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<TokenSpec>(words.size * 2)
        val pauseChars = setOf(',', ';', ':', '.', '!', '?', '—', '–')
        words.forEachIndexed { wIdx, rawWord ->
            val isLastWord = wIdx == words.lastIndex
            val rawLetters = rawWord.filter { it.isLetter() }.lowercase()
            val isWordVoc = rawLetters in VOCALIZATIONS ||
                ('-' in rawWord && rawLetters.length >= 2 && rawLetters.toSet().size <= 2) ||
                (rawLetters.length >= 2 && (rawLetters.all { LyricsEditorCodec.isVowel(it) } || rawLetters.all { it == 'м' || it == 'm' }))
            val parts = LyricsEditorCodec.splitWordAuto(rawWord).ifEmpty { listOf(rawWord) }
            val isHyphenChain = '-' in rawWord && parts.size >= 3
            val hasWordPause = !isLastWord && rawWord.lastOrNull() in pauseChars
            val isFunc = !isLastWord && !hasWordPause && !isWordVoc && parts.size == 1 && rawLetters in SHORT_FUNC_WORDS
            parts.forEachIndexed { pIdx, part ->
                val isLastPart = pIdx == parts.lastIndex
                var vowels = 0; var cons = 0; var sibs = 0; var digits = 0; var firstLetter = '\u0000'
                for (ch in part) {
                    if (ch.isDigit()) digits++
                    else if (ch.isLetter()) {
                        val lc = ch.lowercaseChar()
                        if (firstLetter == '\u0000') firstLetter = lc
                        if (LyricsEditorCodec.isVowel(ch)) vowels++ else cons++
                        if (lc in SIB_CHARS) sibs++
                    }
                }
                if (digits > 0 && vowels == 0) {
                    vowels = (digits + if (digits >= 2) 1 else 0).coerceAtMost(6)
                    cons += digits
                }
                val hasPause = isLastPart && hasWordPause
                val stretch = (isLastWord && isLastPart) || hasPause || (isWordVoc && (!isHyphenChain || isLastPart))
                val w = if (isFunc) {
                    0.32f + 0.28f * vowels.coerceAtLeast(1) + 0.06f * cons
                } else {
                    0.52f + 0.55f * vowels.coerceAtLeast(1) + 0.11f * cons +
                        (if (isLastWord && isLastPart) 0.42f else 0f) +
                        (if (isWordVoc && isLastPart) 0.45f else 0f)
                }
                out.add(TokenSpec(part, isLastPart && !isLastWord, pIdx == 0, w, hasPause, sibs > 0, firstLetter in PLOSIVE_CHARS, stretch, isFunc, isHyphenChain))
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
        val med = ratios[(ratios.size * 0.50f).toInt().coerceIn(0, ratios.lastIndex)]
        return med.coerceIn(115f, 260f)
    }

    private data class WordSpec(
        val toks: List<TokenSpec>,
        val weight: Float,
        val hasPauseAfter: Boolean,
        val startsWithSibilant: Boolean,
        val startsWithPlosive: Boolean,
        val isStretchable: Boolean,
        val isShortFunc: Boolean,
        val isConnectedToNext: Boolean
    )

    private fun groupWords(toks: List<TokenSpec>): List<WordSpec> {
        val out = ArrayList<WordSpec>(toks.size)
        var cur = ArrayList<TokenSpec>(4)
        fun flush() {
            if (cur.isEmpty()) return
            val f = cur.first(); val l = cur.last()
            val w = cur.sumOf { it.weight.toDouble() }.toFloat() + (if (l.hasPauseAfter) 0.25f else 0f)
            val isFunc = cur.size == 1 && f.isShortFunc
            out.add(WordSpec(cur.toList(), w, l.hasPauseAfter, f.hasSibilant, f.isPlosiveStart, cur.any { it.isStretchable }, isFunc, !l.spaceAfter))
            cur = ArrayList(4)
        }
        for (t in toks) { cur.add(t); if (t.spaceAfter || t.isHyphenChain) flush() }
        flush()
        return out
    }

    private fun calibrateGlobalOffsetMs(lines: List<LyricLine>, feats: VocalFeatures): Long {
        val starts = ArrayList<Long>(lines.size)
        for (ln in lines) {
            if (!ln.isInterlude && ln.text.isNotBlank() && ln.startMs >= 800L) {
                starts.add(ln.startMs); if (starts.size >= 70) break
            }
        }
        if (starts.size < 4 || feats.count < 100) return 0L
        fun scoreLag(lag: Int): Float {
            var sum = 0f
            for (st in starts) {
                val f = ((st / 10L) + lag).toInt()
                if (f in 3 until feats.count - 3) {
                    val rise = (feats.vocGlobalProb[f + 2] - feats.vocGlobalProb[f - 2]).coerceAtLeast(0f)
                    val ons = maxOf(feats.onsetNorm[f - 1], feats.onsetNorm[f], feats.onsetNorm[f + 1])
                    sum += rise * 1.45f + ons * 0.65f
                }
            }
            return (sum / starts.size) - 0.00028f * lag * lag
        }
        val zSc = scoreLag(0); var bestLag = 0; var bestSc = zSc
        for (lag in -45..45) if (lag != 0) {
            val sc = scoreLag(lag); if (sc > bestSc) { bestSc = sc; bestLag = lag }
        }
        return if (bestSc > zSc + 0.08f) (bestLag * 10L).coerceIn(-400L, 400L) else 0L
    }

    private fun refineSyllablesInWord(
        wStart: Long, wEnd: Long, toks: List<TokenSpec>, feats: VocalFeatures
    ): List<LyricSyllable> {
        val kCount = toks.size
        if (kCount <= 1) {
            val t = toks.first()
            return listOf(LyricSyllable(t.text, wStart, maxOf(wStart + 50L, wEnd), t.spaceAfter))
        }
        val span = (wEnd - wStart).coerceAtLeast(kCount * 45L)
        val totalW = toks.sumOf { it.weight.toDouble() }.coerceAtLeast(1.0)
        val bnd = LongArray(kCount + 1); bnd[0] = wStart; bnd[kCount] = wStart + span
        var acc = 0.0
        for (i in 0 until kCount - 1) {
            acc += toks[i].weight
            val minC = bnd[i] + 45L
            val maxC = (bnd[kCount] - (kCount - 1 - i) * 45L).coerceAtLeast(minC)
            val cl = (wStart + ((acc / totalW) * span).toLong()).coerceIn(minC, maxC)
            val cF = (cl / 10L).toInt().coerceIn(0, feats.count - 1)
            val loF = (maxOf(minC, cl - 50L) / 10L).toInt().coerceIn(0, feats.count - 1)
            val hiF = (minOf(maxC, cl + 50L) / 10L).toInt().coerceIn(loF, feats.count - 1)
            var bestF = cF; var bestSc = feats.onsetNorm[cF] + 0.35f * feats.sibNorm[cF]
            for (f in loF..hiF) {
                val sc = (feats.onsetNorm[f] + 0.35f * feats.sibNorm[f]) - abs(f - cF) * 0.05f
                if (sc > bestSc) { bestSc = sc; bestF = f }
            }
            bnd[i + 1] = if (bestSc > 0.42f) (bestF * 10L).coerceIn(minC, maxC) else cl
        }
        return List(kCount) { i -> LyricSyllable(toks[i].text, bnd[i], maxOf(bnd[i] + 40L, bnd[i + 1]), toks[i].spaceAfter) }
    }

    private val trailingBgRx = Regex("^(.*?)\\s+\\(([^()]{1,64})\\)\\s*$")

    private fun extractStandaloneBg(text: String): String? {
        val t = text.trim()
        if (t.length < 3 || !t.startsWith("(") || !t.endsWith(")")) return null
        val inner = t.substring(1, t.length - 1).trim()
        if (inner.isEmpty() || '(' in inner || ')' in inner || inner.length > 48) return null
        return if (inner.split(Regex("\\s+")).size <= 5) inner else null
    }

    private fun splitTrailingBg(text: String): Pair<String, String?> {
        val m = trailingBgRx.matchEntire(text.trim()) ?: return text.trim() to null
        val lead = m.groupValues[1].trim(); val bg = m.groupValues[2].trim()
        return if (lead.isNotEmpty() && bg.isNotEmpty() && bg.split(Regex("\\s+")).size <= 5) lead to bg else text.trim() to null
    }

    private fun refineUnsyncedWithHsmm(track: Track, aligned: TrackLyrics, feats: VocalFeatures): TrackLyrics {
        val lines = aligned.lines
        if (lines.isEmpty() || feats.count < 20) return aligned
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }
        val songMsPerW = estimateSongMsPerWeight(lines, nextRealStart)
        val durMs = maxOf(
            track.durationMs,
            lines.maxOfOrNull { maxOf(it.startMs, it.endMs) } ?: 1L,
            1L
        ).toDouble()
        fun avgVocProb(syls: List<LyricSyllable>): Float {
            if (syls.isEmpty()) return 0f
            var sum = 0.0; var cnt = 0
            for (sy in syls) {
                val f0 = ((sy.startMs / durMs) * feats.count).toInt().coerceIn(0, feats.count - 1)
                val f1 = ((sy.endMs / durMs) * feats.count).toInt().coerceIn(f0, feats.count - 1)
                for (f in f0..f1) { sum += feats.vocGlobalProb[f]; cnt++ }
            }
            return if (cnt > 0) (sum / cnt).toFloat() else 0f
        }
        var prevEndMs = 0L
        var refinedCount = 0
        val out = ArrayList<LyricLine>(lines.size)
        for (i in lines.indices) {
            val ln = lines[i]
            if (ln.isInterlude || ln.text.isBlank() || ln.startMs < 0L) {
                out.add(ln)
                if (ln.endMs > prevEndMs) prevEndMs = ln.endMs
                continue
            }
            val toks = tokenizeLine(ln.text)
            if (toks.size < 2) {
                out.add(ln)
                if (ln.endMs > prevEndMs) prevEndMs = ln.endMs
                continue
            }
            val syls = ln.syllables
            val lineSpan = (ln.endMs - ln.startMs).coerceAtLeast(1L)
            var badGeom = syls.isEmpty()
            if (!badGeom && syls.size >= 3 && lineSpan >= 1200L) {
                val words = ArrayList<Pair<Long, Long>>()
                var ws = syls[0].startMs; var we = syls[0].endMs; var wLen = syls[0].text.length
                var leadShortFrozen = false
                for (si in syls.indices) {
                    val sy = syls[si]
                    if (si > 0 && syls[si - 1].spaceAfter) {
                        if (words.isEmpty() && wLen <= 4 && (we - ws) > lineSpan * 0.55) leadShortFrozen = true
                        words.add(ws to we)
                        ws = sy.startMs; we = sy.endMs; wLen = sy.text.length
                    } else {
                        we = maxOf(we, sy.endMs); wLen += sy.text.length
                    }
                }
                words.add(ws to we)
                val crampedTail = words.size >= 4 &&
                    (words.last().second - words[words.size - 2].first) < 130L &&
                    (words[0].second - words[0].first) > lineSpan * 0.45
                badGeom = leadShortFrozen || crampedTail
            }
            val nominalStart = ln.startMs
            val winStart = maxOf(prevEndMs, nominalStart - 80L).coerceAtLeast(0L)
            val rawNext = nextRealStart[i]
            val capEnd = when {
                rawNext > nominalStart + 200L -> minOf(rawNext - 20L, maxOf(ln.endMs + 140L, nominalStart + 260L))
                else -> maxOf(ln.endMs + 140L, nominalStart + 260L)
            }
            val winEnd = capEnd.coerceAtLeast(nominalStart + 220L)
            val hsmmSyls = alignLineTwoStage(winStart, nominalStart, winEnd, toks, feats, songMsPerW)
            val neuralP = avgVocProb(syls)
            val hsmmP = avgVocProb(hsmmSyls)
            val badAcoustic = hsmmP > neuralP + 0.14f && hsmmP > neuralP * 1.35f
            if (hsmmSyls.isNotEmpty() && (badGeom || badAcoustic)) {
                val ns = minOf(nominalStart, hsmmSyls.first().startMs)
                val ne = maxOf(ns + 150L, hsmmSyls.last().endMs)
                prevEndMs = ne
                refinedCount++
                out.add(ln.copy(startMs = ns, endMs = ne, syllables = hsmmSyls))
            } else {
                prevEndMs = maxOf(prevEndMs, ln.endMs)
                out.add(ln)
            }
        }
        if (refinedCount == 0) return aligned
        val newSrc = aligned.source.replace("Neural CTC", "Neural Hybrid")
        return aligned.copy(lines = out, source = newSrc)
    }

    private fun runHsmmAlignment(track: Track, base: TrackLyrics, feats: VocalFeatures): TrackLyrics {
        val lines = base.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }
        val songMsPerW = estimateSongMsPerWeight(lines, nextRealStart)

        var hasSubWord = false; var prevLeadEndMs = 0L
        val outLines = ArrayList<LyricLine>(lines.size)
        for (i in lines.indices) {
            val ln = lines[i]
            if (ln.isInterlude || ln.text.isBlank() || ln.startMs < 0L) {
                outLines.add(ln)
                if (ln.endMs > prevLeadEndMs) prevLeadEndMs = ln.endMs
                continue
            }
            val standaloneBg = extractStandaloneBg(ln.text)
            val (leadTxt, trailBg) = if (standaloneBg == null) splitTrailingBg(ln.text) else (standaloneBg to null)
            val leadToks = tokenizeLine(leadTxt)
            val bgToks = trailBg?.let { tokenizeLine(it) }.orEmpty()
            if (leadToks.isEmpty()) { outLines.add(ln); continue }

            val combinedToks = if (bgToks.isNotEmpty()) {
                val fixedLead = leadToks.toMutableList()
                fixedLead[fixedLead.lastIndex] = fixedLead.last().copy(spaceAfter = true, hasPauseAfter = true)
                fixedLead + bgToks
            } else leadToks
            if (combinedToks.dropLast(1).any { !it.spaceAfter }) hasSubWord = true

            val nominalStart = ln.startMs
            val lookBehind = minOf(60L, (nominalStart - prevLeadEndMs).coerceAtLeast(0L))
            val winStart = (nominalStart - lookBehind).coerceAtLeast(0L)
            val rawNext = nextRealStart[i]
            val capEnd = rawNext.takeIf { it > nominalStart + 200L } ?: (nominalStart + 8_500L)
            val winEnd = minOf(capEnd, nominalStart + 14_000L).coerceAtLeast(nominalStart + 240L)

            val allSyls = alignLineTwoStage(winStart, nominalStart, winEnd, combinedToks, feats, songMsPerW)
            val newStart = allSyls.firstOrNull()?.startMs ?: nominalStart
            val fullEnd = allSyls.lastOrNull()?.endMs?.coerceAtLeast(newStart + 150L) ?: winEnd
            val lineStart = minOf(nominalStart, newStart)

            if (standaloneBg != null && outLines.isNotEmpty() && !outLines.last().isInterlude &&
                outLines.last().bgVocals.size < 2 && (nominalStart - outLines.last().endMs) <= 2600L
            ) {
                val prev = outLines.last()
                val bgLine = LyricLine(newStart, fullEnd, standaloneBg, allSyls, emptyList(), prev.alignment, false)
                outLines[outLines.lastIndex] = prev.copy(bgVocals = prev.bgVocals + bgLine)
            } else if (trailBg != null && bgToks.isNotEmpty() && allSyls.size == combinedToks.size) {
                val lSyls = allSyls.take(leadToks.size).toMutableList()
                lSyls[lSyls.lastIndex] = lSyls.last().copy(spaceAfter = false)
                val bSyls = allSyls.drop(leadToks.size)
                val lEnd = lSyls.last().endMs.coerceAtLeast(newStart + 120L)
                prevLeadEndMs = lEnd
                val bgLine = LyricLine(bSyls.first().startMs, bSyls.last().endMs, trailBg, bSyls, emptyList(), ln.alignment, false)
                outLines.add(ln.copy(startMs = lineStart, endMs = maxOf(lEnd, lineStart + 150L), text = leadTxt, syllables = lSyls, bgVocals = ln.bgVocals + bgLine))
            } else {
                prevLeadEndMs = fullEnd
                outLines.add(ln.copy(startMs = lineStart, endMs = maxOf(ln.endMs, fullEnd), syllables = allSyls))
            }
        }
        assignVoiceAlignments(track, outLines, feats)
        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = base.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("Align", true)) baseSrc else "$baseSrc · Forced Align"
        return TrackLyrics(outLines, syncType, newSrc, base.credits)
    }

    private fun assignVoiceAlignments(
        track: Track, lines: MutableList<LyricLine>, @Suppress("UNUSED_PARAMETER") feats: VocalFeatures
    ) {
        val realIdx = lines.indices.filter { !lines[it].isInterlude && lines[it].text.isNotBlank() && lines[it].startMs >= 0L }
        if (realIdx.size < 4) return
        val artistTokens = splitTrackArtists(track.artist)
            .flatMap { it.lowercase().split(Regex("[^\\p{L}\\p{N}]+")) }
            .filter { it.length >= 3 }.toSet()
        val tagWords = artistTokens + setOf("mp3", "prod", "мяу", "meow", "tag")
        for (k in realIdx.indices) {
            if (k >= 2 && k < realIdx.size - 2) continue
            val li = realIdx[k]; val ln = lines[li]
            if (ln.text.trim().split(Regex("\\s+")).size <= 4) {
                val low = ln.text.lowercase()
                if (tagWords.any { low.contains(it) }) {
                    lines[li] = ln.copy(
                        alignment = LyricAlign.RIGHT,
                        bgVocals = ln.bgVocals.map { it.copy(alignment = LyricAlign.RIGHT) }
                    )
                }
            }
        }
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

    private class LinePrefixStats(
        val prefVoc: FloatArray, val prefSil: FloatArray,
        val prefSib: FloatArray, val prefTon: FloatArray,
        val voc: FloatArray, val activeFrames: Int
    )

    private fun buildLinePrefixStats(f0: Int, len: Int, feats: VocalFeatures): LinePrefixStats {
        val locE = FloatArray(len) { j -> feats.vocE[f0 + j] }
        val sE = locE.copyOf().apply { sort() }
        val p18 = sE[(len * 0.18f).toInt().coerceIn(0, len - 1)]
        val spanE = (sE[(len * 0.88f).toInt().coerceIn(0, len - 1)] - p18).coerceAtLeast(0.08f)
        val pV = FloatArray(len + 1); val pS = FloatArray(len + 1)
        val pB = FloatArray(len + 1); val pT = FloatArray(len + 1)
        val voc = FloatArray(len)
        var active = 0
        for (j in 0 until len) {
            val g = f0 + j
            val locN = ((locE[j] - p18) / spanE).coerceIn(0f, 1.1f)
            val tF = 0.55f + 0.45f * ((feats.tonal[g] - 0.25f) / 0.65f).coerceIn(0f, 1f)
            val locP = (locN * tF * (0.65f + 0.35f * feats.center[g])).coerceIn(0f, 1f)
            val v = (0.55f * locP + 0.45f * feats.vocGlobalProb[g]).coerceIn(0f, 1f)
            voc[j] = v
            if (v >= 0.35f) active++
            pV[j + 1] = pV[j] + v; pS[j + 1] = pS[j] + (1f - v)
            pB[j + 1] = pB[j] + feats.sibNorm[g]; pT[j + 1] = pT[j] + feats.tonal[g]
        }
        return LinePrefixStats(pV, pS, pB, pT, voc, active)
    }

    private fun alignLineTwoStage(
        winStartMs: Long, nominalStartMs: Long, endMs: Long,
        toks: List<TokenSpec>, feats: VocalFeatures, songMsPerW: Float
    ): List<LyricSyllable> {
        val words = groupWords(toks); val m = words.size
        if (m == 0) return emptyList()
        val f0 = (winStartMs / 10L).toInt().coerceIn(0, feats.count - 1)
        val f1 = (endMs / 10L).toInt().coerceIn(f0 + 1, feats.count)
        val len = f1 - f0
        if (m > 48 || len < m * 3 || len > 1500) {
            val cap = minOf(endMs, nominalStartMs + (toks.sumOf { it.weight.toDouble() } * songMsPerW * 1.4).toLong().coerceAtLeast(500L))
            return proportionalSyllables(nominalStartMs, cap, toks)
        }

        val nomF = ((nominalStartMs - winStartMs) / 10L).toInt().coerceIn(0, len)
        val st = buildLinePrefixStats(f0, len, feats)
        val pV = st.prefVoc; val pS = st.prefSil; val pB = st.prefSib; val pT = st.prefTon

        val totalW = words.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        val denseLine = totalW * (songMsPerW / 10f) > len * 0.88f
        val minPerW = if (denseLine) 3.5f else 6f
        val natF = (totalW * (songMsPerW / 10f)).coerceIn(m * minPerW, len.toFloat())
        val isLongGap = len > 560
        val hasChainOrSole = words.any { it.toks.any { t -> t.isHyphenChain } } || m <= 2

        var phraseStart = nomF
        if (!denseLine && nomF + 4 < len) {
            val scanHi = minOf(len - 4, nomF + 135)
            for (j in nomF..scanHi) {
                if (st.voc[j] + st.voc[j + 1] + st.voc[j + 2] >= 0.96f) { phraseStart = j; break }
            }
        }
        var dipEnd = len
        if (isLongGap) {
            val scanStart = (phraseStart + (natF * 0.65f).toInt()).coerceIn(phraseStart, len)
            var quiet = 0
            for (j in scanStart until len) {
                if (st.voc[j] < 0.26f) { if (++quiet >= 35) { dipEnd = j - quiet + 5; break } } else quiet = 0
            }
        }
        var activeInPhrase = 0
        for (j in phraseStart until minOf(len, dipEnd)) if (st.voc[j] >= 0.34f) activeInPhrase++

        val availF = (len - phraseStart).coerceAtLeast(m * 3).toFloat()
        val actCap = if (!isLongGap) maxOf(natF * 2.45f, availF * 0.92f)
            else minOf((dipEnd - phraseStart).toFloat().coerceAtLeast(natF), natF * (if (hasChainOrSole) 2.15f else 1.60f))
        val actLo = minOf(availF, m * minPerW)
        val actHi = minOf(availF, actCap).coerceAtLeast(actLo)
        val actF = activeInPhrase.toFloat().coerceIn(actLo, actHi)
        val estSung = (when {
            denseLine -> 0.85f * natF + 0.15f * actF
            !isLongGap -> 0.36f * natF + 0.64f * actF
            hasChainOrSole -> 0.50f * natF + 0.50f * actF
            else -> 0.62f * natF + 0.38f * actF
        }).coerceIn(actLo, availF)
        val slowLine = !denseLine && estSung > natF * 1.18f

        val expD = FloatArray(m) { k ->
            val raw = estSung * (words[k].weight / totalW)
            val maxW = if (m == 1) 340f else (words[k].toks.size * 85f).coerceIn(130f, 280f)
            val lo = if (denseLine) 3.5f else if (words[k].isShortFunc) 5f else 7f
            if (words[k].isShortFunc) raw.coerceIn(lo, 36f) else raw.coerceIn(lo, maxW)
        }
        val minD = IntArray(m) { k ->
            val loM = if (denseLine || words[k].isShortFunc) 3 else 5
            val hiM = if (words[k].isShortFunc) 10 else if (denseLine) 12 else 18
            (expD[k] * 0.42f).toInt().coerceIn(loM, hiM)
        }
        var sumMin = minD.sum()
        if (sumMin > len) {
            val sc = len.toFloat() / sumMin.toFloat()
            for (k in 0 until m) minD[k] = (minD[k] * sc).toInt().coerceAtLeast(3)
            sumMin = minD.sum()
            if (sumMin > len) return proportionalSyllables(nominalStartMs, endMs, toks)
        }
        val maxD = IntArray(m) { k ->
            val w = words[k]
            when {
                w.isShortFunc -> (expD[k] * 2.0f).toInt().coerceIn(minD[k] + 5, minOf(len, 42))
                w.isStretchable -> (expD[k] * 4.4f).toInt().coerceIn(minD[k] + 8, minOf(len, 320))
                slowLine -> (expD[k] * 2.8f).toInt().coerceIn(minD[k] + 8, minOf(len, 175))
                else -> (expD[k] * 2.3f).toInt().coerceIn(minD[k] + 6, minOf(len, 115))
            }
        }
        val minRem = IntArray(m + 1)
        for (k in m - 1 downTo 0) minRem[k] = minRem[k + 1] + minD[k]

        val stride = len + 1
        var dpEnd = FloatArray(stride) { -1e9f }; var nextEnd = FloatArray(stride) { -1e9f }
        val dpStart = FloatArray(stride) { -1e9f }
        val wBack = ShortArray(m * stride) { -1 }; val gBack = ShortArray(m * stride) { -1 }

        val maxLead = minOf(nomF + (if (denseLine) 30 else 135), (len - sumMin).coerceAtLeast(0))
        for (t0 in 0..maxLead) {
            val pen = if (t0 < nomF) (nomF - t0) * 0.055f else (t0 - nomF) * (if (denseLine) 0.030f else 0.009f)
            dpStart[t0] = pS[t0] * 0.52f - pV[t0] * 0.68f - pen; gBack[t0] = 0
        }

        for (k in 0 until m) {
            val tLo = minRem[0] - minRem[k]; val tHi = len - minRem[k]
            if (k > 0) {
                dpStart.fill(-1e9f)
                val maxGap = when { words[k - 1].isConnectedToNext -> 18; words[k - 1].hasPauseAfter -> 130; else -> 58 }
                val gOff = k * stride
                for (t in tLo..tHi) {
                    var best = dpEnd[t]; var bPrev = t
                    val gMax = minOf(maxGap, t - tLo)
                    for (g in 3..gMax) {
                        val tp = t - g; val b = dpEnd[tp]; if (b < -1e8f) continue
                        val sc = b + (pS[t] - pS[tp]) * 0.52f - (pV[t] - pV[tp]) * 0.64f - 1.05f - g * 0.011f
                        if (sc > best) { best = sc; bPrev = tp }
                    }
                    dpStart[t] = best; gBack[gOff + t] = bPrev.toShort()
                }
            }
            nextEnd.fill(-1e9f)
            val sOff = k * stride; val w = words[k]
            val loD = minD[k]; val hiD = maxD[k]; val eD = expD[k]
            val overC = when { w.isStretchable -> 2.4f; w.isShortFunc -> 11.0f; slowLine -> 4.2f; else -> 6.8f }
            val onsW = (if (k == 0) 2.4f else 2.7f) * (if (w.startsWithPlosive) 1.22f else 1.0f)
            val remA = minRem[k + 1]
            for (ts in tLo..tHi) {
                val baseSc = dpStart[ts]; if (baseSc < -1e8f) continue
                val onsSc = feats.onsetNorm[(f0 + ts).coerceIn(0, feats.count - 1)] * onsW
                val teLo = (ts + loD).coerceAtMost(len - remA)
                val teHi = (ts + hiD).coerceAtMost(len - remA)
                for (te in teLo..teHi) {
                    val spF = te - ts; val d = spF.toFloat()
                    val hF = (spF * 0.30f).toInt().coerceIn(1, minOf(10, (spF - 1).coerceAtLeast(1)))
                    val bS = ts + hF; val bLen = (te - bS).coerceAtLeast(1).toFloat()
                    val emit = (pV[te] - pV[bS]) * 0.58f + ((pT[te] - pT[bS]) / bLen) * (d * 0.14f) - (pS[te] - pS[bS]) * 0.36f
                    val sib = if (w.startsWithSibilant) ((pB[bS] - pB[ts]) / hF.toFloat()) * 2.3f else 0f
                    val r = ln((d / eD).coerceIn(0.18f, 5.5f))
                    val sc = baseSc + onsSc + emit + sib - (if (d > eD) overC else 8.8f) * r * r
                    if (sc > nextEnd[te]) { nextEnd[te] = sc; wBack[sOff + te] = ts.toShort() }
                }
            }
            val sw = dpEnd; dpEnd = nextEnd; nextEnd = sw
        }

        val trailCap = if (!isLongGap) len else minOf(len, (phraseStart + estSung * 1.38f + 50f).toInt().coerceAtLeast(sumMin))
        var bestT = -1; var bestF = -1e9f
        for (t in sumMin..len) {
            val b = dpEnd[t]; if (b < -1e8f) continue
            val tEnd = maxOf(t, trailCap)
            val overPen = if (t > trailCap) (t - trailCap) * 0.14f else 0f
            val sc = b + (pS[tEnd] - pS[t]) * 0.45f - (pV[tEnd] - pV[t]) * 0.42f - overPen
            if (sc > bestF) { bestF = sc; bestT = t }
        }
        val fbEnd = minOf(endMs, nominalStartMs + (estSung * 10f).toLong())
        if (bestT < 0) return proportionalSyllables(nominalStartMs, fbEnd, toks)

        val starts = IntArray(m); val ends = IntArray(m); var curE = bestT
        for (k in m - 1 downTo 0) {
            val wSt = wBack[k * stride + curE].toInt()
            if (wSt < 0) return proportionalSyllables(nominalStartMs, fbEnd, toks)
            starts[k] = wSt; ends[k] = curE
            curE = if (k > 0) gBack[k * stride + wSt].toInt() else 0
            if (curE < 0) return proportionalSyllables(nominalStartMs, fbEnd, toks)
        }
        val out = ArrayList<LyricSyllable>(toks.size)
        for (k in 0 until m) {
            val ws = winStartMs + starts[k] * 10L
            val we = maxOf(ws + 65L, winStartMs + ends[k] * 10L)
            out.addAll(refineSyllablesInWord(ws, we, words[k].toks, feats))
        }
        return out
    }
}
