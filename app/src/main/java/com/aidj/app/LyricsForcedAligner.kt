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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

object LyricsForcedAligner {
    private const val CACHE_VER = 1
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val MAX_DECODE_US = 10L * 60L * 1_000_000L

    private val alignMutex = Mutex()
    private val memCache = LruCache<Long, Pair<String, TrackLyrics>>(12)

    fun trimMemory(aggressive: Boolean) {
        memCache.trimToSize(if (aggressive) 0 else 4)
    }

    private fun alignDir(ctx: Context): File =
        File(ctx.applicationContext.filesDir, "lyrics_aligned").apply { mkdirs() }

    private fun alignFile(ctx: Context, trackId: Long): File =
        File(alignDir(ctx), "${trackId}_v$CACHE_VER.json")

    fun getCached(ctx: Context, trackId: Long, expectedHash: String): TrackLyrics? {
        memCache.get(trackId)?.let { (h, lyr) -> if (h == expectedHash) return lyr }
        val f = alignFile(ctx, trackId)
        if (!f.exists() || f.length() < 16L) return null
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            val o = JSONObject(raw)
            if (o.optInt("ver", 0) != CACHE_VER) return null
            if (o.optString("hash", "") != expectedHash) return null
            TrackLyrics.fromJson(raw)?.takeIf { it.hasLyrics && it.isRichSynced }
        }.getOrNull()?.also { memCache.put(trackId, expectedHash to it) }
    }

    fun invalidate(ctx: Context, trackId: Long) {
        memCache.remove(trackId)
        runCatching { alignFile(ctx, trackId).delete() }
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

    private fun saveCache(ctx: Context, trackId: Long, hash: String, lyrics: TrackLyrics) {
        runCatching {
            val f = alignFile(ctx, trackId)
            val tmp = File(f.parentFile, f.name + ".tmp")
            val payload = lyrics.toJson().put("ver", CACHE_VER).put("hash", hash).toString()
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
            getCached(app, track.id, hash)?.let { return@withContext Result.success(it) }
        } else {
            invalidate(app, track.id)
        }
        alignMutex.withLock {
            if (!forceRefresh) {
                getCached(app, track.id, hash)?.let { return@withLock Result.success(it) }
            }
            val prevPrio = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                val feats = extractVocalFeatures(app, track)
                    ?: return@withLock Result.failure(IllegalStateException("Could not decode audio"))
                val aligned = runViterbiAlignment(baseLyrics, feats)
                saveCache(app, track.id, hash, aligned)
                memCache.put(track.id, hash to aligned)
                Result.success(aligned)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                if (prevPrio != null) runCatching { Process.setThreadPriority(prevPrio) }
            }
        }
    }

    private class VocalFeatures(
        val smoothVoc: FloatArray,
        val onsetNorm: FloatArray,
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

            val vocBuf = FloatArr(24_000)
            val consBuf = FloatArr(24_000)
            var frameSamples = (sr / 100).coerceAtLeast(80)
            var hpAlpha = 1.0 - exp(-2.0 * PI * 280.0 / sr)
            var lpAlpha = 1.0 - exp(-2.0 * PI * 3200.0 / sr)
            var consHpAlpha = 1.0 - exp(-2.0 * PI * 2100.0 / sr)

            var midHp = 0.0; var midLp = 0.0
            var sideHp = 0.0; var sideLp = 0.0
            var consHp = 0.0
            var midSq = 0.0; var sideSq = 0.0; var consSq = 0.0
            var fCnt = 0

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
                                    var f = 0
                                    while (f < frames) {
                                        val b = f * ch
                                        val sL = sampleAt(b)
                                        val sR = if (ch >= 2) sampleAt(b + 1) else sL
                                        val mid = (sL + sR) * 0.5
                                        val side = (sL - sR) * 0.5
                                        midHp += hpAlpha * (mid - midHp)
                                        val mBandIn = mid - midHp
                                        midLp += lpAlpha * (mBandIn - midLp)
                                        sideHp += hpAlpha * (side - sideHp)
                                        sideLp += lpAlpha * ((side - sideHp) - sideLp)
                                        consHp += consHpAlpha * (mid - consHp)
                                        val cSig = mid - consHp
                                        midSq += midLp * midLp
                                        sideSq += sideLp * sideLp
                                        consSq += cSig * cSig
                                        if (++fCnt >= frameSamples) {
                                            val rM = sqrt(midSq / fCnt).toFloat()
                                            val rS = sqrt(sideSq / fCnt).toFloat()
                                            val rC = sqrt(consSq / fCnt).toFloat()
                                            val cw = rM / (rM + rS * 0.85f + 1e-5f)
                                            val w = 0.42f + 0.58f * cw
                                            vocBuf.add(rM * w)
                                            consBuf.add(rC * w)
                                            midSq = 0.0; sideSq = 0.0; consSq = 0.0; fCnt = 0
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
                                frameSamples = (sr / 100).coerceAtLeast(80)
                                hpAlpha = 1.0 - exp(-2.0 * PI * 280.0 / sr)
                                lpAlpha = 1.0 - exp(-2.0 * PI * 3200.0 / sr)
                                consHpAlpha = 1.0 - exp(-2.0 * PI * 2100.0 / sr)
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

            val n = vocBuf.size
            if (n < 100) return null
            val logV = FloatArray(n) { i -> ln(1f + 65f * vocBuf.data[i]) }
            val logC = FloatArray(n) { i -> ln(1f + 85f * consBuf.data[i]) }
            val smoothV = FloatArray(n)
            val onset = FloatArray(n)
            for (i in 0 until n) {
                val p = logV[(i - 1).coerceAtLeast(0)]
                val c = logV[i]
                val nx = logV[(i + 1).coerceAtMost(n - 1)]
                smoothV[i] = p * 0.25f + c * 0.50f + nx * 0.25f
                if (i > 0) {
                    val dv = (c - logV[i - 1]).coerceAtLeast(0f)
                    val dc = (logC[i] - logC[i - 1]).coerceAtLeast(0f)
                    onset[i] = dv * 0.65f + dc * 0.35f
                }
            }
            val sortedOn = onset.copyOf().apply { sort() }
            val p96 = sortedOn[(n * 0.96f).toInt().coerceIn(0, n - 1)].coerceAtLeast(0.04f)
            for (i in 0 until n) onset[i] = (onset[i] / p96).coerceIn(0f, 1.5f)
            return VocalFeatures(smoothV, onset, n)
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
        val hasPauseAfter: Boolean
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
                var vowels = 0; var cons = 0
                for (ch in part) {
                    if (ch.isLetter()) {
                        if (LyricsEditorCodec.isVowel(ch)) vowels++ else cons++
                    }
                }
                val hasPause = isLastPart && !isLastWord && part.lastOrNull() in pauseChars
                val w = 0.65f + 0.55f * vowels.coerceAtLeast(1) + 0.14f * cons +
                    (if (isLastWord && isLastPart) 0.35f else 0f)
                out.add(TokenSpec(part, isLastPart && !isLastWord, pIdx == 0, w, hasPause))
            }
        }
        return out
    }

    private fun runViterbiAlignment(base: TrackLyrics, feats: VocalFeatures): TrackLyrics {
        val lines = base.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }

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

            val capEnd = nextRealStart[i].takeIf { it > ln.startMs + 150L } ?: (ln.startMs + 8_000L)
            val rawEnd = when {
                ln.endMs > ln.startMs + 150L -> minOf(ln.endMs, capEnd)
                else -> minOf(capEnd, ln.startMs + 6_500L)
            }
            val winEnd = minOf(rawEnd, ln.startMs + 12_000L).coerceAtLeast(ln.startMs + 200L)
            val syls = alignLineTokens(ln.startMs, winEnd, toks, feats)
            val newEnd = syls.lastOrNull()?.endMs?.coerceAtLeast(ln.startMs + 150L) ?: winEnd
            outLines.add(ln.copy(endMs = maxOf(ln.endMs, newEnd), syllables = syls))
        }

        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = base.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("Aligned", true)) baseSrc else "$baseSrc · Forced Align"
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

    private fun alignLineTokens(
        startMs: Long,
        endMs: Long,
        toks: List<TokenSpec>,
        feats: VocalFeatures
    ): List<LyricSyllable> {
        val m = toks.size
        if (m == 1) return listOf(LyricSyllable(toks[0].text, startMs, maxOf(startMs + 120L, endMs), false))
        if (m > 64 || feats.count < 20) return proportionalSyllables(startMs, endMs, toks)

        val f0 = (startMs / 10L).toInt().coerceIn(0, feats.count - 1)
        val f1 = (endMs / 10L).toInt().coerceIn(f0 + 1, feats.count)
        val rawLen = f1 - f0
        if (rawLen < m * 3 || rawLen > 1250) return proportionalSyllables(startMs, endMs, toks)

        val winVals = FloatArray(rawLen) { j -> feats.smoothVoc[f0 + j] }
        val sorted = winVals.copyOf().apply { sort() }
        val p20 = sorted[(rawLen * 0.20f).toInt().coerceIn(0, rawLen - 1)]
        val p85 = sorted[(rawLen * 0.85f).toInt().coerceIn(0, rawLen - 1)]
        val spanV = (p85 - p20).coerceAtLeast(0.06f)
        val act = FloatArray(rawLen) { j -> ((winVals[j] - p20) / spanV).coerceIn(0f, 1.3f) }

        var s0 = 0
        val maxLead = minOf(30, rawLen / 5)
        while (s0 < maxLead && act[s0] < 0.14f && feats.onsetNorm[f0 + s0] < 0.18f) s0++

        var s1 = rawLen
        val minKeep = maxOf(m * 7, (rawLen * 0.34f).toInt()).coerceAtMost(rawLen - s0)
        while (s1 - s0 > minKeep && act[s1 - 1] < 0.16f) s1--
        s1 = (s1 + 10).coerceAtMost(rawLen)
        val len = s1 - s0
        if (len < m * 3) return proportionalSyllables(startMs + s0 * 10L, startMs + s1 * 10L, toks)

        val prefAct = FloatArray(len + 1)
        for (j in 0 until len) prefAct[j + 1] = prefAct[j] + act[s0 + j]

        val totalW = toks.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
        val expD = FloatArray(m) { k -> (len * (toks[k].weight / totalW)).coerceAtLeast(4f) }
        val minD = IntArray(m) { k -> (expD[k] * 0.38f).toInt().coerceIn(4, 16) }
        var sumMin = minD.sum()
        if (sumMin > len) {
            val scale = len.toFloat() / sumMin.toFloat()
            for (k in 0 until m) minD[k] = (minD[k] * scale).toInt().coerceAtLeast(1)
            sumMin = minD.sum()
            if (sumMin > len) return proportionalSyllables(startMs + s0 * 10L, startMs + s1 * 10L, toks)
        }
        val maxD = IntArray(m) { k ->
            val baseMax = (expD[k] * 2.75f).toInt() + (if (toks[k].hasPauseAfter) 45 else 0)
            baseMax.coerceIn(minD[k] + 6, len)
        }
        val sumMax = maxD.sum()
        if (sumMax < len) {
            val extra = ((len - sumMax) / m) + 2
            for (k in 0 until m) maxD[k] = (maxD[k] + extra).coerceAtMost(len)
        }

        val minRem = IntArray(m + 1)
        for (k in m - 1 downTo 0) minRem[k] = minRem[k + 1] + minD[k]
        val stride = len + 1
        val dp = FloatArray((m + 1) * stride) { -1e9f }
        val back = IntArray((m + 1) * stride) { -1 }
        dp[0] = 0f

        var minPref = 0
        for (k in 0 until m) {
            val rowOff = k * stride
            val nextRowOff = (k + 1) * stride
            val tStartHi = (len - minRem[k]).coerceAtLeast(minPref)
            val eDur = expD[k]
            val loD = minD[k]
            val hiD = maxD[k]
            val remAfter = minRem[k + 1]
            val wordStart = toks[k].isWordStart
            val onsetWeight = if (k == 0) 0.40f else if (wordStart) 1.15f else 0.70f

            for (tPrev in minPref..tStartHi) {
                val baseSc = dp[rowOff + tPrev]
                if (baseSc < -1e8f) continue
                val gIdx = (f0 + s0 + tPrev).coerceIn(0, feats.count - 1)
                val onsetSc = feats.onsetNorm[gIdx] * onsetWeight
                val dipSc = if (k > 0 && wordStart && tPrev > 0) {
                    (1f - act[s0 + tPrev - 1].coerceIn(0f, 1f)) * 0.35f
                } else 0f
                val tEndLo = (tPrev + loD).coerceAtMost(len - remAfter)
                val tEndHi = (tPrev + hiD).coerceAtMost(len - remAfter)
                for (tEnd in tEndLo..tEndHi) {
                    val d = (tEnd - tPrev).toFloat()
                    val r = ln((d / eDur).coerceIn(0.15f, 6.0f))
                    val avgA = (prefAct[tEnd] - prefAct[tPrev]) / d
                    val sc = baseSc + onsetSc + dipSc - 1.60f * r * r + avgA * 1.10f
                    val dst = nextRowOff + tEnd
                    if (sc > dp[dst]) { dp[dst] = sc; back[dst] = tPrev }
                }
            }
            minPref += loD
        }

        if (dp[m * stride + len] < -1e8f) {
            return proportionalSyllables(startMs + s0 * 10L, startMs + s1 * 10L, toks)
        }

        val bounds = IntArray(m + 1)
        bounds[m] = len
        for (k in m downTo 1) {
            val prev = back[k * stride + bounds[k]]
            if (prev < 0) return proportionalSyllables(startMs + s0 * 10L, startMs + s1 * 10L, toks)
            bounds[k - 1] = prev
        }

        return List(m) { k ->
            val b0 = bounds[k]
            var b1 = bounds[k + 1]
            if (toks[k].spaceAfter && b1 - b0 > 12) {
                val minEnd = b0 + maxOf(8, minD[k])
                while (b1 > minEnd && act[s0 + b1 - 1] < 0.12f) b1--
            }
            val sMs = startMs + (s0 + b0) * 10L
            val eMs = maxOf(sMs + 60L, startMs + (s0 + b1) * 10L)
            LyricSyllable(toks[k].text, sMs, eMs, toks[k].spaceAfter)
        }
    }
}
