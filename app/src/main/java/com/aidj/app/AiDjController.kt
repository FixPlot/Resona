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
    internal val httpClient by lazy { AppHttp.withTimeouts(15, 30, 15) }

    internal class ApiHttpException(val code: Int, message: String) : IllegalStateException(message)

    private data class PreparedSpeech(
        val targetTrackId: Long,
        val script: String,
        val file: File,
        val engine: String,
        val durationMs: Long = 0L,
        val directive: AiMixDirective? = null
    )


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
    internal val recentScripts = ArrayDeque<String>()
    internal val recentWaveLabels = ArrayDeque<String>()
    internal val recentWaveArtists = ArrayDeque<String>()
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

    internal val ttsInitMutex = Mutex()
    @Volatile internal var androidTts: TextToSpeech? = null
    @Volatile internal var ttsReadyDeferred: CompletableDeferred<Boolean>? = null
    internal val ttsWaiters = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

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
                    AiDjController.generateMixDirectiveOnly(cfg, current, next, mixLengthMode)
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
                            val cb = pendingDropCallback
                            pendingDropCallback = null
                            cb?.invoke(true)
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
        prepJob?.cancel(); prepJob = null
        autoPrepJob?.cancel(); autoPrepJob = null
        dirJob?.cancel(); dirJob = null
        liveJob?.cancel(); liveJob = null
        safetyJob?.cancel(); safetyJob = null
        cueDropJob?.cancel(); cueDropJob = null
        pendingDropCallback = null
        currentSpeechCued = false
        prepared = null; preparingTrackId = -1L; failedPrepTrackId = -1L
        preparedAutoVibe = null; preparingAutoSourceId = -1L; failedAutoSourceId = -1L
        preparedDirective = null; preparingDirPair = null; failedDirPair = null
        deckC?.release()
        deckC = null
        ttsWaiters.values.forEach { it.complete(false) }
        ttsWaiters.clear()
        runCatching { androidTts?.stop(); androidTts?.shutdown() }
        androidTts = null
        ttsReadyDeferred = null
        _uiState.update { it.copy(isSpeaking = false, isPreparing = false, isLiveLoading = false, currentScript = "") }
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
        val gen = AiDjController.generateDjScript(cfg, current, next, isVibeShift, isStandalone, mixLengthMode, willMidCut)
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
            val r = runCatching { AiDjController.synthesizeGeminiTts(ctx, cfg, script, stamp) }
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
            val wav = AiDjController.synthesizeAndroidTts(ctx, cfg.language, script, stamp)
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
                    val plan = AiDjController.generateAutoVibePlan(cfg, cur, allTracks, prevMoodLabel, discMode, recentArts, mixLengthMode, willMidCut) ?: return@withContext null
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
            val r = runCatching { AiDjController.generateDjRequestPlan(cfg, prompt, allTracks, current) }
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


}
