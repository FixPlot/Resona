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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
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

data class PreparedAutoVibe(val sourceTrackId: Long, val plan: DjMoodPlan, val openingTrack: Track, val script: String, val file: File, val engine: String, val durationMs: Long = 0L, val directive: AiMixDirective? = null)

data class DjRequestSynthesis(
    val plan: DjMoodPlan,
    val speechFile: File?,
    val script: String,
    val engine: String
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
    private val voiceProc = VoiceRadioProcessor()
    private val httpClient by lazy { AppHttp.withTimeouts(15, 30, 15) }

    private class ApiHttpException(val code: Int, message: String) : IllegalStateException(message)

    private data class PreparedSpeech(
        val targetTrackId: Long,
        val script: String,
        val file: File,
        val engine: String,
        val durationMs: Long = 0L,
        val directive: AiMixDirective? = null
    )

    private data class ScriptWithDirective(val script: String, val directive: AiMixDirective?)

    @Volatile private var prepared: PreparedSpeech? = null
    @Volatile private var preparingTrackId: Long = -1L
    @Volatile private var failedPrepTrackId: Long = -1L
    private var prepJob: Job? = null
    @Volatile private var preparedAutoVibe: PreparedAutoVibe? = null
    @Volatile private var preparingAutoSourceId: Long = -1L
    @Volatile private var failedAutoSourceId: Long = -1L
    private var autoPrepJob: Job? = null
    @Volatile private var preparedDirective: AiMixDirective? = null
    @Volatile private var preparingDirPair: Pair<Long, Long>? = null
    @Volatile private var failedDirPair: Pair<Long, Long>? = null
    private var dirJob: Job? = null
    private var liveJob: Job? = null
    private val recentScripts = ArrayDeque<String>()
    private val recentWaveLabels = ArrayDeque<String>()
    private val recentWaveArtists = ArrayDeque<String>()
    private val recentWaveTrackIds = ArrayDeque<Long>()

    private fun rememberWave(plan: DjMoodPlan, opener: Track) {
        synchronized(recentWaveLabels) {
            if (plan.label.isNotBlank()) {
                recentWaveLabels.removeAll { it.equals(plan.label, true) }
                recentWaveLabels.addLast(plan.label)
                while (recentWaveLabels.size > 5) recentWaveLabels.removeFirst()
            }
            val arts = (plan.preferredArtists.take(2) + splitTrackArtists(opener.artist).take(1)).distinct()
            for (a in arts) {
                if (a.isNotBlank() && !a.equals("Unknown", true)) {
                    recentWaveArtists.removeAll { it.equals(a, true) }
                    recentWaveArtists.addLast(a)
                }
            }
            while (recentWaveArtists.size > 10) recentWaveArtists.removeFirst()
            recentWaveTrackIds.remove(opener.id)
            recentWaveTrackIds.addLast(opener.id)
            while (recentWaveTrackIds.size > 25) recentWaveTrackIds.removeFirst()
        }
    }

    private val ttsInitMutex = Mutex()
    @Volatile private var androidTts: TextToSpeech? = null
    @Volatile private var ttsReadyDeferred: CompletableDeferred<Boolean>? = null
    private val ttsWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private fun probeSpeechDurationMs(file: File, script: String): Long {
        val mmr = android.media.MediaMetadataRetriever()
        val probed = try {
            mmr.setDataSource(file.absolutePath)
            mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { runCatching { mmr.release() } }
        if (probed in 800L..45_000L) return probed
        val words = script.trim().split(Regex("\\s+")).count { it.isNotEmpty() }.coerceAtLeast(4)
        return (words * 380L).coerceIn(2200L, 18_000L)
    }

    fun peekPreparedDurationMs(targetTrackId: Long): Long? =
        prepared?.takeIf { it.targetTrackId == targetTrackId && it.file.exists() }?.durationMs

    fun peekPreparedAutoVibe(sourceTrackId: Long): PreparedAutoVibe? =
        preparedAutoVibe?.takeIf { it.sourceTrackId == sourceTrackId && it.file.exists() }

    fun peekMixDirective(sourceTrackId: Long, targetTrackId: Long): AiMixDirective? {
        preparedDirective?.takeIf { it.sourceTrackId == sourceTrackId && it.targetTrackId == targetTrackId }?.let { return it }
        prepared?.directive?.takeIf { it.sourceTrackId == sourceTrackId && it.targetTrackId == targetTrackId }?.let { return it }
        preparedAutoVibe?.takeIf { it.sourceTrackId == sourceTrackId && it.openingTrack.id == targetTrackId }?.directive?.let { return it }
        return null
    }

    fun consumeMixDirective(sourceTrackId: Long, targetTrackId: Long): AiMixDirective? {
        val d = preparedDirective
        if (d != null && d.sourceTrackId == sourceTrackId && d.targetTrackId == targetTrackId) {
            preparedDirective = null
            return d
        }
        return peekMixDirective(sourceTrackId, targetTrackId)
    }

    fun rememberActiveDirective(sourceTrackId: Long, targetTrackId: Long, directive: AiMixDirective?) {
        if (directive != null) {
            preparedDirective = directive.copy(sourceTrackId = sourceTrackId, targetTrackId = targetTrackId)
        }
    }

    fun prepareMixDirectiveOnly(current: Track, next: Track, mixLengthMode: MixLengthMode) {
        val cfg = AiDjStore.config.value
        if (!cfg.enabled || cfg.effectiveDjKey.isBlank()) return
        val pair = current.id to next.id
        if (peekMixDirective(current.id, next.id) != null || preparingDirPair == pair || failedDirPair == pair) return
        preparingDirPair = pair
        dirJob?.cancel()
        dirJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    generateMixDirectiveOnly(cfg, current, next, mixLengthMode)
                }
                if (res != null && preparingDirPair == pair) {
                    preparedDirective = res
                    failedDirPair = null
                    DjEngine.onMixDirectiveReady(current.id, next.id)
                } else {
                    failedDirPair = pair
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failedDirPair = pair
            } finally {
                if (preparingDirPair == pair) preparingDirPair = null
            }
        }
    }

    fun playOverMix(file: File, script: String, engine: String) {
        stopSpeaking(keepLoading = true, startPendingTrack = false)
        pendingDropCallback = null
        currentSpeechCued = false
        startPlaybackOnDeckC(file, script, engine)
    }

    private fun pruneSpeechCache(ctx: Context) {
        runCatching {
            val keep = setOfNotNull(prepared?.file?.name, preparedAutoVibe?.file?.name)
            ctx.cacheDir.listFiles { f -> f.name.startsWith("dj_speech_") && f.name !in keep }
                ?.sortedByDescending { it.lastModified() }?.drop(2)?.forEach { it.delete() }
        }
    }

    fun init(ctx: Context) {
        if (appCtx == null) appCtx = ctx.applicationContext
    }

    fun setPreferredAudioDevice(device: android.media.AudioDeviceInfo?) {
        scope.launch {
            runCatching { deckC?.setPreferredAudioDevice(device) }
        }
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
            AudioProfileManager.activeDeviceInfo()?.let { dev -> runCatching { setPreferredAudioDevice(dev) } }
            addListener(object : Player.Listener {
                private fun scheduleCueDrop() {
                    if (currentSpeechCued || pendingDropCallback == null) return
                    val dur = duration
                    if (dur > 1400L) {
                        currentSpeechCued = true
                        cueDropJob?.cancel()
                        val dropDelay = (dur - 1450L).coerceIn(650L, (dur - 450L).coerceAtLeast(650L))
                        cueDropJob = scope.launch {
                            delay(dropDelay)
                            pendingDropCallback?.invoke(true)
                        }
                    }
                }
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_READY) scheduleCueDrop()
                    else if (state == Player.STATE_ENDED) finishSpeaking()
                }
                override fun onPlayerError(error: PlaybackException) {
                    finishSpeaking()
                }
            })
            deckC = this
        }
    }

    fun prepareForUpcoming(current: Track?, next: Track?, mixLengthMode: MixLengthMode = MixLengthMode.FULL, willMidCut: Boolean = false) {
        val ctx = appCtx ?: return
        val cfg = AiDjStore.config.value
        if (!cfg.enabled || next == null || cfg.effectiveDjKey.isBlank()) return
        if (prepared?.targetTrackId == next.id || preparingTrackId == next.id || failedPrepTrackId == next.id) return

        preparingTrackId = next.id
        prepJob?.cancel()
        autoPrepJob?.cancel()
        _uiState.update { it.copy(isPreparing = true) }

        prepJob = scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    buildSpeech(ctx, cfg, current, next, isVibeShift = false, isStandalone = false, mixLengthMode = mixLengthMode, willMidCut = willMidCut)
                }
                if (res != null && preparingTrackId == next.id) {
                    prepared?.file?.let { old -> if (old != res.file) runCatching { old.delete() } }
                    prepared = res
                    if (current != null && res.directive != null) {
                        preparedDirective = res.directive.copy(sourceTrackId = current.id, targetTrackId = next.id)
                        DjEngine.onMixDirectiveReady(current.id, next.id)
                    }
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
            ready.directive?.let { preparedDirective = it }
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
                    r.directive?.let { preparedDirective = it }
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
        autoPrepJob?.cancel()
        dirJob?.cancel()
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
        p.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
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
        isStandalone: Boolean,
        mixLengthMode: MixLengthMode = MixLengthMode.FULL,
        willMidCut: Boolean = false
    ): PreparedSpeech? {
        val gen = generateDjScript(cfg, current, next, isVibeShift, isStandalone, mixLengthMode, willMidCut)
        val script = gen.script.trim()
        if (script.isBlank()) return null

        synchronized(recentScripts) {
            recentScripts.addLast(script)
            while (recentScripts.size > 5) recentScripts.removeFirst()
        }

        pruneSpeechCache(ctx)

        val targetId = next?.id ?: current?.id ?: 0L
        val (outFile, usedEngine) = synthesizeSpeechFile(ctx, cfg, script, System.currentTimeMillis())
        val durMs = probeSpeechDurationMs(outFile, script)
        return PreparedSpeech(targetId, script, outFile, usedEngine, durMs, gen.directive)
    }

    private suspend fun synthesizeSpeechFile(ctx: Context, cfg: AiDjConfig, script: String, stamp: Long): Pair<File, String> {
        var outFile: File? = null; var usedEngine = ""; var ttsFail = ""; var ttsSrc = "Gemini TTS"
        if (!cfg.economyMode && cfg.effectiveTtsKey.isNotBlank()) {
            val r = runCatching { synthesizeGeminiTts(ctx, cfg, script, stamp) }
            val ttsLbl = cfg.customTtsModel.trim().ifEmpty { cfg.ttsModel.label }
            r.getOrNull()?.takeIf { it.exists() && it.length() > 200 }?.let { outFile = it; usedEngine = "$ttsLbl · ${cfg.voice.apiName}" }
                ?: run { ttsFail = r.exceptionOrNull()?.message?.take(130).orEmpty() }
        }
        if (outFile == null && (!cfg.economyMode || cfg.economyTts == EconomyTtsEngine.EDGE)) {
            val r = runCatching { EdgeTtsClient.synthesize(ctx, cfg, script, stamp) }
            r.getOrNull()?.takeIf { it.exists() && it.length() > 200 }?.let {
                outFile = it
                usedEngine = if (ttsFail.isNotEmpty()) "Edge TTS (авто-резерв) · ${cfg.effectiveEdgeVoice.displayName}" else "Edge TTS · ${cfg.effectiveEdgeVoice.displayName}"
            } ?: run { if (ttsFail.isEmpty()) { ttsSrc = "Edge TTS"; ttsFail = r.exceptionOrNull()?.message?.take(130).orEmpty() } }
        }
        if (outFile == null) {
            val wav = synthesizeAndroidTts(ctx, cfg.language, script, stamp)
            if (wav != null && wav.exists() && wav.length() > 200) {
                outFile = wav
                usedEngine = if (ttsFail.isNotEmpty()) "Android TTS ($ttsSrc: $ttsFail)" else if (cfg.economyMode) AppStrings.current().engineEconomy else AppStrings.current().engineFallback
            } else if (ttsFail.isNotEmpty()) throw IllegalStateException("$ttsSrc: $ttsFail")
        }
        return (outFile ?: throw IllegalStateException(AppStrings.current().errSpeechFailed)) to usedEngine
    }

    fun consumePreparedAutoVibe(sourceTrackId: Long): PreparedAutoVibe? {
        val r = preparedAutoVibe
        if (r != null && r.sourceTrackId == sourceTrackId && r.file.exists()) {
            preparedAutoVibe = null; failedAutoSourceId = -1L
            return r
        }
        return null
    }

    fun prepareAutoVibeShift(
        current: Track?,
        allTracks: List<Track>,
        prevMoodLabel: String,
        mixLengthMode: MixLengthMode = MixLengthMode.FULL,
        willMidCut: Boolean = false
    ) {
        val ctx = appCtx ?: return
        val cfg = AiDjStore.config.value
        val cur = current ?: return
        if (!cfg.enabled || cfg.effectiveDjKey.isBlank() || allTracks.size < 4) return
        if (preparedAutoVibe?.sourceTrackId == cur.id || preparingAutoSourceId == cur.id || failedAutoSourceId == cur.id) return

        preparingAutoSourceId = cur.id
        autoPrepJob?.cancel()
        _uiState.update { it.copy(isPreparing = true) }
        autoPrepJob = scope.launch {
            try {
                val discMode = DjEngine.state.value.discoveryMode
                val recentArts = DjEngine.recentArtistChain()
                val res = withContext(Dispatchers.IO) {
                    val waveTracksSnap = synchronized(recentWaveLabels) { recentWaveTrackIds.toSet() }
                    val plan = generateAutoVibePlan(cfg, cur, allTracks, prevMoodLabel, discMode, recentArts, mixLengthMode, willMidCut) ?: return@withContext null
                    val opener = DjRequestEngine.pickOpeningTrack(allTracks, plan, cur.id, waveTracksSnap, recentArts, discMode) ?: return@withContext null
                    rememberWave(plan, opener)
                    val script = plan.speech.trim(); if (script.isBlank()) return@withContext null
                    synchronized(recentScripts) { recentScripts.addLast(script); while (recentScripts.size > 5) recentScripts.removeFirst() }
                    pruneSpeechCache(ctx)
                    val (file, eng) = synthesizeSpeechFile(ctx, cfg, script, System.currentTimeMillis())
                    val durMs = probeSpeechDurationMs(file, script)
                    val dir = plan.mixDirective?.copy(sourceTrackId = cur.id, targetTrackId = opener.id)
                    PreparedAutoVibe(cur.id, plan, opener, script, file, eng, durMs, dir)
                }
                if (res != null && preparingAutoSourceId == cur.id) {
                    preparedAutoVibe?.file?.let { old -> if (old != res.file) runCatching { old.delete() } }
                    preparedAutoVibe = res; failedAutoSourceId = -1L
                    if (res.directive != null) {
                        preparedDirective = res.directive
                        DjEngine.onMixDirectiveReady(cur.id, res.openingTrack.id)
                    }
                    _uiState.update { it.copy(isPreparing = false, lastError = null) }
                } else {
                    failedAutoSourceId = cur.id; _uiState.update { it.copy(isPreparing = false) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedAutoSourceId = cur.id
                _uiState.update { it.copy(isPreparing = false, lastError = e.message?.takeIf { m -> m.isNotBlank() }) }
            } finally {
                if (preparingAutoSourceId == cur.id) preparingAutoSourceId = -1L
            }
        }
    }

    private fun generateAutoVibePlan(
        cfg: AiDjConfig,
        current: Track,
        allTracks: List<Track>,
        prevMoodLabel: String,
        discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED,
        recentArtists: List<String> = emptyList(),
        mixLengthMode: MixLengthMode = MixLengthMode.FULL,
        willMidCut: Boolean = false
    ): DjMoodPlan? {
        val isRu = cfg.language == DjLanguage.RU; val uiRu = !AppStrings.current().isEn
        val cal = Calendar.getInstance(); val hr = cal.get(Calendar.HOUR_OF_DAY)
        val angles = arrayOf(
            "Shift to a fresh tempo/energy mood fitting this time of day ($hr:00).",
            "Spotlight one of the user's top or recent ListenBrainz/local artists from the library with 4-10 matching artists.",
            "Take a smooth contrast from the current track — pick a distinct artist lane from the catalog.",
            "Build a tight 4-10 track mini-set around a standout artist or energy pocket in the library.",
            "Dig up fresh unplayed or forgotten tracks from the local library stats (you may set listFilter to unplayed or forgotten if relevant).",
            "Spotlight a distinct genre or standout album from the library catalog (you may fill 'genres' or 'albums')."
        )
        val angle = angles[kotlin.random.Random.nextInt(angles.size)]
        val personaLine = when (cfg.persona) {
            DjPersona.NIGHT_FM -> if (isRu) "Спокойный ведущий ночного FM-радио." else "Warm late-night FM radio host."
            DjPersona.SPOTIFY_DJ -> if (isRu) "Персональный AI DJ в стиле Spotify DJ X — свойский, уверенный, живой." else "Spotify DJ X — effortless, warm, conversational."
            DjPersona.BRO -> if (isRu) "Диджей-кореш с лёгким сухим юмором." else "Chill friend running the aux with subtle dry humor."
            DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Personal AI DJ." }
        }
        val sysText = buildString {
            appendLine("You are an autonomous Spotify DJ X curator and voice host ($personaLine).")
            appendLine("Return ONLY a valid raw JSON object (no markdown fences):")
            appendLine("""{"label":"2-3 word vibe badge in ${if (uiRu) "Russian" else "English"}","speech":"10-18 word natural DJ pivot in ${if (isRu) "Russian" else "English"} announcing the vibe shift and naming the lead artist first (no emojis, no quotes, no BPM numbers)","mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"bpmMin":null,"bpmMax":null,"energyMin":null,"energyMax":null,"artists":["4 to 14 exact artist names from catalog, lead artist FIRST"],"excludeArtists":[],"genres":[],"excludeGenres":[],"albums":[],"keywords":[],"pickIds":[],"preferLastFmTop":false,"listFilter":""}""")
            appendLine("Keep the wave sonically coherent: every artist in 'artists' must genuinely fit the chosen genre/vibe (use 'genres' and 'excludeGenres' when spotlighting a specific style).")
            appendLine("You also direct the DJ mixer console: pick mixStyle, bars (2-12), entryPoint (INTRO or PRE_DROP), and exitPoint (MID_BREAKDOWN to catch the track mid-way at the breakdown, or OUTRO).")
            if (mixLengthMode == MixLengthMode.CLUB_MID || willMidCut) {
                appendLine("This transition cuts mid-track at the breakdown — your speech should casually reflect catching the track mid-way for pace (e.g. 'catching this one right at the break into...').")
            }
            appendLine("""Optional listFilter: "", "recent", "top", "unplayed", "forgotten", "new", "favorites".""")
            appendLine("Pick a genuinely fresh mood/artist set — do not repeat the previous vibe or recent lines.")
        }
        val (waveLabelsSnap, waveArtsSnap) = synchronized(recentWaveLabels) { recentWaveLabels.toList() to recentWaveArtists.toList() }
        val avoidSet = buildSet {
            waveArtsSnap.forEach { add(it.lowercase(Locale.ROOT)) }
            recentArtists.forEach { add(it.lowercase(Locale.ROOT)) }
            splitTrackArtists(current.artist).forEach { add(it.lowercase(Locale.ROOT)) }
        }
        val catalog = DjRequestEngine.buildLibraryPromptContext(allTracks, "", avoidSet, discoveryMode)
        val lfmCtx = LastFmStore.buildAiContextPrompt(current, null)
        val localCtx = PlaybackStatsStore.buildAiContextPrompt(allTracks, current, null)
        val userText = buildString {
            appendLine("Direction: $angle")
            when (discoveryMode) {
                DjDiscoveryMode.FRESH -> appendLine("Listener preference: prioritize fresh, unplayed, or forgotten tracks and avoid overplayed Top-100 hits.")
                DjDiscoveryMode.FAVORITES -> appendLine("Listener preference: lean into loved tracks and Top-100 favorites.")
                DjDiscoveryMode.BALANCED -> appendLine("Listener preference: balanced mix of favorites and fresh tracks.")
            }
            appendLine("Current track: ${current.artist} — ${current.title} (${fmtTrackMeta(current)}, mixMode=${mixLengthMode.name}${if (current.midOutMs > 0L) ", midBreakdown=${current.midOutMs / 1000}s" else ""}).")
            val allWaves = (listOfNotNull(prevMoodLabel.takeIf { it.isNotBlank() }) + waveLabelsSnap).distinct()
            if (allWaves.isNotEmpty()) appendLine("Recent waves to move away from (DO NOT repeat): ${allWaves.joinToString(", ")}.")
            if (avoidSet.isNotEmpty()) appendLine("Recently played artists (DO NOT pick as lead artist): ${avoidSet.take(14).joinToString(", ")}.")
            if (catalog.isNotEmpty()) appendLine(catalog)
            if (localCtx.isNotEmpty()) appendLine(localCtx.take(900))
            if (lfmCtx.isNotEmpty()) appendLine(lfmCtx.take(900))
            val prev = synchronized(recentScripts) { recentScripts.toList() }
            if (prev.isNotEmpty()) appendLine("Avoid repeating lines: ${prev.joinToString(" | ")}")
        }
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
            .put("generationConfig", JSONObject().put("temperature", 0.92).put("maxOutputTokens", 420))
        val resp = postJson("${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent", payload, 24_000, "DJ", cfg.effectiveDjKey)
        val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
        return if (raw.isNotBlank()) DjRequestEngine.parseGeminiJson(raw, "Auto vibe", allTracks) else null
    }

    fun setLiveLoading(loading: Boolean) { _uiState.update { it.copy(isLiveLoading = loading) } }

    fun playReadyVibeShift(file: File, script: String, engine: String, onDropTrack: (underVoice: Boolean) -> Unit) {
        stopSpeaking(keepLoading = true, startPendingTrack = false)
        pendingDropCallback = onDropTrack; currentSpeechCued = false
        startPlaybackOnDeckC(file, script, engine)
    }

    suspend fun resolveAndSynthesizeRequest(ctx: Context, prompt: String, allTracks: List<Track>, current: Track?): DjRequestSynthesis = withContext(Dispatchers.IO) {
        val cfg = AiDjStore.config.value
        var plan: DjMoodPlan? = null
        if (cfg.effectiveDjKey.isNotBlank()) {
            val r = runCatching { generateDjRequestPlan(cfg, prompt, allTracks, current) }
            plan = r.getOrNull()
            if (plan == null) r.exceptionOrNull()?.message?.take(160)?.takeIf { it.isNotBlank() }?.let { m -> _uiState.update { it.copy(lastError = m) } }
            else _uiState.update { it.copy(lastError = null) }
        }
        val finalPlan = plan ?: DjRequestEngine.parseLocalFallback(prompt, allTracks)
        var speechFile: File? = null; var usedEngine = ""; val script = finalPlan.speech.trim()
        if (cfg.enabled && script.isNotBlank()) {
            synchronized(recentScripts) { recentScripts.addLast(script); while (recentScripts.size > 5) recentScripts.removeFirst() }
            pruneSpeechCache(ctx)
            val tr = runCatching { synthesizeSpeechFile(ctx, cfg, script, System.currentTimeMillis()) }
            tr.getOrNull()?.let { (f, e) -> speechFile = f; usedEngine = e }
                ?: tr.exceptionOrNull()?.message?.take(160)?.takeIf { it.isNotBlank() }?.let { m -> _uiState.update { it.copy(lastError = m) } }
        }
        DjRequestSynthesis(finalPlan, speechFile, script, usedEngine)
    }

    private fun generateDjRequestPlan(cfg: AiDjConfig, prompt: String, allTracks: List<Track>, current: Track?): DjMoodPlan? {
        val isRu = cfg.language == DjLanguage.RU; val uiRu = !AppStrings.current().isEn
        val personaLine = when (cfg.persona) {
            DjPersona.NIGHT_FM -> if (isRu) "Спокойный ведущий ночного FM-радио." else "Warm late-night FM radio host."
            DjPersona.SPOTIFY_DJ -> if (isRu) "Персональный AI DJ в стиле Spotify DJ X — свойский, уверенный, живой." else "Spotify DJ X — effortless, warm, conversational."
            DjPersona.BRO -> if (isRu) "Диджей-кореш с лёгким сухим юмором." else "Chill friend running the aux with subtle dry humor."
            DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Personal AI DJ." }
        }
        val sysText = buildString {
            appendLine("You are a music curator for the user's local library AND their voice DJ ($personaLine).")
            appendLine("Return ONLY a valid raw JSON object (no markdown fences) with keys:")
            appendLine("""{"label":"2-3 word badge in ${if (uiRu) "Russian" else "English"}","speech":"10-18 word spoken DJ intro in ${if (isRu) "natural Russian" else "natural English"} acknowledging the request and naming the lead artist or vibe (no emojis, no quotes, no BPM numbers)","bpmMin":null,"bpmMax":null,"energyMin":null,"energyMax":null,"artists":["exact artist names from catalog, best FIRST"],"excludeArtists":[],"genres":["exact genre names from catalog if requested"],"excludeGenres":["exact genre names to block if they clash with the request"],"albums":["exact album names from catalog if requested"],"keywords":[],"pickIds":[],"preferLastFmTop":false,"listFilter":""}""")
            appendLine("""If user asks for recent, top/most-played, unplayed/not-yet-played, forgotten, newly added, or favorited tracks, set listFilter to: "recent", "top", "unplayed", "forgotten", "new", or "favorites" (otherwise "").""")
            appendLine("STRICT FIDELITY: When the user asks for a specific genre or style (e.g. Phonk, Drum & Bass, Indie, Lo-Fi), ALWAYS fill 'genres' with the exact matching name(s) from Library genres, and ONLY put artists in 'artists' who genuinely belong to that style. NEVER pad 'artists' with unrelated genres just to reach a bigger count — 2-6 accurate artists is far better than mixing in wrong styles.")
        }
        val discMode = DjEngine.state.value.discoveryMode
        val catalog = DjRequestEngine.buildLibraryPromptContext(allTracks, prompt, emptySet(), discMode)
        val lfmCtx = LastFmStore.buildAiContextPrompt(current, null)
        val localCtx = PlaybackStatsStore.buildAiContextPrompt(allTracks, current, null)
        val userText = buildString {
            appendLine("User request: $prompt")
            current?.let { appendLine("Currently playing: ${it.artist} — ${it.title}") }
            if (catalog.isNotEmpty()) appendLine(catalog)
            if (localCtx.isNotEmpty()) appendLine(localCtx.take(900))
            if (lfmCtx.isNotEmpty()) appendLine(lfmCtx.take(900))
        }
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
            .put("generationConfig", JSONObject().put("temperature", 0.55).put("maxOutputTokens", 520))
        val resp = postJson("${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent", payload, 26_000, "DJ", cfg.effectiveDjKey)
        val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
        return if (raw.isNotBlank()) DjRequestEngine.parseGeminiJson(raw, prompt, allTracks) else null
    }

    private fun generateMixDirectiveOnly(
        cfg: AiDjConfig,
        current: Track,
        next: Track,
        mixLengthMode: MixLengthMode
    ): AiMixDirective? {
        val sysText = buildString {
            appendLine("You are a pro club DJ mixer controller. Choose the best transition technique for the track pair.")
            appendLine("Return ONLY raw JSON (no markdown):")
            appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6}""")
            appendLine("Guidelines (prioritize smooth, musical everyday listening — avoid jarring gimmicks!):")
            appendLine("- FILTER_WASH (4-6 bars): default go-to — warm gentle filter & light echo blend for smooth pop/indie/alt/electronic flow.")
            appendLine("- BASS_SWAP_LONG (4-8 bars): clean rhythmic bass-swap blend whenever BPMs are close (within ~6%).")
            appendLine("- ECHO_DROP: soft airy echo tail + smooth entry. Best when BPMs or genres differ noticeably.")
            appendLine("- QUICK_CUT: short clean crossfade for tidy phrase switches.")
            appendLine("- DROP_SWAP / VINYL_BRAKE: RARE novelty FX — almost never pick these unless there is a dramatic EDM/genre shock.")
            appendLine("- exitPoint: MID_BREAKDOWN cuts at 45-65% breakdown for pace; OUTRO plays full track. Respect mixMode (FULL -> OUTRO, CLUB_MID -> MID_BREAKDOWN, DYNAMIC_AI -> your call).")
        }
        val favCur = FavoritesStore.isFavorite(current.id)
        val playsCur = PlaybackStatsStore.stats.value[current.id]?.playCount ?: 0
        val userText = buildString {
            appendLine("mixMode: ${mixLengthMode.name}")
            appendLine("Current: ${current.artist} — ${current.title} (${fmtTrackMeta(current)}, dur=${current.durationMs / 1000}s, midBreak=${current.midOutMs / 1000}s, fav=$favCur, plays=$playsCur)")
            appendLine("Next: ${next.artist} — ${next.title} (${fmtTrackMeta(next)}, dur=${next.durationMs / 1000}s, earlyIn=${next.earlyInMs / 1000}s)")
        }
        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
            .put("generationConfig", JSONObject().put("temperature", 0.65).put("maxOutputTokens", 120))
        val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent"
        val resp = postJson(url, payload, timeoutMs = 15_000, stage = "MixDir", apiKey = cfg.effectiveDjKey)
        val raw = resp.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }?.trim().orEmpty()
        return if (raw.isNotBlank()) DjRequestEngine.parseMixDirectiveJson(raw, current.id, next.id) else null
    }

    private fun generateDjScript(
        cfg: AiDjConfig,
        current: Track?,
        next: Track?,
        isVibeShift: Boolean,
        isStandalone: Boolean,
        mixLengthMode: MixLengthMode = MixLengthMode.FULL,
        willMidCut: Boolean = false
    ): ScriptWithDirective {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val isRu = cfg.language == DjLanguage.RU

        val dayName = if (isRu) when (dow) {
            Calendar.MONDAY -> "понедельник"; Calendar.TUESDAY -> "вторник"; Calendar.WEDNESDAY -> "среда"
            Calendar.THURSDAY -> "четверг"; Calendar.FRIDAY -> "пятница"; Calendar.SATURDAY -> "суббота"; else -> "воскресенье"
        } else when (dow) {
            Calendar.MONDAY -> "Monday"; Calendar.TUESDAY -> "Tuesday"; Calendar.WEDNESDAY -> "Wednesday"
            Calendar.THURSDAY -> "Thursday"; Calendar.FRIDAY -> "Friday"; Calendar.SATURDAY -> "Saturday"; else -> "Sunday"
        }

        val timeHint = when (hour) {
            in 0..4 -> if (isRu) "$dayName, глубокая ночь ($hour:00)" else "$dayName late night ($hour:00)"
            in 5..11 -> if (isRu) "$dayName, утро ($hour:00)" else "$dayName morning ($hour:00)"
            in 12..17 -> if (isRu) "$dayName, день ($hour:00)" else "$dayName afternoon ($hour:00)"
            else -> if (isRu) "$dayName, вечер ($hour:00)" else "$dayName evening ($hour:00)"
        }

        val wantDirectiveJson = !isStandalone && !isVibeShift && current != null && next != null
        val sysText = if (isRu) {
            val persona = when (cfg.persona) {
                DjPersona.NIGHT_FM -> "Ты спокойный ведущий ночного FM-радио. Тёплый, неторопливый, без пафоса."
                DjPersona.SPOTIFY_DJ -> buildString {
                    appendLine("Ты персональный AI DJ в точности в стиле Spotify DJ X — спокойный, уверенный, свойский.")
                    appendLine("Примеры твоей идеальной подачи:")
                    appendLine("- Ладно, сменим волну. Дальше в твоём духе — начнём с Rival.")
                    appendLine("- Окей, поехали дальше. Сегодня четверг, самое время поставить Clarx.")
                    appendLine("- Хорошо, переключимся. Собрал пару треков в одной связке — первым идёт Geoxor.")
                }
                DjPersona.BRO -> "Ты диджей-кореш с лёгким сухим юмором. Говоришь просто и коротко, без клоунады."
                DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "Ты живой персональный AI DJ." }
            }
            buildString {
                appendLine(persona)
                appendLine("Отвечай строго на естественном живом русском (имена артистов и треков оставляй в оригинале).")
                appendLine("Жёсткие правила:")
                appendLine("- Строго 10–18 слов, максимум два коротких предложения: короткий заход + плавный вывод на артиста/трек.")
                appendLine("- Без пафоса, без «улетаем в космос», без перечисления BPM и сухих отчётов из ListenBrainz.")
                appendLine("- Никаких звёздочек, эмодзи, кавычек и ремарок. Не здоровайся заново, если эфир уже идёт.")
                if (wantDirectiveJson) {
                    appendLine("ДОПОЛНИТЕЛЬНО: ты управляешь DJ-пультом. Верни СТРОГО валидный JSON без markdown:")
                    appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"speech":"твоя реплика 10-18 слов"}""")
                    appendLine("Если exitPoint = MID_BREAKDOWN (или режим CLUB_MID), скажи реплику в тему перехвата в середине («не будем затягивать, перехвачу прямо здесь и залетим в…»).")
                }
            }
        } else {
            val persona = when (cfg.persona) {
                DjPersona.NIGHT_FM -> "You are a warm, laid-back late-night FM radio host. Smooth, effortless, unhurried."
                DjPersona.SPOTIFY_DJ -> buildString {
                    appendLine("You are Spotify DJ X — effortless, warm, grounded, and conversational.")
                    appendLine("Match this exact concise two-beat rhythm:")
                    appendLine("- Okay, let's change it up. Up next, it's Wednesday, gotta put on some Rival.")
                    appendLine("- Alright, on to something else. Next up, more in your zone — Clarx first.")
                    appendLine("- Okay, let's move on. Coming up, a few tracks in the same lane — Geoxor up first.")
                }
                DjPersona.BRO -> "You are a chill friend running the aux with subtle dry humor. Short and natural."
                DjPersona.CUSTOM -> cfg.customPrompt.trim().ifEmpty { "You are a natural personal music DJ." }
            }
            buildString {
                appendLine(persona)
                appendLine("Speak strictly in natural, conversational English.")
                appendLine("Strict rules:")
                appendLine("- Keep it ultra-tight: 10 to 18 words max, in 2 short beats (casual pivot + artist/vibe lead-in).")
                appendLine("- Zero hype clichés, never recite BPM numbers, mention ListenBrainz taste only casually if relevant.")
                appendLine("- No asterisks, emojis, quotes, or stage directions. Don't repeat recent lines.")
                if (wantDirectiveJson) {
                    appendLine("ALSO: you control the DJ mixer console. Return ONLY raw JSON (no markdown):")
                    appendLine("""{"mixStyle":"BASS_SWAP_LONG|FILTER_WASH|ECHO_DROP|VINYL_BRAKE|DROP_SWAP|QUICK_CUT","exitPoint":"MID_BREAKDOWN|OUTRO","entryPoint":"INTRO|PRE_DROP","bars":6,"speech":"your 10-18 word line"}""")
                    appendLine("If exitPoint = MID_BREAKDOWN (or mode is CLUB_MID), tailor the speech to catching the track mid-way at the breakdown ('not gonna drag this one out, catching it right at the break into...').")
                }
            }
        }

        val lastFmCtx = LastFmStore.buildAiContextPrompt(current, next)
        val localCtx = PlaybackStatsStore.buildAiContextPrompt(DjEngine.state.value.allTracks, current, next)
        val activeMood = DjEngine.activeMoodPrompt()
        val userText = buildString {
            if (activeMood.isNotEmpty()) appendLine(if (isRu) "Текущая волна слушателя: $activeMood." else "Active listener vibe wave: $activeMood.")
            appendLine(if (isRu) "Сейчас: $timeHint." else "Now: $timeHint.")
            if (isStandalone) {
                appendLine(if (isRu) "Ситуация: короткий выход в эфир поверх текущего трека." else "Context: brief drop-in over the current track.")
                current?.let { appendLine("Playing: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
            } else if (isVibeShift) {
                appendLine(if (isRu) "Ситуация: слушатель переключил вайб. Сначала короткая фраза-переключение (3–4 слова), затем сразу подводка к новому артисту/треку." else "Context: listener hit vibe shift. Start with a 3-4 word pivot ('Okay, let's change it up.' / 'Alright, on to something else.') then introduce the next artist/vibe.")
                current?.let { appendLine("Previous: ${it.artist} — ${it.title}.") }
                next?.let { appendLine("Up next: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}).") }
            } else {
                val midHint = when {
                    mixLengthMode == MixLengthMode.CLUB_MID || willMidCut ->
                        if (isRu) " (Клубный сет: перехватываем текущий трек в середине на яме!)" else " (Club Set: catching current track mid-way at the breakdown!)"
                    mixLengthMode == MixLengthMode.DYNAMIC_AI ->
                        if (isRu) " (Динамический сет: выбери exitPoint MID_BREAKDOWN или OUTRO)" else " (Dynamic AI Set: choose exitPoint MID_BREAKDOWN or OUTRO)"
                    else -> ""
                }
                appendLine((if (isRu) "Ситуация: короткая подводка при сведении к следующему треку." else "Context: quick lead-in during a DJ mix to the next track.") + midHint)
                current?.let { appendLine("Current: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}, dur=${it.durationMs / 1000}s${if (it.midOutMs > 0L) ", midBreak=${it.midOutMs / 1000}s" else ""}).") }
                next?.let { appendLine("Up next: ${it.artist} — ${it.title} (${fmtTrackMeta(it)}${if (it.earlyInMs > 0L) ", earlyIn=${it.earlyInMs / 1000}s" else ""}).") }
            }
            val radioTarget = if (isStandalone) current else next
            if (radioTarget?.isRadio == true) {
                appendLine(if (isRu) "ВАЖНО: Этот трек — свежая находка из Радио (его ещё нет в библиотеке слушателя). Представь его естественно как новинку." else "NOTE: This track is a fresh Radio discovery not in the library yet. Introduce it casually as a new find.")
            }
            if (localCtx.isNotEmpty()) {
                appendLine()
                appendLine(localCtx)
            }
            if (lastFmCtx.isNotEmpty()) {
                appendLine()
                appendLine(lastFmCtx)
            }
            val prev = synchronized(recentScripts) { recentScripts.toList() }
            if (prev.isNotEmpty()) {
                appendLine()
                appendLine("Avoid repeating: ${prev.joinToString(" | ")}")
            }
        }

        val genCfg = JSONObject()
            .put("temperature", 0.92)
            .put("maxOutputTokens", if (wantDirectiveJson) 280 else 180)

        val payload = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysText))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userText)))))
            .put("generationConfig", genCfg)

        val url = "${cfg.effectiveBaseUrl}/v1beta/models/${cfg.effectiveTextModelId}:generateContent"
        val resp = postJson(url, payload, timeoutMs = 30_000, stage = "DJ", apiKey = cfg.effectiveDjKey)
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
        if (wantDirectiveJson && current != null && next != null) {
            val dir = DjRequestEngine.parseMixDirectiveJson(raw, current.id, next.id)
            if (dir != null && dir.speech.isNotBlank()) {
                return ScriptWithDirective(dir.speech, dir)
            }
        }
        val clean = raw.replace(Regex("""[*_`#]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
        return ScriptWithDirective(clean, null)
    }

    private fun synthesizeGeminiTts(ctx: Context, cfg: AiDjConfig, script: String, stamp: Long): File {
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
        } catch (e: ApiHttpException) {
            if (e.code != 400) throw e
            try {
                postJson(url, buildPayload(useShortVoice = true, withMeta = true), timeoutMs = 22_000, stage = "TTS", apiKey = cfg.effectiveTtsKey)
            } catch (e2: ApiHttpException) {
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

    private suspend fun ensureAndroidTts(ctx: Context): Boolean = ttsInitMutex.withLock {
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

    private fun fmtTrackMeta(t: Track): String = buildList {
        GenreStore.genreFor(t).takeIf { it.isNotEmpty() }?.let { add("жанр $it") }
        if (t.album.isNotBlank()) add("альбом ${t.album.trim()}")
        if (t.bpm > 0f) add("${t.bpm.toInt()} BPM")
        if (t.key.isNotEmpty()) add("ключ ${t.key}")
        add("энергия ${(t.energy * 100).toInt()}%")
    }.joinToString(", ")

    private fun postJson(urlStr: String, body: JSONObject, timeoutMs: Int, stage: String = "Gemini", apiKey: String = ""): JSONObject {
        val req = Request.Builder()
            .url(urlStr)
            .apply { if (apiKey.isNotBlank()) header("x-goog-api-key", apiKey) }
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
