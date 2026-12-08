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

    private class AudioProfile(val onset: FloatArray, val vocEnergy: FloatArray)

    private fun computeAudioProfile10ms(pcm16k: FloatArray): AudioProfile {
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
                hp += hpA * (x - hp); lp += lpA * ((x - hp) - lp); sq += lp * lp
            }
            logE[f] = ln(1.0 + 90.0 * sqrt(sq / frameLen)).toFloat()
        }
        val smoothE = FloatArray(nFrames)
        for (f in 0 until nFrames) {
            val m2 = logE[(f - 2).coerceAtLeast(0)]; val m1 = logE[(f - 1).coerceAtLeast(0)]
            val p1 = logE[(f + 1).coerceAtMost(nFrames - 1)]; val p2 = logE[(f + 2).coerceAtMost(nFrames - 1)]
            smoothE[f] = 0.10f * m2 + 0.22f * m1 + 0.36f * logE[f] + 0.22f * p1 + 0.10f * p2
        }
        val sortedE = smoothE.copyOf().apply { sort() }
        val eLo = sortedE[(nFrames * 0.20f).toInt().coerceIn(0, nFrames - 1)]
        val eHi = sortedE[(nFrames * 0.90f).toInt().coerceIn(0, nFrames - 1)]
        val eSpan = (eHi - eLo).coerceAtLeast(0.08f)
        val vocEnergy = FloatArray(nFrames) { f -> ((smoothE[f] - eLo) / eSpan).coerceIn(0f, 1f) }
        val onset = FloatArray(nFrames)
        for (f in 1 until nFrames) onset[f] = (logE[f] - logE[f - 1]).coerceAtLeast(0f)
        val sortedO = onset.copyOf().apply { sort() }
        val p96 = sortedO[(nFrames * 0.96f).toInt().coerceIn(0, nFrames - 1)].coerceAtLeast(0.03f)
        for (f in 0 until nFrames) onset[f] = (onset[f] / p96).coerceIn(0f, 1.5f)
        return AudioProfile(onset, vocEnergy)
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
        userPrompt: String,
        preferredModel: String? = null
    ): Pair<String, String> {
        var base = slot.baseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
        if (!base.startsWith("http://", true) && !base.startsWith("https://", true)) base = "https://$base"
        val primaryModel = slot.model.trim().removePrefix("models/").ifEmpty { "gemini-2.5-flash" }
        val modelsToTry = buildList {
            if (!preferredModel.isNullOrBlank()) add(preferredModel)
            if (none { it.equals(primaryModel, ignoreCase = true) }) add(primaryModel)
            for (fb in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")) {
                if (none { it.equals(fb, ignoreCase = true) }) add(fb)
            }
        }

        fun makePayload(withJsonMime: Boolean): JSONObject {
            val gen = JSONObject()
                .put("temperature", 0.0)
                .put("maxOutputTokens", 8192)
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
                    return res.second to modelId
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

    private fun snapToLocalOnset(
        rawMs: Long, minMs: Long, maxMs: Long, onset: FloatArray, radiusMs: Long = 70L
    ): Long {
        if (onset.isEmpty() || minMs >= maxMs) return rawMs.coerceIn(minMs, maxOf(minMs, maxMs))
        val clamped = rawMs.coerceIn(minMs, maxMs)
        val centerF = (clamped / 10L).toInt().coerceIn(0, onset.lastIndex)
        val loF = (maxOf(minMs, clamped - radiusMs) / 10L).toInt().coerceIn(0, onset.lastIndex)
        val hiF = (minOf(maxMs, clamped + radiusMs) / 10L).toInt().coerceIn(loF, onset.lastIndex)
        var bestF = centerF; var bestScore = onset[centerF]
        for (f in loF..hiF) {
            val sc = onset[f] - abs(f - centerF) * 0.045f
            if (sc > bestScore) { bestScore = sc; bestF = f }
        }
        return if (onset[bestF] >= 0.45f && bestScore > onset[centerF] + 0.18f) {
            (bestF * 10L).coerceIn(minMs, maxMs)
        } else clamped
    }

    private fun wordPhoneticWeight(word: String, isLastWord: Boolean): Double {
        var v = 0; var c = 0
        for (ch in word) if (ch.isLetter()) { if (LyricsEditorCodec.isVowel(ch)) v++ else c++ }
        return 0.65 + 0.65 * v.coerceAtLeast(1) + 0.14 * c + (if (isLastWord) 0.35 else 0.0)
    }

    private fun alignLineByVocalEnergy(
        words: List<String>, availStart: Long, strictCapEnd: Long, anchorStart: Long, profile: AudioProfile
    ): List<Pair<Long, Long>> {
        val winEnd = maxOf(availStart + words.size * 35L, strictCapEnd)
        val winSpan = (winEnd - availStart).coerceAtLeast(words.size * 35L)
        val minStep = (winSpan / words.size.coerceAtLeast(1)).coerceIn(30L, 55L)
        var actStart = anchorStart.coerceIn(availStart, maxOf(availStart, winEnd - words.size * minStep))
        var actEnd = minOf(winEnd, actStart + maxOf(words.size * 520L, 4200L))
        if (profile.vocEnergy.isNotEmpty()) {
            val lastF = profile.vocEnergy.lastIndex
            val scanLoF = (maxOf(availStart, anchorStart - 250L) / 10L).toInt().coerceIn(0, lastF)
            val scanHiF = (minOf(winEnd, anchorStart + 9000L) / 10L).toInt().coerceIn(scanLoF, lastF)
            var firstActive = -1; var lastActive = -1
            for (f in scanLoF..scanHiF) {
                if (profile.vocEnergy[f] >= 0.22f) {
                    if (firstActive < 0) firstActive = f
                    lastActive = f
                }
            }
            if (firstActive >= 0 && lastActive > firstActive) {
                val candS = (firstActive * 10L).coerceIn(availStart, maxOf(availStart, winEnd - words.size * minStep))
                val candE = ((lastActive + 4) * 10L).coerceIn(candS + words.size * minStep, winEnd)
                if (candE - candS >= minOf(winEnd - candS, words.size * 150L)) {
                    actStart = candS; actEnd = candE
                }
            }
        }
        val span = (actEnd - actStart).coerceAtLeast(words.size * minStep)
        val weights = DoubleArray(words.size) { i -> wordPhoneticWeight(words[i], i == words.lastIndex) }
        val wSum = weights.sum().coerceAtLeast(1.0)
        val out = ArrayList<Pair<Long, Long>>(words.size)
        var acc = 0.0; var prevEnd = availStart
        for (w in words.indices) {
            val rawS = actStart + ((acc / wSum) * span).toLong()
            acc += weights[w]
            val rawE = if (w == words.lastIndex) actEnd else (actStart + ((acc / wSum) * span).toLong())
            val minS = if (w == 0) availStart else prevEnd
            val maxS = (winEnd - (words.size - w) * minStep).coerceAtLeast(minS)
            val s = snapToLocalOnset(rawS, minS, maxS, profile.onset, 60L)
            val maxE = (winEnd - (words.size - w - 1) * minStep).coerceAtLeast(s + minStep)
            val e = rawE.coerceIn(s + minStep, maxE)
            out.add(s to e); prevEnd = e
        }
        return out
    }

    private fun calibrateChunkLagMs(
        chunkIndices: List<Int>, lines: List<LyricLine>, absRaw: Map<Int, List<Pair<Long, Long>>>, profile: AudioProfile
    ): Long {
        val anchorDiffs = ArrayList<Long>(chunkIndices.size)
        val allWords = ArrayList<Pair<Long, Long>>()
        for (idx in chunkIndices) {
            val pairs = absRaw[idx] ?: continue
            if (pairs.isEmpty()) continue
            anchorDiffs.add(pairs[0].first - lines[idx].startMs)
            allWords.addAll(pairs)
        }
        if (anchorDiffs.isEmpty()) return 0L
        anchorDiffs.sort()
        val centerLag = (-anchorDiffs[anchorDiffs.size / 2]).coerceIn(-6000L, 6000L)
        if (profile.onset.isEmpty() || allWords.isEmpty()) return centerLag
        val loLag = (centerLag - 1600L).coerceAtLeast(-6500L)
        val hiLag = (centerLag + 1600L).coerceAtMost(6500L)
        val lastF = profile.onset.lastIndex
        var bestLag = centerLag; var bestScore = Double.NEGATIVE_INFINITY; var lag = loLag
        while (lag <= hiLag) {
            var score = 0.0
            for (pair in allWords) {
                val ws = pair.first + lag; val we = pair.second + lag
                val fStart = (ws / 10L).toInt()
                if (fStart in 1 until lastF) {
                    score += maxOf(profile.onset[fStart - 1], profile.onset[fStart], profile.onset[fStart + 1]) * 1.15
                }
                val fMid = (((ws + we) / 2L) / 10L).toInt()
                if (fMid in 0..lastF) score += profile.vocEnergy[fMid] * 0.90
            }
            val distSec = (lag - centerLag) / 1000.0
            val normScore = (score / allWords.size.coerceAtLeast(1)) - 0.14 * distSec * distSec
            if (normScore > bestScore) { bestScore = normScore; bestLag = lag }
            lag += 25L
        }
        return bestLag
    }

    private fun normalizeGeminiLine(
        words: List<String>, shiftedPairs: List<Pair<Long, Long>>,
        availStart: Long, strictCapEnd: Long, anchorStart: Long, profile: AudioProfile
    ): List<Pair<Long, Long>>? {
        if (shiftedPairs.size < maxOf(1, (words.size + 1) / 2)) return null
        val winSpan = (strictCapEnd - availStart).coerceAtLeast(words.size * 35L)
        val minStep = (winSpan / words.size.coerceAtLeast(1)).coerceIn(30L, 55L)
        var working = shiftedPairs
        val gStart = working.first().first; val gEnd = working.last().second; val gSpan = gEnd - gStart
        if (words.size >= 3 && gSpan < words.size * 65L && winSpan >= words.size * 150L) return null
        val outOfWindow = gStart > strictCapEnd - words.size * 85L || gEnd < availStart + words.size * 85L ||
            gStart < availStart - 900L || gEnd > strictCapEnd + 1100L
        if (outOfWindow) {
            if (gSpan < words.size * 70L || gSpan > maxOf((winSpan * 1.6).toLong(), 10_000L)) return null
            val fittedSpan = minOf(gSpan, winSpan)
            val targetStart = anchorStart.coerceIn(availStart, maxOf(availStart, strictCapEnd - fittedSpan))
            val scale = if (gSpan > (strictCapEnd - targetStart)) {
                (strictCapEnd - targetStart).toDouble() / gSpan.coerceAtLeast(1L).toDouble()
            } else 1.0
            working = working.map { (s, e) ->
                val ns = targetStart + ((s - gStart) * scale).toLong()
                val ne = targetStart + ((e - gStart) * scale).toLong()
                ns to maxOf(ns + minStep, ne)
            }
        }
        val countUse = minOf(words.size, working.size)
        val normPairs = ArrayList<Pair<Long, Long>>(words.size)
        var prevEnd = availStart; var wallHits = 0
        for (w in 0 until countUse) {
            val rawS = working[w].first; val rawE = working[w].second
            val minS = if (w == 0) availStart else prevEnd
            val maxS = (strictCapEnd - (words.size - w) * minStep).coerceAtLeast(minS)
            if (rawS > maxS + 160L || rawS < minS - 350L) wallHits++
            val sSnapped = snapToLocalOnset(rawS, minS, maxS, profile.onset, 70L)
            val maxE = (strictCapEnd - (words.size - w - 1) * minStep).coerceAtLeast(sSnapped + minStep)
            val eClamped = rawE.coerceIn(sSnapped + minStep, maxE)
            normPairs.add(sSnapped to eClamped); prevEnd = eClamped
        }
        if (words.size >= 4 && wallHits >= (words.size * 0.65f).toInt()) return null
        if (normPairs.size < words.size && normPairs.isNotEmpty()) {
            val remWords = words.size - normPairs.size
            val tailStart = normPairs.last().second
            val tailAvail = (strictCapEnd - tailStart).coerceAtLeast(remWords * minStep)
            val stepMs = (minOf(tailAvail, remWords * 420L).coerceAtLeast(remWords * minStep) / remWords).coerceAtLeast(minStep)
            for (r in 0 until remWords) {
                val s = tailStart + r * stepMs
                val e = if (r == remWords - 1) minOf(strictCapEnd, s + stepMs) else (s + stepMs)
                normPairs.add(s to maxOf(s + minStep, e))
            }
        }
        return if (normPairs.size == words.size) normPairs else null
    }

    private fun splitWordIntoSyllables(word: String, startMs: Long, endMs: Long, spaceAfterWord: Boolean): List<LyricSyllable> {
        val parts = LyricsEditorCodec.splitWordAuto(word).ifEmpty { listOf(word) }
        if (parts.size == 1) return listOf(LyricSyllable(word, startMs, maxOf(startMs + 35L, endMs), spaceAfterWord))
        val span = (endMs - startMs).coerceAtLeast(parts.size * 35L)
        val weights = DoubleArray(parts.size) { pIdx ->
            var v = 0; var c = 0
            for (ch in parts[pIdx]) if (ch.isLetter()) { if (LyricsEditorCodec.isVowel(ch)) v++ else c++ }
            0.55 + 0.60 * v.coerceAtLeast(1) + 0.12 * c + (if (pIdx == parts.lastIndex && span > 550L) 0.55 else 0.0)
        }
        val wSum = weights.sum().coerceAtLeast(1.0)
        var acc = 0.0; var prevE = startMs
        return List(parts.size) { pIdx ->
            val s = maxOf(prevE, startMs + ((acc / wSum) * span).toLong())
            acc += weights[pIdx]
            val targetE = if (pIdx == parts.lastIndex) endMs else (startMs + ((acc / wSum) * span).toLong())
            val e = maxOf(s + 30L, targetE); prevE = e
            LyricSyllable(parts[pIdx], s, e, (pIdx == parts.lastIndex) && spaceAfterWord)
        }
    }

    private suspend fun alignChunksWithGemini(
        app: Context, slot: ResolvedProviderSlot, track: Track, pcm16k: FloatArray,
        audioDurMs: Long, profile: AudioProfile, lines: List<LyricLine>,
        realIndices: List<Int>, nextRealStart: LongArray, onProgress: (Float) -> Unit
    ): Map<Int, List<Pair<Long, Long>>> {
        val chunks = ArrayList<List<Int>>()
        var ci = 0
        while (ci < realIndices.size) {
            val chunk = ArrayList<Int>(14)
            val firstStart = lines[realIndices[ci]].startMs
            while (ci < realIndices.size && chunk.size < 14) {
                val i = realIndices[ci]; val ln = lines[i]
                val capEnd = nextRealStart[i].takeIf { it > ln.startMs + 200L } ?: minOf(audioDurMs, ln.startMs + 8_500L)
                if (chunk.isNotEmpty() && (minOf(capEnd, ln.startMs + 12_000L) - firstStart) > 48_000L) break
                chunk.add(i); ci++
            }
            if (chunk.isNotEmpty()) chunks.add(chunk)
        }
        val sysPrompt = buildString {
            appendLine("You are a precision vocal forced-alignment engine for karaoke lyrics.")
            appendLine("Align EVERY word of each numbered line to exact seconds from the START of this audio clip (0.00s).")
            appendLine("Rules:")
            appendLine("- Use decimal SECONDS from 0.00 to clip duration, NEVER MM:SS.")
            appendLine("- Start each word at the EXACT BEGINNING (onset) when singing starts, NOT at the end.")
            appendLine("- Keep words inside the actual vocal phrase; hold melismas, do NOT stretch across instrumental breaks.")
            appendLine("- Return ONLY compact raw JSON (no markdown): {\"items\":[{\"i\":0,\"w\":[[2.35,2.60],[2.60,3.15]]}]}")
            appendLine("- `w` MUST have the EXACT same number of [startSec,endSec] pairs as words in line `i`.")
        }
        val calibratedByLine = HashMap<Int, List<Pair<Long, Long>>>(realIndices.size)
        var workingModel: String? = null
        var lastChunkError: Throwable? = null
        for ((chunkIdx, chunk) in chunks.withIndex()) {
            currentCoroutineContext().ensureActive()
            val firstIdx = chunk.first(); val lastIdx = chunk.last()
            val winStartMs = maxOf(0L, lines[firstIdx].startMs - 2_000L)
            val lastCapMs = nextRealStart[lastIdx].takeIf { it > lines[lastIdx].startMs + 200L } ?: minOf(audioDurMs, lines[lastIdx].startMs + 8_500L)
            val winEndMs = minOf(audioDurMs, minOf(lastCapMs, lines[lastIdx].startMs + 13_000L) + 2_000L)
            val sSample = ((winStartMs * TARGET_SR) / 1000L).toInt().coerceIn(0, pcm16k.size)
            val eSample = ((winEndMs * TARGET_SR) / 1000L).toInt().coerceIn(sSample, pcm16k.size)
            if (eSample - sSample < TARGET_SR / 2) continue
            val chunkPcm = pcm16k.copyOfRange(sSample, eSample)
            val actualWinStartMs = (sSample.toLong() * 1000L) / TARGET_SR
            val chunkDurSec = ((chunkPcm.size.toLong() * 1000L) / TARGET_SR) / 1000.0
            val m4a = encodeCompactM4a(app, chunkPcm)
            val (audioBytes, mime) = if (m4a != null) (m4a to "audio/mp4") else (buildWav8kFallback(chunkPcm) to "audio/wav")
            val audioB64 = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
            val userPrompt = buildString {
                appendLine("Song: ${track.artist} - ${track.title} (clip ${chunkIdx + 1}/${chunks.size}, dur ${String.format(Locale.US, "%.2f", chunkDurSec)}s)")
                appendLine("Lines (timestamps in seconds 0.00..${String.format(Locale.US, "%.2f", chunkDurSec)}):")
                for (i in chunk) {
                    val ln = lines[i]
                    val capMs = nextRealStart[i].takeIf { it > ln.startMs + 200L } ?: minOf(audioDurMs, ln.startMs + 8_500L)
                    val locS = maxOf(0.0, (ln.startMs - actualWinStartMs) / 1000.0)
                    val locE = minOf(chunkDurSec, (minOf(capMs, ln.startMs + 13_000L) - actualWinStartMs) / 1000.0)
                    val words = ln.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                    append(i).append(" [").append(String.format(Locale.US, "%.2f", locS)).append("..")
                        .append(String.format(Locale.US, "%.2f", maxOf(locS + 0.3, locE))).append("] (")
                        .append(words.size).append("w): ").appendLine(words.joinToString(" "))
                }
            }
            val callRes = runCatching { callGeminiAudio(slot, audioB64, mime, sysPrompt, userPrompt, preferredModel = workingModel) }
            val ok = callRes.getOrNull()
            if (ok == null) {
                val ex = callRes.exceptionOrNull()
                if (ex is CancellationException) throw ex
                if ("(401)" in ex?.message.orEmpty() || "(403)" in ex?.message.orEmpty()) throw ex!!
                lastChunkError = ex
            } else {
                workingModel = ok.second
                val parsed = parseAlignedWordsJson(ok.first)
                if (parsed.isNotEmpty()) {
                    val firstVals = chunk.mapNotNull { parsed[it]?.firstOrNull()?.first }
                    val msThresh = maxOf((audioDurMs / 1000.0) * 1.5, 600.0)
                    val mult = if (firstVals.isNotEmpty() && firstVals.count { it > msThresh } > firstVals.size / 2) 1.0 else 1000.0
                    var baseOffsetMs = actualWinStartMs
                    if (actualWinStartMs >= 5_000L) {
                        val relErrs = ArrayList<Long>(); val absErrs = ArrayList<Long>()
                        for (i in chunk) {
                            val r0 = parsed[i]?.firstOrNull()?.first ?: continue
                            val rawMs = (r0 * mult).roundToInt().toLong()
                            relErrs.add(abs((rawMs + actualWinStartMs) - lines[i].startMs))
                            absErrs.add(abs(rawMs - lines[i].startMs))
                        }
                        if (relErrs.isNotEmpty()) {
                            relErrs.sort(); absErrs.sort()
                            if (absErrs[absErrs.size / 2] + 2_500L < relErrs[relErrs.size / 2]) baseOffsetMs = 0L
                        }
                    }
                    val chunkAbsRaw = LinkedHashMap<Int, List<Pair<Long, Long>>>(chunk.size)
                    for (i in chunk) {
                        val rp = parsed[i]?.takeIf { it.isNotEmpty() } ?: continue
                        chunkAbsRaw[i] = rp.map { (s0, e0) ->
                            val sMs = baseOffsetMs + (s0 * mult).roundToInt().toLong()
                            val eMs = baseOffsetMs + (e0 * mult).roundToInt().toLong()
                            sMs to maxOf(sMs + 40L, eMs)
                        }
                    }
                    val lagMs = calibrateChunkLagMs(chunk, lines, chunkAbsRaw, profile)
                    for ((i, pairs) in chunkAbsRaw) {
                        calibratedByLine[i] = pairs.map { (s0, e0) -> (s0 + lagMs) to maxOf(s0 + lagMs + 40L, e0 + lagMs) }
                    }
                }
            }
            onProgress(0.24f + 0.66f * ((chunkIdx + 1).toFloat() / chunks.size.coerceAtLeast(1).toFloat()))
        }
        if (calibratedByLine.size < (realIndices.size * 0.35f).toInt().coerceAtLeast(1)) {
            throw (lastChunkError ?: IllegalStateException("Gemini matched only ${calibratedByLine.size}/${realIndices.size} lines"))
        }
        return calibratedByLine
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
        onProgress(0.18f)
        val profile = computeAudioProfile10ms(pcm16k)
        onProgress(0.22f)

        val lines = baseLyrics.lines
        val nextRealStart = LongArray(lines.size) { -1L }
        var upcoming = -1L
        for (i in lines.lastIndex downTo 0) {
            nextRealStart[i] = upcoming
            if (!lines[i].isInterlude && lines[i].startMs >= 0L) upcoming = lines[i].startMs
        }
        val realIndices = lines.indices.filter { !lines[it].isInterlude && lines[it].text.isNotBlank() && lines[it].startMs >= 0L }
        if (realIndices.isEmpty()) return baseLyrics

        val calibratedByLine = alignChunksWithGemini(
            app, slot, track, pcm16k, audioDurMs, profile, lines, realIndices, nextRealStart, onProgress
        )

        val outLines = lines.toMutableList()
        var hasSubWord = false
        var prevLineEndMs = 0L
        for (idx in realIndices) {
            val ln = lines[idx]
            val words = ln.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val availStart = maxOf(prevLineEndMs, ln.startMs - 700L)
            val nextStart = nextRealStart[idx]
            val strictCapEnd = if (nextStart > ln.startMs + 220L) {
                maxOf(availStart + words.size * 35L, nextStart - 20L)
            } else {
                maxOf(availStart + words.size * 35L, minOf(audioDurMs, ln.startMs + 11_000L))
            }
            val normPairs = calibratedByLine[idx]?.let {
                normalizeGeminiLine(words, it, availStart, strictCapEnd, ln.startMs, profile)
            } ?: alignLineByVocalEnergy(words, availStart, strictCapEnd, ln.startMs, profile)

            val syls = ArrayList<LyricSyllable>(words.size * 2)
            for (w in words.indices) {
                val (ws, we) = normPairs[w]
                val parts = splitWordIntoSyllables(words[w], ws, we, w < words.lastIndex)
                if (parts.size > 1) hasSubWord = true
                syls.addAll(parts)
            }
            val cleanSyls = ArrayList<LyricSyllable>(syls.size)
            var sCursor = prevLineEndMs
            for ((sIdx, sy) in syls.withIndex()) {
                val rem = syls.size - sIdx
                val maxS = (strictCapEnd - rem * 25L).coerceAtLeast(sCursor)
                val s0 = sy.startMs.coerceIn(sCursor, maxS)
                val maxE = (strictCapEnd - (rem - 1) * 25L).coerceAtLeast(s0 + 25L)
                val e0 = sy.endMs.coerceIn(s0 + 25L, maxE)
                cleanSyls.add(sy.copy(startMs = s0, endMs = e0))
                sCursor = e0
            }
            if (cleanSyls.isNotEmpty()) {
                outLines[idx] = ln.copy(startMs = cleanSyls.first().startMs, endMs = cleanSyls.last().endMs, syllables = cleanSyls)
                prevLineEndMs = cleanSyls.last().endMs
            }
        }
        onProgress(0.98f)
        val syncType = if (hasSubWord) LyricSyncType.SYLLABLE else LyricSyncType.WORD
        val baseSrc = baseLyrics.source.ifBlank { "Local" }
        val newSrc = if (baseSrc.contains("Gemini", true)) baseSrc else "$baseSrc · Gemini Audio"
        return TrackLyrics(outLines, syncType, newSrc, baseLyrics.credits)
    }
}
