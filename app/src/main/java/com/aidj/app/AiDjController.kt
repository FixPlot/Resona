package com.aidj.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class AiDjUiState(
    val isSpeaking: Boolean = false,
    val isPreparing: Boolean = false,
    val isLiveLoading: Boolean = false,
    val currentScript: String = "",
    val lastEngine: String = "",
    val lastError: String? = null
)

@OptIn(UnstableApi::class)
object AiDjController {
    private val _uiState = MutableStateFlow(AiDjUiState())
    val uiState = _uiState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var appCtx: Context? = null
    private var deckC: ExoPlayer? = null
    private var safetyJob: Job? = null
    private var cueDropJob: Job? = null
    private var pendingDropCallback: ((Boolean) -> Unit)? = null
    private var currentSpeechCued = false
    private var hasLeadingJingle = false
    private val voiceProc = VoiceRadioProcessor()
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private class ApiHttpException(val code: Int, message: String) : IllegalStateException(message)

    private data class PreparedSpeech(
        val targetTrackId: Long,
        val script: String,
        val file: File,
        val engine: String
    )

    @Volatile private var prepared: PreparedSpeech? = null
    @Volatile private var preparingTrackId: Long = -1L
    @Volatile private var failedPrepTrackId: Long = -1L
    private var prepJob: Job? = null
    private var liveJob: Job? = null
    private val recentScripts = ArrayDeque<String>()

    private var androidTts: TextToSpeech? = null
    private var ttsReadyDeferred: CompletableDeferred<Boolean>? = null
    private val ttsWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    fun init(ctx: Context) {
        if (appCtx == null) appCtx = ctx.applicationContext
    }

    private fun ensureDeckC(ctx: Context): ExoPlayer {
        deckC?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.CONTENT_TYPE_SPEECH)
            .build()
        val rf = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(c: Context, f: Boolean, p: Boolean): AudioSink =
                DefaultAudioSink.Builder(c).setAudioProcessors(arrayOf(voiceProc)).build()
        }
        return ExoPlayer.Builder(ctx, rf).build().apply {
            setAudioAttributes(attrs, false)
            setWakeMode(C.WAKE_MODE_LOCAL)
            addListener(object : Player.Listener {
                private fun scheduleCueDrop() {
                    if (currentSpeechCued || pendingDropCallback == null) return
                    val dur = duration
                    if (dur > 2200L) {
                        currentSpeechCued = true
                        cueDropJob?.cancel()
                        cueDropJob = scope.launch {
                            delay((dur - 1150L).coerceAtLeast(800L))
                            pendingDropCallback?.invoke(true)
                        }
                    }
                }
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (hasLeadingJingle && currentMediaItemIndex == 1) scheduleCueDrop()
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) {
                        if (!hasLeadingJingle || currentMediaItemIndex == 1) scheduleCueDrop()
                    } else if (state == Player.STATE_ENDED) {
                        finishSpeaking()
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    finishSpeaking()
                }
            })
            deckC = this
        }
    }

    fun prepareForUpcoming(current: Track?, next: Track?) {
        val ctx = appCtx ?: return
        val cfg = AiDjStore.config.value
        if (!cfg.enabled || next == null || cfg.effectiveDjKey.isBlank()) return
        if (prepared?.targetTrackId == next.id || preparingTrackId == next.id || failedPrepTrackId == next.id) return

        preparingTrackId = next.id
        prepJob?.cancel()
        _uiState.update { it.copy(isPreparing = true) }

        prepJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    buildSpeech(ctx, cfg, current, next, isVibeShift = false, isStandalone = false)
                }
                if (res != null && preparingTrackId == next.id) {
                    prepared?.file?.let { old -> if (old != res.file) runCatching { old.delete() } }
                    prepared = res
                    failedPrepTrackId = -1L
                    _uiState.update { it.copy(isPreparing = false, lastError = null) }
                } else {
                    failedPrepTrackId = next.id
                    _uiState.update { it.copy(isPreparing = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedPrepTrackId = next.id
                val msg = e.message?.takeIf { it.isNotBlank() } ?: AppStrings.current().errGeminiGeneric
                _uiState.update { it.copy(isPreparing = false, lastError = msg) }
            } finally {
                if (preparingTrackId == next.id) preparingTrackId = -1L
            }
        }
    }

    fun playPreparedForTransition(targetTrackId: Long, isStillRelevant: () -> Boolean = { true }): Boolean {
        val ready = prepared
        if (ready != null && ready.targetTrackId == targetTrackId && ready.file.exists()) {
            prepared = null
            failedPrepTrackId = -1L
            pendingDropCallback = null
            startPlaybackOnDeckC(ready.file, ready.script, ready.engine)
            return true
        }
        if (preparingTrackId == targetTrackId) {
            liveJob?.cancel()
            liveJob = scope.launch {
                val deadline = System.currentTimeMillis() + 18_000L
                while (System.currentTimeMillis() < deadline && preparingTrackId == targetTrackId) {
                    delay(120L)
                }
                val r = prepared
                if (r != null && r.targetTrackId == targetTrackId && r.file.exists() && isStillRelevant()) {
                    prepared = null
                    failedPrepTrackId = -1L
                    pendingDropCallback = null
                    startPlaybackOnDeckC(r.file, r.script, r.engine)
                }
            }
            return true
        }
        return false
    }

    /**
     * Spotify-style Vibe Shift: music is silent while DJ preps & introduces the new vibe,
     * then DJ cues in the new track right on the tail of the speech (or immediately on mute/error).
     */
    fun speakVibeShift(current: Track?, next: Track, onDropTrack: (underVoice: Boolean) -> Unit) {
        val ctx = appCtx ?: run { onDropTrack(false); return }
        val cfg = AiDjStore.config.value
        if (!cfg.enabled || cfg.effectiveDjKey.isBlank()) {
            onDropTrack(false)
            return
        }

        stopSpeaking(keepLoading = true, startPendingTrack = false)
        pendingDropCallback = onDropTrack
        currentSpeechCued = false
        liveJob?.cancel()
        _uiState.update { it.copy(isLiveLoading = true, lastError = null) }

        liveJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    buildSpeech(ctx, cfg, current, next, isVibeShift = true, isStandalone = false)
                }
                if (res != null) {
                    _uiState.update { it.copy(isLiveLoading = false, lastError = null) }
                    startPlaybackOnDeckC(res.file, res.script, res.engine)
                } else {
                    _uiState.update { it.copy(isLiveLoading = false) }
                    val cb = pendingDropCallback; pendingDropCallback = null
                    cb?.invoke(false)
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isLiveLoading = false) }
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: AppStrings.current().errGeminiGeneric
                _uiState.update { it.copy(isLiveLoading = false, lastError = msg) }
                val cb = pendingDropCallback; pendingDropCallback = null
                cb?.invoke(false)
            }
        }
    }

    fun speakLive(current: Track?, next: Track?, isVibeShift: Boolean, isTest: Boolean = false) {
        val ctx = appCtx ?: return
        val cfg = AiDjStore.config.value
        if (!isTest && !cfg.enabled) return
        if (cfg.effectiveDjKey.isBlank()) {
            if (isTest) _uiState.update { it.copy(lastError = AppStrings.current().errNeedDjKey) }
            return
        }

        stopSpeaking(keepLoading = true, startPendingTrack = false)
        pendingDropCallback = null
        currentSpeechCued = false
        liveJob?.cancel()
        _uiState.update { it.copy(isLiveLoading = true, lastError = null) }

        liveJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    buildSpeech(ctx, cfg, current, next, isVibeShift = isVibeShift, isStandalone = (next == null))
                }
                if (res != null) {
                    _uiState.update { it.copy(isLiveLoading = false, lastError = null) }
                    startPlaybackOnDeckC(res.file, res.script, res.engine)
                } else {
                    _uiState.update { it.copy(isLiveLoading = false) }
                }
            } catch (e: CancellationException) {
                _uiState.update { it.copy(isLiveLoading = false) }
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: AppStrings.current().errGeminiGeneric
                _uiState.update { it.copy(isLiveLoading = false, lastError = msg) }
            }
        }
    }

    fun stopSpeaking(keepLoading: Boolean = false, startPendingTrack: Boolean = false) {
        if (!keepLoading) {
            liveJob?.cancel()
            liveJob = null
        }
        safetyJob?.cancel(); safetyJob = null
        cueDropJob?.cancel(); cueDropJob = null
        val cb = if (!keepLoading) {
            val c = pendingDropCallback
            pendingDropCallback = null
            currentSpeechCued = false
            c
        } else null
        deckC?.stop()
        DjEngine.setDucked(false)
        if (startPendingTrack) cb?.invoke(false)
        _uiState.update {
            it.copy(
                isSpeaking = false,
                isLiveLoading = if (keepLoading) it.isLiveLoading else false,
                currentScript = ""
            )
        }
    }

    fun release() {
        prepJob?.cancel()
        liveJob?.cancel()
        safetyJob?.cancel()
        cueDropJob?.cancel()
        pendingDropCallback = null
        deckC?.release()
        deckC = null
        runCatching { androidTts?.stop(); androidTts?.shutdown() }
        androidTts = null
        ttsReadyDeferred = null
    }

    private fun startPlaybackOnDeckC(file: File, script: String, engine: String) {
        val ctx = appCtx ?: return
        safetyJob?.cancel()
        cueDropJob?.cancel()
        currentSpeechCued = false
        val p = ensureDeckC(ctx)
        p.stop()
        p.volume = 1.0f
        if (AiDjStore.config.value.playJingle) {
            hasLeadingJingle = true
            val jFile = DjJingle.ensureFile(ctx)
            p.setMediaItems(listOf(MediaItem.fromUri(Uri.fromFile(jFile)), MediaItem.fromUri(Uri.fromFile(file))))
        } else {
            hasLeadingJingle = false
            p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        }
        p.prepare()
        DjEngine.setDucked(true)
        p.play()
        _uiState.update {
            it.copy(
                isSpeaking = true,
                isLiveLoading = false,
                currentScript = script,
                lastEngine = engine
            )
        }
        safetyJob = scope.launch {
            delay(45_000L)
            if (_uiState.value.isSpeaking) finishSpeaking()
        }
    }

    private fun finishSpeaking() {
        safetyJob?.cancel(); safetyJob = null
        cueDropJob?.cancel(); cueDropJob = null
        val cb = pendingDropCallback
        pendingDropCallback = null
        currentSpeechCued = false
        DjEngine.setDucked(false)
        cb?.invoke(false)
        _uiState.update { it.copy(isSpeaking = false, currentScript = "") }
    }

    private suspend fun buildSpeech(
        ctx: Context,
        cfg: AiDjConfig,
        current: Track?,
        next: Track?,
        isVibeShift: Boolean,
        isStandalone: Boolean
    ): PreparedSpeech? {
        val script = generateDjScript(cfg, current, next, isVibeShift, isStandalone).trim()
        if (script.isBlank()) return null

        synchronized(recentScripts) {
            recentScripts.addLast(script)
            while (recentScripts.size > 5) recentScripts.removeFirst()
        }

        runCatching {
            ctx.cacheDir.listFiles { f -> f.name.startsWith("dj_speech_") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(2)
                ?.forEach { it.delete() }
        }

        val targetId = next?.id ?: current?.id ?: 0L
        val stamp = System.currentTimeMillis()
        var outFile: File? = null
        var usedEngine = ""

        var ttsFailReason = ""
        var ttsSrc = "Gemini TTS"
        if (!cfg.economyMode && cfg.effectiveTtsKey.isNotBlank()) {
            val r = runCatching { synthesizeGeminiTts(ctx, cfg, script, stamp) }
            r.getOrNull()?.takeIf { it.exists() && it.length() > 200 }?.let { outFile = it; usedEngine = "${cfg.ttsModel.label} · ${cfg.voice.apiName}" }
                ?: run { ttsFailReason = r.exceptionOrNull()?.message?.take(130).orEmpty() }
        }
        if (outFile == null && (!cfg.economyMode || cfg.economyTts == EconomyTtsEngine.EDGE)) {
            val r = runCatching { EdgeTtsClient.synthesize(ctx, cfg, script, stamp) }
            r.getOrNull()?.takeIf { it.exists() && it.length() > 200 }?.let {
                outFile = it
                usedEngine = if (ttsFailReason.isNotEmpty()) "Edge TTS (авто-резерв) · ${cfg.effectiveEdgeVoice.displayName}"
                else "Edge TTS · ${cfg.effectiveEdgeVoice.displayName}"
            } ?: run {
                if (ttsFailReason.isEmpty()) { ttsSrc = "Edge TTS"; ttsFailReason = r.exceptionOrNull()?.message?.take(130).orEmpty() }
            }
        }
        if (outFile == null) {
            val wav = synthesizeAndroidTts(ctx, cfg.language, script, stamp)
            if (wav != null && wav.exists() && wav.length() > 200) {
                outFile = wav
                usedEngine = if (ttsFailReason.isNotEmpty()) "Android TTS ($ttsSrc: $ttsFailReason)"
                else if (cfg.economyMode) AppStrings.current().engineEconomy else AppStrings.current().engineFallback
            } else if (ttsFailReason.isNotEmpty()) throw IllegalStateException("$ttsSrc: $ttsFailReason")
        }

        return outFile?.let { PreparedSpeech(targetId, script, it, usedEngine) }
            ?: throw IllegalStateException(AppStrings.current().errSpeechFailed)
    }

    private fun generateDjScript(
        cfg: AiDjConfig,
        current: Track?,
        next: Track?,
        isVibeShift: Boolean,
        isStandalone: Boolean
    ): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val timeHint = when (hour) {
            in 0..4 -> if (cfg.language == DjLanguage.RU) "глубокая ночь ($hour:00)" else "late night ($hour:00)"
            in 5..11 -> if (cfg.language == DjLanguage.RU) "утро ($hour:00)" else "morning ($hour:00)"
            in 12..17 -> if (cfg.language == DjLanguage.RU) "день ($hour:00)" else "afternoon ($hour:00)"
            else -> if (cfg.language == DjLanguage.RU) "вечер ($hour:00)" else "evening ($hour:00)"
        }

        val langRule = if (cfg.language == DjLanguage.RU)
            "Отвечай строго на естественном живом русском языке (названия треков и артистов оставляй в оригинале)."
        else
            "Speak strictly in natural, conversational English."

        val personaPrompt = when (cfg.persona) {
            DjPersona.NIGHT_FM ->
                "Ты спокойный, атмосферный ведущий ночной FM-радиостанции. Тёплый тон, без лишней суеты и криков, мягкие переходы между треками."
            DjPersona.SPOTIFY_DJ ->
                "Ты харизматичный персональный AI DJ в стиле Spotify DJ. Бодрый, живой, дружелюбный, любишь ввернуть точный факт из статистики Last.fm слушателя."
            DjPersona.BRO ->
                "Ты свойский диджей-кореш с лёгким юмором и иронией. Говоришь просто, живо, без официоза, можешь по-доброму подколоть про время суток или заезженный трек."
            DjPersona.CUSTOM ->
                cfg.customPrompt.trim().ifEmpty { "Ты живой, харизматичный персональный AI DJ." }
        }

        val sysText = buildString {
            appendLine(personaPrompt)
            appendLine(langRule)
            appendLine("Правила формата (как живой Spotify DJ X):")
            appendLine("- Напиши ТОЛЬКО саму реплику для озвучки вслух: 1–2 коротких, приземлённых разговорных предложения (14–24 слова).")
            appendLine("- Говори просто и по-человечески: без пафоса, без шаблонных восторгов вроде «этот вайб унесёт нас в космос» и без зачитывания цифр BPM в лоб.")
            appendLine("- Если упоминаешь статистику Last.fm, делай это вскользь и естественно, не как отчёт.")
            appendLine("- Никаких звёздочек, эмодзи, кавычек, ремарок вроде *смеётся* или «Диджей:».")
            appendLine("- Не здоровайся каждый раз заново, если эфир уже идёт. Не повторяй прошлые фразы.")
        }

        val lastFmCtx = LastFmStore.buildAiContextPrompt(current, next)
        val userText = buildString {
            appendLine("Сейчас: $timeHint.")
            if (isStandalone) {
                appendLine("Ситуация: короткий выход в эфир поверх текущего трека.")
                current?.let { appendLine("Играет сейчас: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
            } else if (isVibeShift) {
                appendLine("Ситуация: слушатель нажал «Сменить вайб», музыка стихла, и сейчас ты объявляешь смену настроения и сам запускаешь новый трек в эфир.")
                current?.let { appendLine("Только что играло: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
                next?.let { appendLine("Запускаешь новый вайб: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
            } else {
                appendLine("Ситуация: плавное DJ-сведение к следующему треку.")
                current?.let { appendLine("Заканчивается: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
                next?.let { appendLine("Входит в микс: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
            }
            if (lastFmCtx.isNotEmpty()) {
                appendLine()
                appendLine(lastFmCtx)
            }
            val prev = synchronized(recentScripts) { recentScripts.toList() }
            if (prev.isNotEmpty()) {
                appendLine()
                appendLine("Не повторяй эти недавние реплики: ${prev.joinToString(" | ")}")
            }
        }

        val genCfg = JSONObject()
            .put("temperature", 0.92)
            .put("maxOutputTokens", 180)

        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
            .put("generationConfig", genCfg)

        val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.textModel.modelId}:generateContent?key=${cfg.effectiveDjKey}"
        val resp = postJson(url, payload, timeoutMs = 30_000, stage = "DJ")
        val raw = resp.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.let { parts ->
                buildString {
                    for (i in 0 until parts.length()) {
                        parts.optJSONObject(i)?.optString("text")?.let { append(it) }
                    }
                }
            }?.trim().orEmpty()

        if (raw.isBlank()) throw IllegalStateException(AppStrings.current().errEmptyScript)
        return raw.replace(Regex("""[*_`#]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
    }

    private fun synthesizeGeminiTts(ctx: Context, cfg: AiDjConfig, script: String, stamp: Long): File {
        val styleCue = when (cfg.persona) {
            DjPersona.NIGHT_FM -> "warm, calm late-night FM radio host, smooth pacing"
            DjPersona.SPOTIFY_DJ -> "charismatic, warm and upbeat music radio DJ"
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

        val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.ttsModel.modelId}:generateContent?key=${cfg.effectiveTtsKey}"
        val resp = try {
            postJson(url, buildPayload(useShortVoice = false, withMeta = true), timeoutMs = 22_000, stage = "TTS")
        } catch (e: ApiHttpException) {
            if (e.code != 400) throw e
            try {
                postJson(url, buildPayload(useShortVoice = true, withMeta = true), timeoutMs = 22_000, stage = "TTS")
            } catch (e2: ApiHttpException) {
                if (e2.code != 400) throw e2
                postJson(url, buildPayload(useShortVoice = false, withMeta = false), timeoutMs = 22_000, stage = "TTS")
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
        val outFile = File(ctx.cacheDir, "dj_speech_$stamp.wav")
        val isWav = audioBytes.size >= 4 &&
            audioBytes[0] == 'R'.code.toByte() && audioBytes[1] == 'I'.code.toByte() &&
            audioBytes[2] == 'F'.code.toByte() && audioBytes[3] == 'F'.code.toByte()
        val lowMime = mime.lowercase(Locale.US)
        if (!isWav && (lowMime.contains("pcm") || lowMime.contains("l16"))) {
            val rate = Regex("""rate=(\d+)""").find(lowMime)?.groupValues?.get(1)?.toIntOrNull() ?: 24000
            writePcmAsWav(audioBytes, rate, outFile)
        } else {
            outFile.writeBytes(audioBytes)
        }
        return outFile
    }

    private fun writePcmAsWav(pcm: ByteArray, sampleRate: Int, outFile: File) {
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

    private fun putLeInt(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v ushr 8) and 0xFF).toByte()
        b[off + 2] = ((v ushr 16) and 0xFF).toByte()
        b[off + 3] = ((v ushr 24) and 0xFF).toByte()
    }

    private suspend fun synthesizeAndroidTts(ctx: Context, lang: DjLanguage, script: String, stamp: Long): File? {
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

    private suspend fun ensureAndroidTts(ctx: Context): Boolean {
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
        withContext(Dispatchers.Main) {
            androidTts = TextToSpeech(ctx.applicationContext) { status ->
                val ok = status == TextToSpeech.SUCCESS
                if (ok) {
                    androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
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
                def.complete(ok)
            }
        }
        val ok = withTimeoutOrNull(5_000L) { def.await() } ?: false
        if (!ok) {
            ttsReadyDeferred = null
            runCatching { androidTts?.shutdown() }
            androidTts = null
        }
        return ok
    }

    private fun fmtTrackMeta(t: Track): String = buildList {
        if (t.bpm > 0f) add("${t.bpm.toInt()} BPM")
        if (t.key.isNotEmpty()) add("ключ ${t.key}")
        add("энергия ${(t.energy * 100).toInt()}%")
    }.joinToString(", ")

    private fun postJson(urlStr: String, body: JSONObject, timeoutMs: Int, stage: String = "Gemini"): JSONObject {
        val req = Request.Builder()
            .url(urlStr)
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val cli = if (timeoutMs == 30_000) httpClient else httpClient.newBuilder().readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS).build()
        return try {
            cli.newCall(req).execute().use { resp ->
                val code = resp.code
                val txt = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(txt) }.getOrNull()
                if (code !in 200..299) {
                    val errMsg = json?.optJSONObject("error")?.optString("message")?.take(140) ?: "HTTP $code"
                    throw ApiHttpException(code, "$stage ($code): $errMsg")
                }
                json ?: throw IllegalStateException("$stage: ${AppStrings.current().errBadResponse}")
            }
        } catch (e: java.net.SocketTimeoutException) {
            throw IllegalStateException(String.format(AppStrings.current().errTimeout, stage))
        } catch (e: java.io.IOException) {
            throw IllegalStateException(String.format(AppStrings.current().errNetwork, stage, e.message ?: "offline"))
        }
    }
}
