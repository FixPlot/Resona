package com.aidj.app

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun AiDjController.synthesizeGeminiTts(ctx: Context, cfg: AiDjConfig, script: String, stamp: Long): File {
    val styleCue = when (cfg.persona) {
        DjPersona.NIGHT_FM -> "warm, calm late-night FM radio host, smooth pacing"
        DjPersona.SPOTIFY_DJ -> "relaxed, warm, charismatic Spotify DJ host, effortless conversational pacing with a brief natural pause between sentences"
        DjPersona.BRO -> "casual, playful and witty friend hosting a music stream"
        DjPersona.CUSTOM -> "natural and expressive personal music DJ"
    }

    fun buildPayload(useShortVoice: Boolean, withMeta: Boolean): JSONObject {
        val part = JSONObject().put("text", script)
        if (withMeta) part.put("speechMetadata", JSONObject().put("style", styleCue))
        val voiceCfg = if (useShortVoice) {
            JSONObject().put("voice", cfg.voice.apiName)
        } else {
            JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", cfg.voice.apiName))
        }
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(part))))
            .put(
                "generationConfig",
                JSONObject()
                    .put("responseModalities", JSONArray().put("AUDIO"))
                    .put("speechConfig", JSONObject().put("voiceConfig", voiceCfg))
            )
    }

    val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTtsModelId}:generateContent"
    val resp = try {
        postJson(url, buildPayload(useShortVoice = false, withMeta = true), timeoutMs = 22_000, stage = "TTS", apiKey = cfg.effectiveTtsKey)
    } catch (e: AiDjController.ApiHttpException) {
        if (e.code != 400) throw e
        try {
            postJson(url, buildPayload(useShortVoice = true, withMeta = true), timeoutMs = 22_000, stage = "TTS", apiKey = cfg.effectiveTtsKey)
        } catch (e2: AiDjController.ApiHttpException) {
            if (e2.code != 400) throw e2
            postJson(url, buildPayload(useShortVoice = false, withMeta = false), timeoutMs = 22_000, stage = "TTS", apiKey = cfg.effectiveTtsKey)
        }
    }

    val parts = resp.optJSONArray("candidates")
        ?.optJSONObject(0)
        ?.optJSONObject("content")
        ?.optJSONArray("parts")
        ?: throw IllegalStateException(AppStrings.current().errNoAudio)

    var b64 = ""
    var mime = "audio/wav"
    for (i in 0 until parts.length()) {
        val inline = parts.optJSONObject(i)?.optJSONObject("inlineData")
        if (inline != null && inline.optString("data").isNotEmpty()) {
            b64 = inline.optString("data")
            mime = inline.optString("mimeType", mime)
            break
        }
    }
    if (b64.isEmpty()) throw IllegalStateException(AppStrings.current().errEmptyAudio)

    val audioBytes = Base64.decode(b64, Base64.DEFAULT)
    val isWav = audioBytes.size >= 4 &&
        audioBytes[0] == 'R'.code.toByte() && audioBytes[1] == 'I'.code.toByte() &&
        audioBytes[2] == 'F'.code.toByte() && audioBytes[3] == 'F'.code.toByte()
    val lowMime = mime.lowercase(Locale.US)
    val isRawPcm = !isWav && (lowMime.contains("pcm") || lowMime.contains("l16"))
    val ext = when {
        isWav || isRawPcm || lowMime.contains("wav") -> "wav"
        lowMime.contains("mpeg") || lowMime.contains("mp3") -> "mp3"
        lowMime.contains("ogg") || lowMime.contains("opus") -> "ogg"
        lowMime.contains("mp4") || lowMime.contains("aac") || lowMime.contains("m4a") -> "m4a"
        else -> "wav"
    }
    val outFile = File(ctx.cacheDir, "dj_speech_$stamp.$ext")
    if (isRawPcm) {
        val rate = Regex("""rate=(\d+)""").find(lowMime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
        writePcmAsWav(audioBytes, rate, outFile)
    } else {
        outFile.writeBytes(audioBytes)
    }
    return outFile
}

internal fun AiDjController.writePcmAsWav(pcm: ByteArray, sampleRate: Int, outFile: File) {
    val totalDataLen = pcm.size + 36
    val byteRate = sampleRate * 2
    val hdr = ByteArray(44)
    hdr[0] = 'R'.code.toByte(); hdr[1] = 'I'.code.toByte(); hdr[2] = 'F'.code.toByte(); hdr[3] = 'F'.code.toByte()
    putLeInt(hdr, 4, totalDataLen)
    hdr[8] = 'W'.code.toByte(); hdr[9] = 'A'.code.toByte(); hdr[10] = 'V'.code.toByte(); hdr[11] = 'E'.code.toByte()
    hdr[12] = 'f'.code.toByte(); hdr[13] = 'm'.code.toByte(); hdr[14] = 't'.code.toByte(); hdr[15] = ' '.code.toByte()
    putLeInt(hdr, 16, 16)
    hdr[20] = 1; hdr[21] = 0
    hdr[22] = 1; hdr[23] = 0
    putLeInt(hdr, 24, sampleRate)
    putLeInt(hdr, 28, byteRate)
    hdr[32] = 2; hdr[33] = 0
    hdr[34] = 16; hdr[35] = 0
    hdr[36] = 'd'.code.toByte(); hdr[37] = 'a'.code.toByte(); hdr[38] = 't'.code.toByte(); hdr[39] = 'a'.code.toByte()
    putLeInt(hdr, 40, pcm.size)

    FileOutputStream(outFile).use { fos ->
        fos.write(hdr)
        fos.write(pcm)
    }
}

internal fun AiDjController.putLeInt(b: ByteArray, off: Int, v: Int) {
    b[off] = (v and 0xFF).toByte()
    b[off + 1] = ((v ushr 8) and 0xFF).toByte()
    b[off + 2] = ((v ushr 16) and 0xFF).toByte()
    b[off + 3] = ((v ushr 24) and 0xFF).toByte()
}

internal suspend fun AiDjController.synthesizeAndroidTts(ctx: Context, lang: DjLanguage, script: String, stamp: Long): File? {
    val ready = ensureAndroidTts(ctx)
    if (!ready) return null
    val tts = androidTts ?: return null
    val locale = if (lang == DjLanguage.RU) Locale("ru", "RU") else Locale.US
    withContext(Dispatchers.Main) {
        runCatching {
            tts.language = locale
            tts.setSpeechRate(1.04f)
        }
    }
    val outFile = File(ctx.cacheDir, "dj_speech_local_$stamp.wav")
    val uid = UUID.randomUUID().toString()
    val done = CompletableDeferred<Boolean>()
    ttsWaiters[uid] = done
    val res = withContext(Dispatchers.Main) {
        tts.synthesizeToFile(script, Bundle(), outFile, uid)
    }
    if (res != TextToSpeech.SUCCESS) {
        ttsWaiters.remove(uid)
        return null
    }
    val ok = try {
        withTimeoutOrNull(12_000L) { done.await() } ?: false
    } finally {
        ttsWaiters.remove(uid)
    }
    return if (ok && outFile.exists() && outFile.length() > 100) outFile else null
}

internal suspend fun AiDjController.ensureAndroidTts(ctx: Context): Boolean = ttsInitMutex.withLock {
    val existing = ttsReadyDeferred
    if (existing != null) {
        val ok = withTimeoutOrNull(5_000L) { existing.await() } ?: false
        if (ok && androidTts != null) return true
        ttsReadyDeferred = null
        runCatching { androidTts?.shutdown() }
        androidTts = null
    }
    val def = CompletableDeferred<Boolean>()
    ttsReadyDeferred = def
    var created: TextToSpeech? = null
    withContext(Dispatchers.Main) {
        created = TextToSpeech(ctx.applicationContext) { status ->
            def.complete(status == TextToSpeech.SUCCESS)
        }
        androidTts = created
    }
    val ok = withTimeoutOrNull(5_000L) { def.await() } ?: false
    if (ok && created != null) {
        withContext(Dispatchers.Main) {
            created?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    utteranceId?.let { ttsWaiters.remove(it)?.complete(true) }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    utteranceId?.let { ttsWaiters.remove(it)?.complete(false) }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    utteranceId?.let { ttsWaiters.remove(it)?.complete(false) }
                }
            })
        }
        true
    } else {
        ttsReadyDeferred = null
        runCatching { created?.shutdown() }
        androidTts = null
        false
    }
}

internal fun AiDjController.fmtTrackMeta(t: Track): String = buildList {
    GenreStore.genreFor(t).takeIf { it.isNotEmpty() }?.let { add("жанр $it") }
    if (t.album.isNotBlank()) add("альбом ${t.album.trim()}")
    if (t.bpm > 0f) add("${t.bpm.toInt()} BPM")
    if (t.key.isNotEmpty()) add("ключ ${t.key}")
    add("энергия ${(t.energy * 100).toInt()}%")
}.joinToString(", ")

private val aiDjTimeoutClients = java.util.concurrent.ConcurrentHashMap<Int, okhttp3.OkHttpClient>()

internal fun AiDjController.postJson(urlStr: String, body: JSONObject, timeoutMs: Int, stage: String = "Gemini", apiKey: String = ""): JSONObject {
    val req = Request.Builder()
        .url(urlStr)
        .apply { if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey) }
        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()
    val cli = if (timeoutMs == 30_000) AiDjController.httpClient else aiDjTimeoutClients.computeIfAbsent(timeoutMs) { ms ->
        AiDjController.httpClient.newBuilder().readTimeout(ms.toLong(), TimeUnit.MILLISECONDS).build()
    }
    return try {
        cli.newCall(req).execute().use { resp ->
            val code = resp.code
            val txt = resp.body?.string().orEmpty()
            val json = runCatching { JSONObject(txt) }.getOrNull()
            if (code !in 200..299) {
                val errMsg = json?.optJSONObject("error")?.optString("message")?.take(140) ?: "HTTP $code"
                throw AiDjController.ApiHttpException(code, "$stage ($code): $errMsg")
            }
            json ?: throw IllegalStateException("$stage: ${AppStrings.current().errBadResponse}")
        }
    } catch (e: java.net.SocketTimeoutException) {
        throw IllegalStateException(String.format(AppStrings.current().errTimeout, stage))
    } catch (e: java.io.IOException) {
        throw IllegalStateException(String.format(AppStrings.current().errNetwork, stage, e.message ?: "offline"))
    }
}
