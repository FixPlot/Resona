package com.aidj.app

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

object GeminiAudioAligner {
    private const val PCM_24_PACKED = 21
    private const val PCM_32_INT = 22
    private const val TARGET_SR = 16000
    private const val MAX_DECODE_US = 8L * 60L * 1_000_000L
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val THINK_RX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val httpClient by lazy { AppHttp.withTimeouts(20, 120, 45) }

    fun resolveGeminiSlot(): ResolvedProviderSlot? {
        val slot = LyricsTranslateStore.resolveSlot(LyricsTranslateProvider.GEMINI)
        if (slot.apiKey.isBlank()) return null
        val model = slot.model.trim().ifEmpty { "gemini-2.5-flash" }
        return slot.copy(model = model)
    }

    fun isConfigured(): Boolean = resolveGeminiSlot() != null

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

            val est = ((track.durationMs.coerceIn(10_000L, 480_000L) / 1000.0) * TARGET_SR).toInt() + 16_000
            val out = PcmBuf(est.coerceAtMost(8_000_000))
            var hpAlpha = 1.0 - exp(-2.0 * PI * 110.0 / sr)
            var lpAlpha = 1.0 - exp(-2.0 * PI * 7200.0 / sr)
            var step = sr.toDouble() / TARGET_SR.toDouble()
            var hpState = 0.0; var lpState = 0.0
            var prevS = 0.0; var inPos = 0.0; var nextOut = 0.0; var first = true

            var shortBuf = ShortArray(0); var floatBuf = FloatArray(0); var byteBuf = ByteArray(0)
            val info = MediaCodec.BufferInfo()
            var inDone = false; var outDone = false
            val startedAt = System.currentTimeMillis()
            val inv16 = 1f / 32768f

            while (!outDone) {
                currentCoroutineContext().ensureActive()
                if (System.currentTimeMillis() - startedAt > 35_000L) break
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
                                oBuf.position(info.offset); oBuf.limit(info.offset + info.size)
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
                                        AudioFormat.ENCODING_PCM_FLOAT -> { if (floatBuf.size < tot) floatBuf = FloatArray(tot); oBuf.asFloatBuffer().get(floatBuf, 0, tot) }
                                        PCM_24_PACKED -> { val nb = tot * 3; if (byteBuf.size < nb) byteBuf = ByteArray(nb); oBuf.get(byteBuf, 0, nb) }
                                        PCM_32_INT -> { val nb = tot * 4; if (byteBuf.size < nb) byteBuf = ByteArray(nb); oBuf.get(byteBuf, 0, nb) }
                                        else -> { if (shortBuf.size < tot) shortBuf = ShortArray(tot); oBuf.asShortBuffer().get(shortBuf, 0, tot) }
                                    }
                                    fun smp(idx: Int): Float = when (enc) {
                                        AudioFormat.ENCODING_PCM_FLOAT -> floatBuf[idx]
                                        PCM_24_PACKED -> {
                                            val bi = idx * 3
                                            val raw = (byteBuf[bi].toInt() and 0xFF) or ((byteBuf[bi + 1].toInt() and 0xFF) shl 8) or ((byteBuf[bi + 2].toInt() and 0xFF) shl 16)
                                            ((raw shl 8) shr 8) / 8388608f
                                        }
                                        PCM_32_INT -> {
                                            val bi = idx * 4
                                            val raw = (byteBuf[bi].toInt() and 0xFF) or ((byteBuf[bi + 1].toInt() and 0xFF) shl 8) or ((byteBuf[bi + 2].toInt() and 0xFF) shl 16) or ((byteBuf[bi + 3].toInt() and 0xFF) shl 24)
                                            (raw / 2147483648.0).toFloat()
                                        }
                                        else -> shortBuf[idx] * inv16
                                    }
                                    var f = 0
                                    while (f < frames) {
                                        val b = f * ch
                                        val sL = smp(b); val sR = if (ch >= 2) smp(b + 1) else sL
                                        val mid = (sL + sR) * 0.5
                                        hpState += hpAlpha * (mid - hpState)
                                        lpState += lpAlpha * ((mid - hpState) - lpState)
                                        val curS = lpState
                                        if (first) {
                                            prevS = curS; first = false; out.add(curS.toFloat()); nextOut = step
                                        } else {
                                            while (nextOut <= inPos) {
                                                val fr = (nextOut - (inPos - 1.0)).coerceIn(0.0, 1.0)
                                                out.add((prevS + (curS - prevS) * fr).toFloat())
                                                nextOut += step
                                            }
                                            prevS = curS
                                        }
                                        inPos += 1.0; f++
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
                                hpAlpha = 1.0 - exp(-2.0 * PI * 110.0 / sr)
                                lpAlpha = 1.0 - exp(-2.0 * PI * 7200.0 / sr)
                                step = sr.toDouble() / TARGET_SR.toDouble()
                            }
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = of.getInteger(MediaFormat.KEY_PCM_ENCODING)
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

    private fun computeOnsetEnvelope10ms(pcm16k: FloatArray): FloatArray {
        val frameLen = TARGET_SR / 100
        val nFrames = (pcm16k.size / frameLen).coerceAtLeast(1)
        val hpA = 1.0 - exp(-2.0 * PI * 300.0 / TARGET_SR)
        val lpA = 1.0 - exp(-2.0 * PI * 3200.0 / TARGET_SR)
        var hp = 0.0; var lp = 0.0
        val logE = FloatArray(nFrames)
        for (f in 0 until nFrames) {
            var sq = 0.0
            val off = f * frameLen
            for (i in 0 until frameLen) {
                val x = pcm16k[off + i].toDouble()
                hp += hpA * (x - hp)
                lp += lpA * ((x - hp) - lp)
                sq += lp * lp
            }
            logE[f] = ln(1.0 + 90.0 * sqrt(sq / frameLen)).toFloat()
        }
        val onset = FloatArray(nFrames)
        for (f in 1 until nFrames) onset[f] = (logE[f] - logE[f - 1]).coerceAtLeast(0f)
        val sorted = onset.copyOf().apply { sort() }
        val p96 = sorted[(nFrames * 0.96f).toInt().coerceIn(0, nFrames - 1)].coerceAtLeast(0.03f)
        for (f in 0 until nFrames) onset[f] = (onset[f] / p96).coerceIn(0f, 1.5f)
        return onset
    }

    private suspend fun encodeCompactM4a(ctx: Context, pcm16k: FloatArray): ByteArray? {
        val tmpFile = File(ctx.cacheDir, "fa_enc_${System.nanoTime()}.m4a")
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val encFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, TARGET_SR, 1).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 24_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            encoder = enc
            enc.configure(encFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()

            val mux = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var trackIdx = -1
            val info = MediaCodec.BufferInfo()
            val scratch = ByteArray(4096)
            var sampleOff = 0
            var inDone = false
            var outDone = false
            val totalSamples = pcm16k.size

            while (!outDone) {
                currentCoroutineContext().ensureActive()
                if (!inDone) {
                    val inIdx = enc.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = enc.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            if (sampleOff >= totalSamples) {
                                enc.queueInputBuffer(inIdx, 0, 0, (sampleOff * 1_000_000L) / TARGET_SR, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                val maxSmp = minOf(1024, totalSamples - sampleOff, inBuf.capacity() / 2)
                                var bi = 0
                                for (i in 0 until maxSmp) {
                                    val s = (pcm16k[sampleOff + i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
                                    scratch[bi++] = (s and 0xFF).toByte()
                                    scratch[bi++] = ((s ushr 8) and 0xFF).toByte()
                                }
                                inBuf.put(scratch, 0, bi)
                                val ptsUs = (sampleOff * 1_000_000L) / TARGET_SR
                                enc.queueInputBuffer(inIdx, 0, bi, ptsUs, 0)
                                sampleOff += maxSmp
                            }
                        }
                    }
                }
                while (true) {
                    val outIdx = enc.dequeueOutputBuffer(info, if (inDone) 5_000L else 0L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (!muxerStarted) {
                                trackIdx = mux.addTrack(enc.outputFormat)
                                mux.start()
                                muxerStarted = true
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = enc.getOutputBuffer(outIdx)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                            if (info.size > 0 && muxerStarted && outBuf != null) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                mux.writeSampleData(trackIdx, outBuf, info)
                            }
                            val eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            enc.releaseOutputBuffer(outIdx, false)
                            if (eos) { outDone = true; break }
                        }
                        else -> break
                    }
                }
            }
            if (muxerStarted) { mux.stop(); muxerStarted = false }
            mux.release(); muxer = null
            val bytes = if (tmpFile.exists() && tmpFile.length() in 1024L..12_000_000L) tmpFile.readBytes() else null
            return bytes
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { tmpFile.delete() }
        }
    }

    private fun buildWav8kFallback(pcm16k: FloatArray): ByteArray {
        val n8 = pcm16k.size / 2
        val dataBytes = n8 * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun le32(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF); out.write((v ushr 16) and 0xFF); out.write((v ushr 24) and 0xFF) }
        fun le16(v: Int) { out.write(v and 0xFF); out.write((v ushr 8) and 0xFF) }
        out.write("RIFF".toByteArray(Charsets.US_ASCII)); le32(36 + dataBytes)
        out.write("WAVEfmt ".toByteArray(Charsets.US_ASCII)); le32(16); le16(1); le16(1)
        le32(8000); le32(16000); le16(2); le16(16)
        out.write("data".toByteArray(Charsets.US_ASCII)); le32(dataBytes)
        for (i in 0 until n8) {
            val v = ((pcm16k[i * 2] + pcm16k[i * 2 + 1]) * 0.5f).coerceIn(-1f, 1f)
            val s = (v * 32767f).roundToInt().coerceIn(-32768, 32767)
            le16(s)
        }
        return out.toByteArray()
    }

    private suspend fun callGeminiAudio(
        slot: ResolvedProviderSlot,
        audioB64: String,
        mimeType: String,
        sysPrompt: String,
        userPrompt: String
    ): String {
        var base = slot.baseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) base = "https://$base"
        val primaryModel = slot.model.trim().removePrefix("models/").ifEmpty { "gemini-2.5-flash" }
        val modelsToTry = buildList {
            add(primaryModel)
            for (fb in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")) {
                if (none { it.equals(fb, ignoreCase = true) }) add(fb)
            }
        }

        fun makePayload(withJsonMime: Boolean): JSONObject {
            val gen = JSONObject()
                .put("temperature", 0.05)
                .put("maxOutputTokens", 16384)
            if (withJsonMime) gen.put("responseMimeType", "application/json")
            val userParts = JSONArray()
                .put(JSONObject().put("inlineData", JSONObject().put("mimeType", mimeType).put("data", audioB64)))
                .put(JSONObject().put("text", userPrompt))
            return JSONObject()
                .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))))
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", userParts)))
                .put("generationConfig", gen)
        }

        val payloadJson = makePayload(true).toString()
        val payloadPlain by lazy { makePayload(false).toString() }

        fun exec(modelId: String, withJsonMime: Boolean): Pair<Int, String> {
            val url = "$base/v1beta/models/$modelId:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", slot.apiKey.trim())
                .post((if (withJsonMime) payloadJson else payloadPlain).toRequestBody(JSON_MEDIA))
                .build()
            return try {
                httpClient.newCall(req).execute().use { r ->
                    val txt = r.body?.string().orEmpty()
                    val json = runCatching { JSONObject(txt) }.getOrNull()
                    if (!r.isSuccessful) {
                        val msg = json?.optJSONObject("error")?.optString("message")?.take(140) ?: "HTTP ${r.code}"
                        return r.code to msg
                    }
                    val out = json?.optJSONArray("candidates")?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                        ?.let { pts ->
                            buildString {
                                for (i in 0 until pts.length()) {
                                    val po = pts.optJSONObject(i) ?: continue
                                    if (po.optBoolean("thought", false)) continue
                                    po.optString("text").takeIf { it.isNotEmpty() }?.let { append(it) }
                                }
                            }
                        }.orEmpty()
                    r.code to THINK_RX.replace(out, "").trim()
                }
            } catch (e: IOException) {
                -1 to (e.message?.take(120) ?: "Network error")
            }
        }

        var lastCode = -1
        var lastMsg = "Unknown error"
        for ((mIdx, modelId) in modelsToTry.withIndex()) {
            val maxAttempts = if (mIdx == 0) 2 else 1
            for (attempt in 0 until maxAttempts) {
                currentCoroutineContext().ensureActive()
                var res = exec(modelId, true)
                if (res.first == 400 || res.first == 422) {
                    res = exec(modelId, false)
                }
                if (res.first in 200..299 && res.second.isNotBlank()) {
                    return res.second
                }
                lastCode = res.first
                lastMsg = if (res.first in 200..299) "Empty alignment" else res.second
                if (lastCode == 401 || lastCode == 403) {
                    throw IllegalStateException("Gemini ($lastCode): $lastMsg")
                }
                val isTransient = lastCode == 429 || lastCode == 500 || lastCode == 502 || lastCode == 503 || lastCode == 504 || lastCode == -1
                if (isTransient && attempt + 1 < maxAttempts) {
                    delay(1800L)
                } else {
                    break
                }
            }
            if (mIdx < modelsToTry.lastIndex) {
                delay(400L)
            }
        }
        throw IllegalStateException(
            if (lastCode > 0) "Gemini ($lastCode): $lastMsg" else "Gemini: $lastMsg"
        )
    }

    private fun parseAlignedWordsJson(raw: String): Map<Int, List<Pair<Double, Double>>> {
        val cleaned = raw.trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val out = LinkedHashMap<Int, List<Pair<Double, Double>>>()

        fun consumeItem(o: JSONObject) {
            val idx = o.optInt("i", -1)
            if (idx < 0) return
            val wArr = o.optJSONArray("w") ?: return
            val pairs = ArrayList<Pair<Double, Double>>(wArr.length())
            for (k in 0 until wArr.length()) {
                val p = wArr.optJSONArray(k)
                if (p != null && p.length() >= 2) {
                    val s = p.optDouble(0, Double.NaN)
                    val e = p.optDouble(1, Double.NaN)
                    if (s.isFinite() && e.isFinite() && s >= 0.0) pairs.add(s to e)
                }
            }
            if (pairs.isNotEmpty()) out[idx] = pairs
        }

        val sIdx = cleaned.indexOf('{')
        val eIdx = cleaned.lastIndexOf('}')
        if (sIdx >= 0 && eIdx > sIdx) {
            runCatching {
                val root = JSONObject(cleaned.substring(sIdx, eIdx + 1))
                val arr = root.optJSONArray("items") ?: root.optJSONArray("lines")
                if (arr != null) {
                    for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { consumeItem(it) }
                }
            }
            if (out.isNotEmpty()) return out
        }

        // Recovery scanner if response was slightly truncated
        var inStr = false; var esc = false; var depth = 0; var objStart = -1
        for (p in cleaned.indices) {
            val ch = cleaned[p]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> { if (depth == 0) objStart = p; depth++ }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            runCatching { JSONObject(cleaned.substring(objStart, p + 1)) }.getOrNull()?.let { consumeItem(it) }
                            objStart = -1
                        }
                    }
                }
            }
        }
        return out
    }

    private fun snapToLocalOnset(rawMs: Long, minMs: Long, maxMs: Long, onset: FloatArray): Long {
        if (onset.isEmpty()) return rawMs.coerceIn(minMs, maxMs)
        val centerF = (rawMs / 10L).toInt().coerceIn(0, onset.lastIndex)
        val loF = ((maxOf(minMs, rawMs - 90L)) / 10L).toInt().coerceIn(0, onset.lastIndex)
        val hiF = ((minOf(maxMs, rawMs + 90L)) / 10L).toInt().coerceIn(loF, onset.lastIndex)
        var bestF = centerF
        var bestScore = onset[centerF]
        for (f in loF..hiF) {
            val distPen = abs(f - centerF) * 0.035f
            val sc = onset[f] - distPen
            if (sc > bestScore) { bestScore = sc; bestF = f }
        }
        return if (onset[bestF] >= 0.42f && bestScore > onset[centerF] + 0.16f) {
            (bestF * 10L).coerceIn(minMs, maxMs)
        } else {
            rawMs.coerceIn(minMs, maxMs)
        }
    }

    private fun splitWordIntoSyllables(word: String, startMs: Long, endMs: Long, spaceAfterWord: Boolean): List<LyricSyllable> {
        val parts = LyricsEditorCodec.splitWordAuto(word).ifEmpty { listOf(word) }
        if (parts.size == 1) {
            return listOf(LyricSyllable(word, startMs, maxOf(startMs + 60L, endMs), spaceAfterWord))
        }
        val span = (endMs - startMs).coerceAtLeast(parts.size * 50L)
        val weights = DoubleArray(parts.size) { pIdx ->
            var v = 0; var c = 0
            for (ch in parts[pIdx]) if (ch.isLetter()) { if (LyricsEditorCodec.isVowel(ch)) v++ else c++ }
            val holdBoost = if (pIdx == parts.lastIndex && span > 550L) 0.55 else 0.0
            0.55 + 0.60 * v.coerceAtLeast(1) + 0.12 * c + holdBoost
        }
        val wSum = weights.sum().coerceAtLeast(1.0)
        var acc = 0.0
        return List(parts.size) { pIdx ->
            val s = startMs + ((acc / wSum) * span).toLong()
            acc += weights[pIdx]
            val e = if (pIdx == parts.lastIndex) endMs else (startMs + ((acc / wSum) * span).toLong())
            val sp = (pIdx == parts.lastIndex) && spaceAfterWord
            LyricSyllable(parts[pIdx], s, maxOf(s + 50L, e), sp)
        }
    }

    suspend fun alignWithGemini(
        ctx: Context,
        track: Track,
        baseLyrics: TrackLyrics,
        onProgress: (Float) -> Unit
    ): TrackLyrics {
        val slot = resolveGeminiSlot() ?: throw IllegalStateException("No Gemini API key")
        val app = ctx.applicationContext

        onProgress(0.06f)
        val pcm16k = decodeMono16k(app, track) ?: throw IllegalStateException("Could not decode audio")
        val audioDurMs = (pcm16k.size.toLong() * 1000L) / TARGET_SR
        onProgress(0.22f)

        val onset = computeOnsetEnvelope10ms(pcm16k)
        val m4a = encodeCompactM4a(app, pcm16k)
        val (audioBytes, mime) = if (m4a != null) (m4a to "audio/mp4") else (buildWav8kFallback(pcm16k) to "audio/wav")
        val audioB64 = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
        onProgress(0.42f)

        val lines = baseLyrics.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }

        val realIndices = lines.indices.filter { !lines[it].isInterlude && lines[it].text.isNotBlank() && lines[it].startMs >= 0L }
        if (realIndices.isEmpty()) return baseLyrics

        val sysPrompt = buildString {
            appendLine("You are a precision vocal forced-alignment engine for karaoke lyrics.")
            appendLine("Listen carefully to the attached song audio and align EVERY word of each numbered lyric line to the exact timestamps in seconds when the vocalist sings it.")
            appendLine("Rules:")
            appendLine("- Each input line has an approximate LRC anchor [startSec..maxEndSec] and its exact words.")
            appendLine("- Hold stretched vowels/melismas (like 'so-o-o', 'brea-a-athe') until the voice actually moves to the next word or stops.")
            appendLine("- Do NOT stretch a word across instrumental breaks or breath pauses — end the word when singing stops.")
            appendLine("- Keep timestamps strictly monotonic within each line and aligned to the real vocals.")
            appendLine("- Return ONLY compact raw JSON (no markdown, no explanation):")
            appendLine("""{"items":[{"i":0,"w":[[12.35,12.60],[12.60,13.15]]}]}""")
            appendLine("- `w` MUST have the EXACT same number of [startSec,endSec] pairs as the words in line `i` (2 decimal places).")
        }

        val userPrompt = buildString {
            appendLine("Song: ${track.artist} - ${track.title} (duration ${String.format(Locale.US, "%.2f", audioDurMs / 1000.0)}s)")
            appendLine("Lines to align:")
            for (idx in realIndices) {
                val ln = lines[idx]
                val sSec = ln.startMs / 1000.0
                val capMs = nextRealStart[idx].takeIf { it > ln.startMs + 200L } ?: minOf(audioDurMs, ln.startMs + 8_500L)
                val eSec = minOf(capMs, ln.startMs + 14_000L) / 1000.0
                val words = ln.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                append(idx).append(" [")
                    .append(String.format(Locale.US, "%.2f", sSec)).append("..")
                    .append(String.format(Locale.US, "%.2f", eSec)).append("] (")
                    .append(words.size).append("w): ")
                    .appendLine(words.joinToString(" "))
            }
        }

        val rawResp = callGeminiAudio(slot, audioB64, mime, sysPrompt, userPrompt)
        onProgress(0.86f)

        val parsed = parseAlignedWordsJson(rawResp)
        val outLines = lines.toMutableList()
        var matchedLines = 0
        var hasSubWord = false

        for (idx in realIndices) {
            val ln = lines[idx]
            val words = ln.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val rawPairs = parsed[idx]
            if (rawPairs == null || rawPairs.isEmpty()) continue

            val capEndMs = nextRealStart[idx].takeIf { it > ln.startMs + 200L } ?: minOf(audioDurMs, ln.startMs + 9_500L)
            val isMsUnits = ln.startMs >= 2000L && rawPairs[0].first > (ln.startMs * 0.4)
            val mult = if (isMsUnits) 1.0 else 1000.0

            val normPairs = ArrayList<Pair<Long, Long>>(words.size)
            val countUse = minOf(words.size, rawPairs.size)
            var prevEnd = maxOf(0L, ln.startMs - 850L)

            for (w in 0 until countUse) {
                val rawS = (rawPairs[w].first * mult).roundToInt().toLong()
                val rawE = (rawPairs[w].second * mult).roundToInt().toLong()
                val minS = if (w == 0) maxOf(0L, ln.startMs - 800L) else prevEnd
                val maxS = (capEndMs - (words.size - w) * 55L).coerceAtLeast(minS)
                val sSnapped = snapToLocalOnset(rawS, minS, maxS, onset)
                val maxE = if (w == words.lastIndex) maxOf(sSnapped + 100L, capEndMs + 250L) else (capEndMs - (words.size - w - 1) * 55L).coerceAtLeast(sSnapped + 60L)
                val eClamped = rawE.coerceIn(sSnapped + 65L, maxOf(sSnapped + 70L, maxE))
                normPairs.add(sSnapped to eClamped)
                prevEnd = eClamped
            }
            if (normPairs.size < words.size && normPairs.isNotEmpty()) {
                val remWords = words.size - normPairs.size
                val tailStart = normPairs.last().second
                val tailEnd = maxOf(tailStart + remWords * 160L, minOf(capEndMs, tailStart + remWords * 450L))
                val stepMs = ((tailEnd - tailStart) / remWords).coerceAtLeast(80L)
                for (r in 0 until remWords) {
                    val s = tailStart + r * stepMs
                    normPairs.add(s to (s + stepMs))
                }
            }

            if (normPairs.size == words.size) {
                val syls = ArrayList<LyricSyllable>(words.size * 2)
                for (w in words.indices) {
                    val (ws, we) = normPairs[w]
                    val spAfter = w < words.lastIndex
                    val parts = splitWordIntoSyllables(words[w], ws, we, spAfter)
                    if (parts.size > 1) hasSubWord = true
                    syls.addAll(parts)
                }
                val lineStartNew = minOf(ln.startMs, syls.first().startMs)
                val lineEndNew = maxOf(ln.endMs, syls.last().endMs)
                outLines[idx] = ln.copy(startMs = lineStartNew, endMs = lineEndNew, syllables = syls)
                matchedLines++
            }
        }

        if (matchedLines < (realIndices.size * 0.4f).toInt().coerceAtLeast(1)) {
            throw IllegalStateException("Gemini matched only $matchedLines/${realIndices.size} lines")
        }

        // Proportionally fill any occasional unaligned line so zero lines stay un-highlighted
        for (idx in realIndices) {
            val cur = outLines[idx]
            if (cur.syllables.isEmpty()) {
                val words = cur.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                val cap = nextRealStart[idx].takeIf { it > cur.startMs + 200L } ?: (cur.startMs + 4500L)
                val span = (cap - cur.startMs).coerceIn(300L, 6000L)
                val totalChars = words.sumOf { it.length.coerceAtLeast(1) }.coerceAtLeast(1)
                var acc = 0
                val syls = ArrayList<LyricSyllable>()
                words.forEachIndexed { wIdx, w ->
                    val ws = cur.startMs + (span * acc) / totalChars
                    acc += w.length.coerceAtLeast(1)
                    val we = cur.startMs + (span * acc) / totalChars
                    syls.addAll(splitWordIntoSyllables(w, ws, maxOf(ws + 60L, we), wIdx < words.lastIndex))
                }
                outLines[idx] = cur.copy(syllables = syls)
            }
        }

        onProgress(0.98f)
        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = baseLyrics.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("Gemini", true)) baseSrc else "$baseSrc · Gemini Audio"
        return TrackLyrics(outLines, syncType, newSrc, baseLyrics.credits)
    }
}
