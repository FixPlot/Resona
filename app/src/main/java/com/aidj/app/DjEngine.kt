package com.aidj.app

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.media.AudioAttributes as SysAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.extractor.DefaultExtractorsFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.*


@OptIn(UnstableApi::class)
object DjEngine {
    internal val _state = MutableStateFlow(DjUiState())
    val state = _state.asStateFlow()
    private val _playbackPosMs = MutableStateFlow(0L)
    val playbackPosMs = _playbackPosMs.asStateFlow()
    @Volatile private var lastPosSnapshotMs = 0L
    @Volatile private var lastPosSnapshotRtMs = 0L

    private fun publishPlaybackPos(ms: Long) {
        val safe = ms.coerceAtLeast(0L)
        _playbackPosMs.value = safe
        lastPosSnapshotMs = safe
        lastPosSnapshotRtMs = SystemClock.elapsedRealtime()
    }
    private val _mixProgress = MutableStateFlow(0f)
    val mixProgress = _mixProgress.asStateFlow()
    private val _sleepTimer = MutableStateFlow(SleepTimerState())
    val sleepTimer = _sleepTimer.asStateFlow()
    @Volatile private var sleepFadeMultiplier = 1f
    private var sleepEndRealtimeMs = 0L
    private var sleepTargetClockMs = 0L
    private var sleepTracksAfterCurrent = 0

    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    internal var appCtx: Context? = null
    @Volatile private var bgStoresInitStarted = false
    private var deckA: ExoPlayer? = null
    private var deckB: ExoPlayer? = null
    private val procA = DeckFxBridge(0)
    private val procB = DeckFxBridge(1)
    private var sinkA: ResonaAudioSink? = null
    private var sinkB: ResonaAudioSink? = null
    private var lufsGainA = 1f
    private var lufsGainB = 1f
    private var nativeSessionA = 0
    private var nativeSessionB = 0
    @Volatile private var activeIsA = true
    private var outputSpecA = ""
    private var outputSpecB = ""
    private var rawVolA = 1f
    private var rawVolB = 1f
    @Volatile private var karaokeActive = false
    @Volatile private var karaokeTrackId = -1L
    @Volatile private var karaokeVocalLevel = 0.15f
    private var karaokeOrigUri: android.net.Uri? = null
    private var karaokeSetupJob: Job? = null
    @Volatile private var duckMultiplier = 1f
    @Volatile private var focusDuckMultiplier = 1f
    @Volatile private var pauseFadeMultiplier = 1f
    private var duckJob: Job? = null
    private var fadeActionJob: Job? = null
    private var focusResumeJob: Job? = null
    private var audioManager: AudioManager? = null
    private var audioFocusReq: AudioFocusRequest? = null
    private var modeListenerRegistered = false
    private var modeListenerActive = false
    private var modeChangedListener: Any? = null
    private var lastCallActive = false
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var consecutiveErrors = 0
    private var deckAPreferFfmpeg = true
    private var deckBPreferFfmpeg = true
    private val ffmpegFailedTrackIds = HashSet<Long>()
    private val zeroCueRetryTrackIds = HashSet<Long>()
    private var tracksSinceLastDj = 0
    private var nextDjTarget = 6
    private fun rollNextDjTarget() {
        val cfg = AiDjStore.config.value
        nextDjTarget = when (cfg.frequencyMode) {
            DjFrequencyMode.EVERY_N -> cfg.freqEveryN.coerceIn(1, 20)
            DjFrequencyMode.RANGE -> {
                val lo = cfg.freqMinTracks.coerceIn(1, 20)
                val hi = cfg.freqMaxTracks.coerceIn(lo, 20)
                if (lo == hi) lo else kotlin.random.Random.nextInt(lo, hi + 1)
            }
        }
    }
    fun onAiDjFrequencyChanged() {
        rollNextDjTarget()
        if (tracksSinceLastDj >= nextDjTarget) tracksSinceLastDj = (nextDjTarget - 1).coerceAtLeast(0)
        _state.update { it.copy(tracksSinceLastDj = tracksSinceLastDj, nextDjTarget = nextDjTarget) }
    }
    fun resetAiDjCounter() {
        tracksSinceLastDj = 0; rollNextDjTarget()
        _state.update { it.copy(tracksSinceLastDj = 0, nextDjTarget = nextDjTarget) }
    }
    private var pendingRestoreTrackId: Long = -1L
    private var pendingRestorePosMs: Long = 0L
    private var pendingVibeTrackId: Long = -1L
    private var preSpokenSourceTrackId: Long = -1L
    private var bypassedMidOutTrackId: Long = -1L
    private var lastCheckpointAtMs: Long = 0L
    private var localsSinceRadio: Int = 0
    private var lastRadioCountedId: Long = -1L

    private var tracks: List<Track> = emptyList()
    private var jamExtraTracks: List<Track> = emptyList()
    @Volatile private var jamSyncSpeed: Float = 1.0f
    private var lastGuestHardSeekMs: Long = 0L
    private var activeGuestTransitionId: Long = -1L
    private var lastGuestErrorTrackId: Long = Long.MIN_VALUE
    internal val queue = ArrayList<Track>()
    internal var queueIndex = 0
    private val openSessions = HashSet<Int>()
    private var tickerJob: Job? = null
    private var mixJob: Job? = null
    private var tailJob: Job? = null
    private var tempoReturnJob: Job? = null
    private var queueFillJob: Job? = null
    private var requestJob: Job? = null
    @Volatile private var activeMood: DjMoodPlan? = null
    @Volatile private var isManualMood = false
    private var queueGen = 0L
    private var mediaObserverRegistered = false
    private var mediaObserver: ContentObserver? = null
    private var mediaRescanJob: Job? = null
    private var lastResumeCheckMs = 0L
    private var queueBuiltWithoutBpm = false
    private var contextSource: List<Track>? = null
    private var contextLabel: String = ""
    private var contextPlayedCount: Int = 0
    var onStateChanged: (() -> Unit)? = null

    private fun activeDeck() = if (activeIsA) deckA else deckB
    private fun spareDeck() = if (activeIsA) deckB else deckA
    private fun activeProc() = if (activeIsA) procA else procB
    private fun spareProc() = if (activeIsA) procB else procA
    internal fun setActiveLufsGain(g: Float) {
        if (activeIsA) { lufsGainA = g; sinkA?.setLufsGain(g) } else { lufsGainB = g; sinkB?.setLufsGain(g) }
    }
    private fun setSpareLufsGain(g: Float) {
        if (activeIsA) { lufsGainB = g; sinkB?.setLufsGain(g) } else { lufsGainA = g; sinkA?.setLufsGain(g) }
    }
    @Volatile private var editorPlaybackSpeed: Float = 1.0f

    fun setEditorPlaybackSpeed(speed: Float) {
        val s = speed.coerceIn(0.5f, 1.5f)
        editorPlaybackSpeed = s
        scope.launch {
            tempoReturnJob?.cancel(); tempoReturnJob = null
            activeDeck()?.setPlaybackParameters(
                if (kotlin.math.abs(s - 1f) < 0.01f) PlaybackParameters.DEFAULT
                else PlaybackParameters(s, 1f)
            )
        }
    }

    fun activeAudioSessionId(): Int =
        (if (activeIsA) nativeSessionA else nativeSessionB).takeIf { it > 0 } ?: (activeDeck()?.audioSessionId ?: 0)

    fun currentPositionMs(): Long {
        val st = _state.value
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val d = activeDeck()
            if (st.isPlaying && d != null) {
                val p = d.currentPosition.coerceAtLeast(0L)
                lastPosSnapshotMs = p
                lastPosSnapshotRtMs = SystemClock.elapsedRealtime()
                return p
            }
            return _playbackPosMs.value
        }
        val base = lastPosSnapshotMs
        if (!st.isPlaying) return _playbackPosMs.value
        val rt = lastPosSnapshotRtMs
        val delta = if (rt > 0L) (SystemClock.elapsedRealtime() - rt).coerceIn(0L, 1200L) else 0L
        val dur = st.durationMs
        return if (dur > 0L) (base + delta).coerceIn(0L, dur) else (base + delta)
    }

    suspend fun <T> withSafeFileWrite(trackId: Long, block: suspend () -> T): T {
        val activeId = withContext(Dispatchers.Main) { _state.value.current?.id }
        if (activeId != trackId) return block()
        var wasPlaying = false; var savedPos = 0L
        withContext(Dispatchers.Main) {
            wasPlaying = _state.value.isPlaying; savedPos = currentPositionMs()
            mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
            activeDeck()?.stop(); activeDeck()?.clearMediaItems()
        }
        return try { block() } finally {
            withContext(Dispatchers.Main) {
                val cur = queue.getOrNull(queueIndex)
                if (cur != null && cur.id == trackId) {
                    pendingRestoreTrackId = cur.id; pendingRestorePosMs = savedPos
                    if (wasPlaying) startDirect(cur)
                }
            }
        }
    }

    private fun cancelTail() {
        tailJob?.cancel(); tailJob = null
        val sd = spareDeck()
        sd?.stop()
        sd?.setPlaybackParameters(PlaybackParameters.DEFAULT)
        spareProc().resetTransition()
        setDeckVol(sd, 0f)
        AudioSpectrumBus.clearLane(if (activeIsA) 1 else 0)
    }

    private fun ensureDecksReady(): Boolean {
        if (deckA != null && deckB != null) return true
        val c = appCtx ?: return false
        init(c)
        return deckA != null && deckB != null
    }

    private fun applyDeckVolumes() {
        val duck = duckMultiplier * focusDuckMultiplier * sleepFadeMultiplier * pauseFadeMultiplier
        if (karaokeActive) {
            val instV = (1f * duck).coerceIn(0f, 1f)
            val vocV = (karaokeVocalLevel * duck).coerceIn(0f, 1f)
            deckA?.volume = if (activeIsA) instV else vocV
            deckB?.volume = if (activeIsA) vocV else instV
            return
        }
        val va = (rawVolA * duck).coerceIn(0f, 1f)
        val vb = (rawVolB * duck).coerceIn(0f, 1f)
        deckA?.volume = va; deckB?.volume = vb
    }

    fun activateKaraokeStems(trackId: Long, instUri: android.net.Uri, vocalsUri: android.net.Uri, vocalLevel: Float) {
        val st = _state.value
        val cur = st.current ?: return
        if (cur.id != trackId || st.isMixing) return
        val act = activeDeck() ?: return
        val sp = spareDeck() ?: return
        karaokeSetupJob?.cancel()
        val wasPlaying = st.isPlaying
        val pos = act.currentPosition.coerceAtLeast(0L)
        val orig = karaokeOrigUri ?: cur.uri
        karaokeOrigUri = orig
        karaokeVocalLevel = vocalLevel.coerceIn(0f, 1f)
        karaokeSetupJob = scope.launch {
            procA.resetTransition(); procB.resetTransition()
            val g = lufsGain(cur)
            setActiveLufsGain(g); setSpareLufsGain(g)
            act.stop(); sp.stop()
            act.setPlaybackParameters(PlaybackParameters.DEFAULT)
            sp.setPlaybackParameters(PlaybackParameters.DEFAULT)
            act.setMediaItem(MediaItem.fromUri(instUri), pos)
            sp.setMediaItem(MediaItem.fromUri(vocalsUri), pos)
            act.playWhenReady = false; sp.playWhenReady = false
            act.prepare(); sp.prepare()
            var w = 0L
            while (w < 900L && (act.playbackState != Player.STATE_READY || sp.playbackState != Player.STATE_READY)) {
                delay(20L); w += 20L
            }
            if (_state.value.current?.id != trackId) return@launch
            karaokeActive = true
            karaokeTrackId = trackId
            applyDeckVolumes()
            if (wasPlaying) {
                act.play(); sp.play()
            }
        }
    }

    fun setKaraokeVocalLevel(level: Float) {
        karaokeVocalLevel = level.coerceIn(0f, 1f)
        if (karaokeActive) applyDeckVolumes()
    }

    fun deactivateKaraoke(restoreOriginal: Boolean = true) {
        karaokeSetupJob?.cancel(); karaokeSetupJob = null
        if (!karaokeActive) return
        val wasPlaying = _state.value.isPlaying
        val act = activeDeck(); val sp = spareDeck()
        val pos = act?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val orig = karaokeOrigUri ?: _state.value.current?.uri
        karaokeActive = false; karaokeTrackId = -1L; karaokeOrigUri = null
        sp?.stop(); sp?.clearMediaItems()
        rawVolA = if (activeIsA) 1f else 0f; rawVolB = if (activeIsA) 0f else 1f
        if (restoreOriginal && act != null && orig != null) {
            act.setMediaItem(MediaItem.fromUri(orig), pos)
            act.prepare()
            act.playWhenReady = wasPlaying
        }
        applyDeckVolumes()
    }

    private fun isCallMode(mode: Int): Boolean = DjAudioFocusController.isCallMode(mode)

    private fun isCallActive(am: AudioManager? = audioManager): Boolean = DjAudioFocusController.isCallActive(am)

    private fun scheduleFocusResume(delayMs: Long = 650L) {
        focusResumeJob?.cancel()
        focusResumeJob = scope.launch {
            delay(delayMs)
            if (isCallActive()) return@launch
            if (resumeOnFocusGain && !_state.value.isPlaying) {
                resumeOnFocusGain = false
                appCtx?.let { play(it) }
            }
        }
    }

    private fun onAudioModeChanged(mode: Int) {
        scope.launch {
            val callNow = isCallMode(mode)
            if (callNow) {
                lastCallActive = true
                focusResumeJob?.cancel(); focusResumeJob = null
                if (_state.value.isPlaying || AiDjController.uiState.value.isSpeaking) {
                    resumeOnFocusGain = true
                    pause(abandonFocus = false, smooth = false)
                }
            } else if (lastCallActive) {
                lastCallActive = false
                if (resumeOnFocusGain && !_state.value.isPlaying) scheduleFocusResume(750L)
            }
        }
    }

    private val focusListener = AudioManager.OnAudioFocusChangeListener { ch ->
        scope.launch {
            when (ch) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    focusResumeJob?.cancel(); focusResumeJob = null
                    hasAudioFocus = false; resumeOnFocusGain = false; focusDuckMultiplier = 1f
                    if (_state.value.isPlaying) pause(abandonFocus = false, smooth = false)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    focusResumeJob?.cancel(); focusResumeJob = null
                    hasAudioFocus = false; focusDuckMultiplier = 1f
                    if (isCallActive()) lastCallActive = true
                    if (_state.value.isPlaying || AiDjController.uiState.value.isSpeaking) {
                        resumeOnFocusGain = true; pause(abandonFocus = false, smooth = false)
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> { focusDuckMultiplier = 0.25f; applyDeckVolumes() }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true; focusDuckMultiplier = 1f; applyDeckVolumes()
                    if (isCallActive()) {
                        lastCallActive = true
                        focusResumeJob?.cancel(); focusResumeJob = null
                    } else if (resumeOnFocusGain) {
                        scheduleFocusResume(650L)
                    }
                }
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: (appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.also { audioManager = it } ?: return true
        if (hasAudioFocus) { focusDuckMultiplier = 1f; applyDeckVolumes(); return true }
        val req = audioFocusReq ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(SysAudioAttributes.Builder().setUsage(SysAudioAttributes.USAGE_MEDIA).setContentType(SysAudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAcceptsDelayedFocusGain(true).setOnAudioFocusChangeListener(focusListener).build().also { audioFocusReq = it }
        val res = runCatching { am.requestAudioFocus(req) }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (hasAudioFocus) {
            focusDuckMultiplier = 1f; resumeOnFocusGain = false; applyDeckVolumes()
            return true
        }
        val en = AppStrings.current().isEn
        if (res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED) {
            resumeOnFocusGain = true
            AppToast.show(if (en) "Audio busy — will resume automatically" else "Звук занят — запущу автоматически")
        } else {
            AppToast.show(if (en) "Audio focus denied by system" else "Система не отдала аудиофокус", isError = true)
        }
        return false
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return; val req = audioFocusReq ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
        hasAudioFocus = false; focusDuckMultiplier = 1f
    }

    private fun setDeckVol(deck: ExoPlayer?, vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        if (deck === deckA) rawVolA = v else if (deck === deckB) rawVolB = v
        applyDeckVolumes()
    }

    private fun rawDeckVol(deck: ExoPlayer?): Float = when {
        deck === deckA -> rawVolA
        deck === deckB -> rawVolB
        else -> 1f
    }

    fun setDucked(ducked: Boolean) {
        duckJob?.cancel()
        val target = if (ducked) 0.30f else 1.0f
        val start = duckMultiplier
        if (abs(start - target) < 0.01f) {
            duckMultiplier = target
            applyDeckVolumes()
            return
        }
        val durationMs = if (ducked) 320L else 480L
        val steps = (durationMs / 20L).coerceAtLeast(6L)
        duckJob = scope.launch {
            for (i in 1..steps) {
                delay(20L)
                val p = i.toFloat() / steps
                val ease = p * p * (3f - 2f * p)
                duckMultiplier = start + (target - start) * ease
                applyDeckVolumes()
            }
            duckMultiplier = target
            applyDeckVolumes()
        }
    }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        FavoritesStore.init(c)
        TrackMetaStore.init(c)
        PlaybackStatsStore.init(c)
        GenreStore.init(c)
        TrackMoodStore.init(c)
        EqStore.init(c)
        AiDjStore.init(c)
        AiDjController.init(c)
        if (!bgStoresInitStarted) {
            bgStoresInitStarted = true
            scope.launch(Dispatchers.IO) {
                LastFmStore.init(c)
                LibraryAiStore.init(c)
                LyricsTranslateStore.init(c)
                RadioStore.init(c)
                RadioEngine.init(c)
                TasteGraph.init(c)
                PluginManager.init(c)
            }
        }
        if (!modeListenerRegistered) {
            modeListenerRegistered = true
            val am = (c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)?.also { audioManager = it }
            if (am != null && android.os.Build.VERSION.SDK_INT >= 31) {
                val listener = AudioManager.OnModeChangedListener { m -> onAudioModeChanged(m) }
                if (runCatching { am.addOnModeChangedListener(c.mainExecutor, listener); true }.getOrDefault(false)) {
                    modeChangedListener = listener
                    modeListenerActive = true
                }
            }
        }
        if (deckA == null) {
            rollNextDjTarget()
            val pr = c.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)
            _state.update {
                it.copy(
                    crossfadeSec = pr.getFloat("cf", 9f),
                    quickFadeMs = pr.getInt("qf", 250),
                    playPauseFadeMs = pr.getInt("ppf", 350).coerceIn(0, 800),
                    autoMix = pr.getBoolean("amix", true),
                    bassSwap = pr.getBoolean("bs", true),
                    vocalDuckMix = pr.getBoolean("vduck", true),
                    smartDj = (pr.getString("ord", null)?.let { runCatching { DjOrderMode.valueOf(it) }.getOrNull() } ?: if (pr.getBoolean("sdj", true)) DjOrderMode.SMART_SHUFFLE else DjOrderMode.SHUFFLE) == DjOrderMode.SMART_SHUFFLE,
                    orderMode = pr.getString("ord", null)?.let { runCatching { DjOrderMode.valueOf(it) }.getOrNull() } ?: if (pr.getBoolean("sdj", true)) DjOrderMode.SMART_SHUFFLE else DjOrderMode.SHUFFLE,
                    discoveryMode = pr.getString("disc_mode", null)?.let { runCatching { DjDiscoveryMode.valueOf(it) }.getOrNull() } ?: DjDiscoveryMode.BALANCED,
                    mixLengthMode = pr.getString("mix_len", null)?.let { runCatching { MixLengthMode.valueOf(it) }.getOrNull() } ?: MixLengthMode.FULL,
                    mixFxProfile = pr.getString("mix_fx", null)?.let { runCatching { MixFxProfile.valueOf(it) }.getOrNull() } ?: MixFxProfile.SMOOTH,
                    tempoMatch = pr.getBoolean("tm", true),
                    lufsNorm = pr.getBoolean("ln", true),
                    lufsTarget = pr.getFloat("lufs_t", -11f).coerceIn(-16f, -8f),
                    prevRewinds = pr.getBoolean("pr", true),
                    autoAnalyze = pr.getBoolean("auto_ana", true),
                    nextDjTarget = nextDjTarget,
                    status = AppStrings.current().statusReadyPrompt
                )
            }
            ResonaAudioEngine.pushMasterDsp(EqStore.config.value)
            deckA = buildDeck(c, true); deckB = buildDeck(c, false)
        }
        if (!mediaObserverRegistered) {
            mediaObserverRegistered = true
            val obs = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    mediaRescanJob?.cancel()
                    mediaRescanJob = scope.launch {
                        delay(2500L)
                        appCtx?.let { syncLibrarySilently(it) }
                    }
                }
            }
            if (runCatching {
                c.contentResolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, obs)
                true
            }.getOrDefault(false)) {
                mediaObserver = obs
            }
        }
        if (tickerJob == null) startTicker()
    }

    private fun broadcastEq(ctx: Context, sid: Int) {
        val cfg = EqStore.config.value
        if (cfg.dvcEnabled || !cfg.allowExternalEq) return
        if (sid > 0 && openSessions.add(sid)) {
            ctx.sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            })
            _state.update { it.copy(eqSessionCount = openSessions.size) }
        }
    }


    fun applyPreferredAudioDevice(dev: android.media.AudioDeviceInfo?, forceReopen: Boolean) {
        scope.launch {
            val cfg = EqStore.config.value
            val targetRoute = AudioProfileManager.state.value.activeRoute
            val tryExcl = cfg.aaudioExclusive && targetRoute != AudioOutputRoute.BLUETOOTH
            if (NativeAudioEngine.loaded) {
                if (cfg.driver == AudioDriver.AUDIOTRACK) {
                    AudioTrackRunner.setPreferredDevice(dev)
                } else {
                    val reopened = withContext(Dispatchers.IO) {
                        NativeAudioEngine.setPreferredDevice(dev?.id ?: 0, tryExcl, forceReopen)
                    }
                    if (reopened) {
                        (if (activeIsA) sinkA else sinkB)?.refreshOutputSpec()
                    }
                }
            }
            runCatching { deckA?.setPreferredAudioDevice(dev) }
            runCatching { deckB?.setPreferredAudioDevice(dev) }
            AiDjController.setPreferredAudioDevice(dev)
        }
    }

    fun recreateDecksForAudioConfig() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            scope.launch { recreateDecksForAudioConfig() }
            return
        }
        val ctx = appCtx ?: return
        val wasPlaying = _state.value.isPlaying
        val cur = queue.getOrNull(queueIndex)
        val resumePos = _playbackPosMs.value.coerceAtLeast(0L)
        val rm = if (_state.value.repeatMode == DjRepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        AudioSpectrumBus.clear()
        applyDvcSessionMode()

        deckA?.release(); deckB?.release()
        sinkA = null; sinkB = null; nativeSessionA = 0; nativeSessionB = 0
        ResonaAudioEngine.releaseOutput()
        ResonaAudioEngine.pushMasterDsp(EqStore.config.value)
        deckA = buildDeck(ctx, true).apply { repeatMode = rm }
        deckB = buildDeck(ctx, false).apply { repeatMode = rm }
        fadeActionJob?.cancel(); fadeActionJob = null; pauseFadeMultiplier = 1f
        duckJob?.cancel(); duckJob = null; duckMultiplier = 1f; rawVolA = 1f; rawVolB = 0f
        activeIsA = true
        procA.resetTransition(); procB.resetTransition()

        if (cur != null) {
            if (JamManager.isGuestActive()) {
                startGuestDirect(cur, resumePos, wasPlaying)
            } else {
                pendingRestoreTrackId = cur.id
                pendingRestorePosMs = resumePos
                if (wasPlaying) startDirect(cur)
            }
        }
    }

    fun applyDvcSessionMode() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            scope.launch { applyDvcSessionMode() }
            return
        }
        val ctx = appCtx ?: return
        val cfg = EqStore.config.value
        if (cfg.dvcEnabled || !cfg.allowExternalEq) {
            openSessions.forEach { sid ->
                ctx.sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                })
            }
            openSessions.clear()
            _state.update { it.copy(eqSessionCount = 0) }
        } else {
            val sA = nativeSessionA.takeIf { it > 0 } ?: (deckA?.audioSessionId ?: 0)
            val sB = nativeSessionB.takeIf { it > 0 } ?: (deckB?.audioSessionId ?: 0)
            if (sA > 0) broadcastEq(ctx, sA)
            if (sB > 0) broadcastEq(ctx, sB)
        }
    }

    private fun ensureDeckDecoderMode(isDeckA: Boolean, trackId: Long) {
        val wantFfmpeg = trackId !in ffmpegFailedTrackIds
        val curFfmpeg = if (isDeckA) deckAPreferFfmpeg else deckBPreferFfmpeg
        if (curFfmpeg == wantFfmpeg) return
        val ctx = appCtx ?: return
        if (isDeckA) {
            deckA?.release()
            sinkA = null; nativeSessionA = 0
            deckA = buildDeck(ctx, true, preferFfmpeg = wantFfmpeg)
        } else {
            deckB?.release()
            sinkB = null; nativeSessionB = 0
            deckB = buildDeck(ctx, false, preferFfmpeg = wantFfmpeg)
        }
    }

    private fun buildDeck(ctx: Context, isDeckA: Boolean, preferFfmpeg: Boolean = true): ExoPlayer {
        if (isDeckA) deckAPreferFfmpeg = preferFfmpeg else deckBPreferFfmpeg = preferFfmpeg
        val rf = object : DefaultRenderersFactory(ctx) {
            init {
                setEnableDecoderFallback(true)
                setExtensionRendererMode(
                    if (preferFfmpeg) EXTENSION_RENDERER_MODE_PREFER else EXTENSION_RENDERER_MODE_OFF
                )
            }
            override fun buildAudioSink(c: Context, f: Boolean, p: Boolean): AudioSink {
                val fallback = DefaultAudioSink.Builder(c).setEnableFloatOutput(true).build()
                val sink = ResonaAudioSink(
                    delegate = fallback,
                    deckLane = if (isDeckA) 0 else 1,
                    onOutputInfo = { spec, sid ->
                        scope.launch {
                            if (isDeckA) { outputSpecA = spec; if (sid > 0) nativeSessionA = sid }
                            else { outputSpecB = spec; if (sid > 0) nativeSessionB = sid }
                            if (activeIsA == isDeckA) _state.update { it.copy(activeOutputSpec = spec) }
                            if (sid > 0) broadcastEq(ctx, sid)
                        }
                    }
                )
                sink.setLufsGain(if (isDeckA) lufsGainA else lufsGainB)
                if (isDeckA) sinkA = sink else sinkB = sink
                return sink
            }
        }
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val extractors = DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 30_000, 250, 500)
            .setTargetBufferBytes(32 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        val trackSelector = DefaultTrackSelector(ctx).apply {
            setParameters(
                buildUponParameters()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_IMAGE, true)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            )
        }
        val player = ExoPlayer.Builder(ctx, rf)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx, extractors))
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .build()
        player.setAudioAttributes(attrs, false)
        AudioProfileManager.activeDeviceInfo()?.let { dev -> runCatching { player.setPreferredAudioDevice(dev) } }
        player.setWakeMode(C.WAKE_MODE_LOCAL)
        player.repeatMode = if (_state.value.repeatMode == DjRepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(sid: Int) = broadcastEq(ctx, sid)
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && activeDeck() === player) consecutiveErrors = 0
                if (playbackState == Player.STATE_ENDED && activeDeck() === player) {
                    val st = _state.value
                    if (st.isPlaying && !st.isMixing && st.repeatMode != DjRepeatMode.ONE) onTrackEndedNaturally()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (activeDeck() === player) handleActiveDeckError(error)
                else {
                    android.util.Log.w("ResonaAudio", "Spare deck error: ${error.errorCodeName}", error)
                    val spareUsesFfmpeg = if (activeIsA) deckBPreferFfmpeg else deckAPreferFfmpeg
                    if (spareUsesFfmpeg) queue.getOrNull(queueIndex + 1)?.id?.let { ffmpegFailedTrackIds.add(it) }
                    mixJob?.cancel(); mixJob = null; player.stop(); spareProc().resetTransition(); setDeckVol(player, 0f)
                    if (_state.value.isMixing) { _mixProgress.value = 0f; _state.update { it.copy(isMixing = false, mixProgress = 0f, status = AppStrings.current().statusOnAir) } }
                }
            }
        })
        return player
    }

    private fun handleActiveDeckError(error: PlaybackException) {
        val st = _state.value
        val cur = queue.getOrNull(queueIndex)
        val isGuest = JamManager.isGuestActive()
        val errMsg = error.errorCodeName.ifBlank { "Playback error" }
        activeGuestTransitionId = -1L
        mixJob?.cancel(); mixJob = null; cancelTail(); procA.resetTransition(); procB.resetTransition()

        android.util.Log.e("ResonaAudio", "Active deck error on ${cur?.fileName}: $errMsg (code=${error.errorCode})", error)
        val activeUsesFfmpeg = if (activeIsA) deckAPreferFfmpeg else deckBPreferFfmpeg
        val isHardIoErr = error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION

        if (cur != null && activeUsesFfmpeg && !isHardIoErr && ffmpegFailedTrackIds.add(cur.id)) {
            ensureDeckDecoderMode(activeIsA, cur.id)
            if (isGuest) startGuestDirect(cur, _playbackPosMs.value, st.isPlaying) else startDirect(cur)
            return
        }
        if (!isGuest && cur != null && !isHardIoErr && (_playbackPosMs.value > 0L || cur.cueInMs > 1000L) && zeroCueRetryTrackIds.add(cur.id)) {
            startDirect(cur)
            return
        }

        val rootCause = generateSequence(error.cause) { it.cause }.lastOrNull()
        val causeHint = rootCause?.let { rc ->
            val cls = rc.javaClass.simpleName.ifBlank { "Error" }
            val msg = rc.message?.take(48)?.takeIf { it.isNotBlank() }
            if (msg != null) "$cls: $msg" else cls
        }
        val en = AppStrings.current().isEn
        val detail = buildString {
            cur?.title?.take(24)?.let { append(it).append(" · ") }
            append(causeHint ?: errMsg)
        }
        AppToast.show(
            if (en) "Playback error: $detail" else "Ошибка: $detail",
            isError = true,
            durationMs = 4500L
        )
        if (!isGuest && st.isPlaying && queueIndex + 1 in queue.indices && consecutiveErrors < 3) {
            consecutiveErrors++
            _state.update { it.copy(isMixing = false, mixProgress = 0f, status = "Skip ($errMsg)") }
            skipToIndex(queueIndex + 1, autoPlayIfPaused = true)
        } else {
            consecutiveErrors = 0
            pause(abandonFocus = !isGuest, smooth = false)
            _state.update { it.copy(isMixing = false, mixProgress = 0f, status = errMsg) }
        }
    }

    fun recentArtistChain(limit: Int = 6, fromIndex: Int = -1): List<String> {
        val onMain = Looper.myLooper() == Looper.getMainLooper()
        val stSnap = if (onMain) null else _state.value
        val qList = if (onMain) queue else stSnap!!.queue
        val allSnap = if (onMain) tracks else stSnap!!.allTracks
        val baseIdx = if (fromIndex >= 0) fromIndex else (if (onMain) queueIndex else stSnap!!.queueIndex)
        val seen = HashSet<String>()
        val out = ArrayList<String>(limit)
        if (qList.isNotEmpty()) {
            val start = baseIdx.coerceIn(0, qList.lastIndex)
            for (i in start downTo (start - limit * 2).coerceAtLeast(0)) {
                val tr = qList.getOrNull(i) ?: continue
                val art = splitTrackArtists(tr.artist).firstOrNull()?.trim().orEmpty()
                if (art.isNotEmpty() && !art.equals("Unknown", true) && seen.add(art.lowercase())) {
                    out.add(art)
                    if (out.size >= limit) return out
                }
            }
        }
        for (art in PlaybackStatsStore.getRecentlyPlayedArtists(allSnap, limit)) {
            if (seen.add(art.lowercase())) {
                out.add(art)
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun vibeAnchorWindow(atIdx: Int = queueIndex): List<Track> {
        if (queue.isEmpty()) return emptyList()
        val end = atIdx.coerceIn(0, queue.lastIndex)
        val start = (end - 3).coerceAtLeast(0)
        return queue.subList(start, end + 1).toList()
    }

    private fun pickPoolTrack(
        last: Track?,
        pool: List<Track>,
        recentIds: Set<Long>,
        mode: DjOrderMode,
        ordered: List<Track>? = null,
        discMode: DjDiscoveryMode = _state.value.discoveryMode,
        recentArts: List<String> = recentArtistChain(),
        ignoreTop: Boolean = activeMood?.let { it.preferLastFmTop || it.listFilter == "top" || it.listFilter == "favorites" } ?: false,
        vibeAnchor: List<Track> = emptyList(),
        allowDrift: Boolean = false
    ): Track? = when (mode) {
        DjOrderMode.SMART_SHUFFLE -> TrackRepository.pickNext(last, pool, recentIds, false, discMode, recentArts, ignoreTop, vibeAnchor, allowDrift)
        DjOrderMode.SHUFFLE -> {
            val fresh = pool.filter { it.id !in recentIds }.ifEmpty { pool }
            val scored = fresh.map { t ->
                t to (PlaybackStatsStore.scoreTrackRotation(t, pool.size, discMode, recentArts, ignoreTop, allowDrift) + (Math.random() * 26.0).toFloat())
            }
            PlaybackStatsStore.weightedPick(scored, topK = 16, temperature = 16f) ?: fresh.randomOrNull()
        }
        DjOrderMode.SEQUENTIAL -> {
            val ord = ordered ?: pool.sortedWith(compareBy<Track>({ it.folderPath.lowercase() }, { it.title.lowercase() }))
            if (ord.isEmpty()) null
            else if (last == null) ord.first()
            else {
                val idx = ord.indexOfFirst { it.id == last.id }
                if (idx >= 0) ord[(idx + 1) % ord.size] else ord.first()
            }
        }
    }

    fun activeMoodPrompt(): String = activeMood?.let { "${it.label} (${it.prompt})" } ?: ""

    fun cancelDjRequest() {
        requestJob?.cancel(); requestJob = null
        _state.update { it.copy(isRequestBusy = false) }
        if (!AiDjController.uiState.value.isSpeaking) AiDjController.setLiveLoading(false)
    }

    fun clearActiveMood() {
        requestJob?.cancel(); requestJob = null
        activeMood = null; isManualMood = false
        _state.update { it.copy(activeMoodLabel = "", isRequestBusy = false) }
        regenerateQueue()
    }

    private fun buildCycleRecentIds(pool: List<Track>): HashSet<Long> {
        val recent = HashSet<Long>()
        if (pool.size <= 1) return recent
        val poolIds = pool.mapTo(HashSet()) { it.id }
        val cap = minOf(45, pool.size)
        val tail = HashSet<Long>()
        for (i in queue.lastIndex downTo 0) {
            val id = queue[i].id
            if (id !in poolIds) continue
            if (!tail.add(id)) break
            if (tail.size >= cap) break
        }
        if (tail.size >= pool.size) {
            queue.lastOrNull()?.id?.let { recent.add(it) }
        } else {
            recent.addAll(tail)
        }
        val statsCooldown = PlaybackStatsStore.getRecentCooldownIds(pool, maxFraction = 0.60f, mode = _state.value.discoveryMode)
        for (cid in statsCooldown) {
            if (recent.size >= (pool.size * 0.78f).toInt().coerceAtLeast(1)) break
            recent.add(cid)
        }
        return recent
    }

    private fun mergedJamPool(): List<Track> {
        if (!JamManager.isHostSharedPoolActive() || jamExtraTracks.isEmpty()) return tracks
        return tracks + jamExtraTracks
    }

    private fun ensureQueueAhead() {
        if (JamManager.isGuestActive()) return
        val basePool = mergedJamPool()
        if (basePool.isEmpty()) return
        if (queueIndex > 25 && !_state.value.isMixing) {
            val drop = queueIndex - 20
            if (drop > 0 && drop < queue.size) { queue.subList(0, drop).clear(); queueIndex -= drop }
        }
        val mode = _state.value.orderMode
        val mood = activeMood
        val ctxPool = if (mood == null) contextSource?.takeIf { it.isNotEmpty() } else null
        val activePool = when {
            mood != null -> DjRequestEngine.filterAndRankPool(basePool, mood).ifEmpty { basePool }
            ctxPool != null -> ctxPool
            else -> basePool
        }
        val orderedPool = if (mode == DjOrderMode.SEQUENTIAL) {
            if (ctxPool != null) ctxPool
            else activePool.sortedWith(compareBy<Track>({ it.folderPath.lowercase() }, { it.title.lowercase() }))
        } else null
        val recentIds = buildCycleRecentIds(activePool)
        val anchorWindow = ArrayDeque<Track>().apply { vibeAnchorWindow(queueIndex).forEach { addLast(it) } }
        val canDrift = mood == null && ctxPool == null && mode == DjOrderMode.SMART_SHUFFLE && activePool.size >= 40
        var genStep = 0
        while (queue.size - queueIndex < 4) {
            val last = queue.lastOrNull()
            if (activePool.size > 1 && activePool.all { it.id in recentIds }) {
                recentIds.clear()
                last?.id?.let { recentIds.add(it) }
            }
            val tailArts = recentArtistChain(5, queue.lastIndex)
            val driftNow = canDrift && genStep > 0 && genStep % 5 == 0
            val nxt = pickPoolTrack(last, activePool, recentIds, mode, orderedPool, recentArts = tailArts, vibeAnchor = anchorWindow.toList(), allowDrift = driftNow) ?: break
            queue.add(nxt); recentIds.add(nxt.id)
            anchorWindow.addLast(nxt)
            while (anchorWindow.size > 4) anchorWindow.removeFirst()
            genStep++
        }
        val gen = ++queueGen
        queueFillJob?.cancel()
        val need = 22 - (queue.size - queueIndex)
        if (need <= 0) return
        val poolSnap = activePool
        val ordSnap = orderedPool
        val seedLast = queue.lastOrNull()
        val recentSnap = HashSet(recentIds)
        val discSnap = _state.value.discoveryMode
        val ignoreTopSnap = activeMood?.let { it.preferLastFmTop || it.listFilter == "top" || it.listFilter == "favorites" } ?: false
        val artWindow = ArrayDeque<String>().apply { recentArtistChain(5, queue.lastIndex).asReversed().forEach { addLast(it) } }
        val bgAnchor = ArrayDeque<Track>(anchorWindow)
        val stepBase = genStep
        queueFillJob = scope.launch {
            val extra = withContext(Dispatchers.Default) {
                val res = ArrayList<Track>(need)
                var prev = seedLast
                repeat(need) { idx ->
                    if (poolSnap.size > 1 && poolSnap.all { it.id in recentSnap }) {
                        recentSnap.clear()
                        prev?.id?.let { recentSnap.add(it) }
                    }
                    val curArts = artWindow.toList().asReversed()
                    val driftNow = canDrift && (stepBase + idx) > 0 && (stepBase + idx) % 5 == 0
                    val nxt = pickPoolTrack(prev, poolSnap, recentSnap, mode, ordSnap, discSnap, curArts, ignoreTopSnap, bgAnchor.toList(), allowDrift = driftNow) ?: return@withContext res
                    res.add(nxt); recentSnap.add(nxt.id); prev = nxt
                    bgAnchor.addLast(nxt)
                    while (bgAnchor.size > 4) bgAnchor.removeFirst()
                    splitTrackArtists(nxt.artist).firstOrNull()?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }?.let { a ->
                        artWindow.removeAll { it.equals(a, true) }
                        artWindow.addLast(a)
                        while (artWindow.size > 5) artWindow.removeFirst()
                    }
                }
                res
            }
            if (gen == queueGen && extra.isNotEmpty()) {
                queue.addAll(extra)
                _state.update { it.copy(queue = queue.toList(), next = queue.getOrNull(queueIndex + 1)) }
            }
        }
    }

    private fun preloadAround(ctx: Context) {
        val from = (queueIndex - 2).coerceAtLeast(0)
        val to = (queueIndex + 3).coerceAtMost(queue.lastIndex)
        if (from <= to) ArtworkLoader.preload(ctx, queue.subList(from, to + 1).toList())
        val anaFrom = queueIndex.coerceAtLeast(0)
        val anaTo = (queueIndex + 3).coerceAtMost(queue.lastIndex)
        if (anaFrom <= anaTo) TrackAnalyzer.analyzeUpcoming(ctx, queue.subList(anaFrom, anaTo + 1).toList())
    }

    fun priorityAnalyzeList(): List<Track> {
        if (queue.isEmpty()) return emptyList()
        val from = queueIndex.coerceAtLeast(0)
        val to = (queueIndex + 6).coerceAtMost(queue.lastIndex)
        return if (from <= to) queue.subList(from, to + 1).toList() else emptyList()
    }

    private fun startAutoAnalysisIfNeeded(ctx: Context, force: Boolean = false) {
        if (!_state.value.autoAnalyze) return
        if (tracks.any { TrackAnalyzer.needsAnalysis(it) }) {
            TrackAnalyzer.startBatchAnalysis(ctx, tracks, priorityAnalyzeList(), isAuto = !force)
        }
    }

    private fun rebuildQueueTailForSmartDj() {
        if (tracks.isEmpty() || !_state.value.smartDj || isManualMood) return
        val keepUntil = (queueIndex + 2).coerceAtMost(queue.size)
        while (queue.size > keepUntil) queue.removeAt(queue.lastIndex)
        ensureQueueAhead()
        appCtx?.let { preloadAround(it) }
    }

    fun applyAnalyzedTrack(fileName: String, meta: org.json.JSONObject) =
        applyAnalyzedTracks(mapOf(fileName to meta))

    fun applyAnalyzedTracks(entries: Map<String, org.json.JSONObject>) {
        if (entries.isEmpty()) return
        scope.launch {
            val snapTracks = tracks
            val (updatedById, mappedTracks, idxCnt) = withContext(Dispatchers.Default) {
                val byId = HashMap<Long, Track>(entries.size * 2)
                var anyCh = false
                var indexed = 0
                val nt = ArrayList<Track>(snapTracks.size)
                for (t in snapTracks) {
                    val m = entries[TrackRepository.indexKey(t)] ?: entries[t.fileName]
                    val u = if (m != null) { anyCh = true; TrackRepository.applyMeta(t, m).also { byId[it.id] = it } } else t
                    nt.add(u)
                    if (u.bpm > 0f && u.beatMs >= 0L && u.peak > 0f && u.wfVer >= TrackAnalyzer.WAVE_VER && u.structVer >= TrackAnalyzer.STRUCT_VER) indexed++
                }
                Triple(byId, if (anyCh) nt else null, indexed)
            }
            var changed = mappedTracks != null
            if (mappedTracks != null) {
                tracks = if (tracks === snapTracks) mappedTracks else tracks.map { updatedById[it.id] ?: it }
                contextSource = contextSource?.map { updatedById[it.id] ?: it }
            }
            for (i in queue.indices) {
                val qt = queue[i]
                val u = updatedById[qt.id] ?: (entries[TrackRepository.indexKey(qt)] ?: entries[qt.fileName])?.let { TrackRepository.applyMeta(qt, it) }
                if (u != null) { queue[i] = u; changed = true }
            }
            if (changed) {
                val cur = queue.getOrNull(queueIndex)
                if (cur != null && (updatedById.containsKey(cur.id) || entries.containsKey(TrackRepository.indexKey(cur)) || entries.containsKey(cur.fileName)) && !_state.value.isMixing) {
                    setActiveLufsGain(lufsGain(cur))
                }
                if (queueBuiltWithoutBpm && idxCnt >= minOf(24, tracks.size)) {
                    queueBuiltWithoutBpm = false
                    rebuildQueueTailForSmartDj()
                }
                val nxt = queue.getOrNull(queueIndex + 1)
                _state.update {
                    it.copy(
                        allTracks = tracks,
                        indexedCount = idxCnt,
                        queue = queue.toList(),
                        current = cur ?: it.current,
                        next = nxt
                    )
                }
            }
        }
    }

    fun onBatchAnalysisFinished() {
        scope.launch {
            val idxCnt = tracks.count { it.bpm > 0f && it.beatMs >= 0L && it.peak > 0f && it.wfVer >= TrackAnalyzer.WAVE_VER && it.structVer >= TrackAnalyzer.STRUCT_VER }
            if (queueBuiltWithoutBpm && idxCnt >= 4) {
                queueBuiltWithoutBpm = false
                rebuildQueueTailForSmartDj()
                _state.update {
                    it.copy(
                        indexedCount = idxCnt,
                        queue = queue.toList(),
                        next = queue.getOrNull(queueIndex + 1)
                    )
                }
            }
        }
    }

    private fun computeExitForTrack(st: DjUiState, cur: Track?, nxt: Track?, durMs: Long): Pair<Long, Boolean> {
        if (cur == null || durMs <= 0L) return durMs to false
        val dir = if (nxt != null) AiDjController.peekMixDirective(cur.id, nxt.id) else null
        val isFav = FavoritesStore.isFavorite(cur.id)
        val plays = PlaybackStatsStore.stats.value[cur.id]?.playCount ?: 0
        return AutoMixPlanner.resolveExitPoint(cur, durMs, st.mixLengthMode, dir, isFav, plays, bypassedMidOutTrackId == cur.id)
    }

    private fun computeMidMarkerMs(st: DjUiState, cur: Track?, nxt: Track?, durMs: Long): Long {
        if (cur == null || !st.autoMix || st.orderMode != DjOrderMode.SMART_SHUFFLE || st.repeatMode == DjRepeatMode.ONE || st.mixLengthMode == MixLengthMode.FULL) return 0L
        val (exitMs, isMid) = computeExitForTrack(st, cur, nxt, durMs)
        return if (isMid) exitMs else 0L
    }

    fun onMixDirectiveReady(curId: Long, nextId: Long) {
        scope.launch {
            val st = _state.value
            val cur = st.current ?: return@launch
            if (cur.id != curId) return@launch
            val marker = computeMidMarkerMs(st, cur, st.next, st.durationMs.takeIf { it > 0L } ?: cur.durationMs)
            if (marker != st.activeMidOutMs) _state.update { it.copy(activeMidOutMs = marker) }
        }
    }

    private fun syncQueueState(isPlaying: Boolean, isMixing: Boolean, posMs: Long? = null, status: String? = null) {
        if (posMs != null) publishPlaybackPos(posMs)
        if (!isMixing) _mixProgress.value = 0f
        val cur = queue.getOrNull(queueIndex)
        val nxt = queue.getOrNull(queueIndex + 1)
        if (cur?.id != bypassedMidOutTrackId) bypassedMidOutTrackId = -1L
        _state.update {
            val dur = cur?.durationMs ?: it.durationMs
            val midMarker = computeMidMarkerMs(it, cur, nxt, dur)
            it.copy(
                queue = queue.toList(), queueIndex = queueIndex, current = cur, next = nxt,
                isPlaying = isPlaying, isMixing = isMixing, mixProgress = if (isMixing) it.mixProgress else 0f,
                activeMixStyleLabel = if (isMixing) it.activeMixStyleLabel else "",
                activeMidOutMs = midMarker,
                positionMs = posMs ?: it.positionMs, durationMs = dur,
                tracksSinceLastDj = tracksSinceLastDj, nextDjTarget = nextDjTarget,
                activeContextLabel = if (activeMood == null) contextLabel else "",
                activeContextCount = if (activeMood == null && contextLabel.isNotEmpty()) (contextSource?.size ?: 0) else 0,
                activeOutputSpec = (if (activeIsA) outputSpecA else outputSpecB).ifBlank { it.activeOutputSpec },
                status = status ?: it.status
            )
        }
        LastFmStore.onTrackStateChanged(cur, isPlaying)
        PlaybackStatsStore.onTrackStateChanged(cur, isPlaying)
        savePlaybackCheckpoint(posMs)
        maybeScheduleRadioPrefetch()
        if (JamManager.isHostActive()) {
            appCtx?.let { preloadJamHostTracks(it) }
            JamManager.onHostPlaybackChanged()
        }
        val cb = onStateChanged
        if (cb != null) cb.invoke()
        else if (isPlaying) appCtx?.let { DjService.send(it, DjService.ACT_SYNC) }
    }

    fun loadLibrary(ctx: Context, resetQueue: Boolean = false) {
        init(ctx)
        scope.launch {
            _state.update { it.copy(status = AppStrings.current().statusScanning) }
            val list = withContext(Dispatchers.IO) { TrackRepository.scanTracks(ctx) }
            tracks = list
            val idxCnt = list.count { it.bpm > 0f && it.beatMs >= 0L && it.peak > 0f && it.wfVer >= TrackAnalyzer.WAVE_VER && it.structVer >= TrackAnalyzer.STRUCT_VER }
            if (resetQueue) {
                contextSource = null; contextLabel = ""
                mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
                pendingVibeTrackId = -1L
                val curId = queue.getOrNull(queueIndex)?.id
                val kept = if (curId != null) list.firstOrNull { it.id == curId } else null
                if (kept != null) {
                    queue.clear(); queue.add(kept); queueIndex = 0
                    ensureQueueAhead()
                } else {
                    AiDjController.stopSpeaking()
                    deckA?.stop(); deckB?.stop()
                    queue.clear(); queueIndex = 0
                    pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L; _playbackPosMs.value = 0L
                    if (list.isNotEmpty()) ensureQueueAhead()
                }
            } else if (list.isNotEmpty() && queue.isEmpty()) {
                val pr = ctx.applicationContext.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)
                val savedId = pr.getLong("last_track_id", -1L)
                val savedFile = pr.getString("last_track_file", "") ?: ""
                val savedPos = pr.getLong("last_pos_ms", 0L)
                val restored = list.firstOrNull { it.id == savedId }
                    ?: list.firstOrNull { savedFile.isNotEmpty() && it.fileName == savedFile }
                queueIndex = 0
                if (restored != null) {
                    queue.add(restored)
                    val maxPos = (restored.durationMs - 3000L).coerceAtLeast(0L)
                    val safePos = if (savedPos in 1000L..maxPos) savedPos else 0L
                    pendingRestoreTrackId = restored.id
                    pendingRestorePosMs = safePos
                    _playbackPosMs.value = safePos
                }
                ensureQueueAhead()
            }
            if (queue.isNotEmpty()) preloadAround(ctx)
            val cur = queue.getOrNull(queueIndex)
            _state.update {
                val activeTrack = if (resetQueue) cur else (it.current ?: cur)
                val stillPlaying = if (resetQueue && cur?.id != it.current?.id) false else it.isPlaying
                it.copy(
                    tracksCount = list.size, indexedCount = idxCnt, allTracks = list,
                    libraryRev = it.libraryRev + 1,
                    queue = queue.toList(), queueIndex = queueIndex,
                    current = activeTrack, next = queue.getOrNull(queueIndex + 1),
                    isPlaying = stillPlaying,
                    positionMs = _playbackPosMs.value,
                    durationMs = activeTrack?.durationMs ?: 0L,
                    status = if (list.isEmpty()) AppStrings.current().statusNoTracks else String.format(AppStrings.current().statusTracksReady, list.size) + if (idxCnt > 0) " (BPM: $idxCnt)" else ""
                )
            }
            onStateChanged?.invoke()
            queueBuiltWithoutBpm = idxCnt < minOf(15, list.size)
            startAutoAnalysisIfNeeded(ctx)
        }
    }

    fun checkLibraryUpdates(ctx: Context) {
        if (tracks.isEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastResumeCheckMs < 20_000L) return
        lastResumeCheckMs = now
        syncLibrarySilently(ctx)
    }

    fun syncLibrarySilently(ctx: Context) {
        scope.launch {
            val prevTracks = tracks
            val diffRes = withContext(Dispatchers.IO) {
                val list = TrackRepository.scanTracks(ctx)
                val oldById = HashMap<Long, Track>(prevTracks.size * 2)
                for (t in prevTracks) oldById[t.id] = t
                var same = prevTracks.size == list.size
                if (same) {
                    for (t in list) {
                        val o = oldById[t.id]
                        if (o == null || o.title != t.title || o.artist != t.artist || o.album != t.album || o.durationMs != t.durationMs || o.folderPath != t.folderPath) {
                            same = false; break
                        }
                    }
                }
                if (same) return@withContext null
                val newIds = HashSet<Long>(list.size * 2)
                val merged = ArrayList<Track>(list.size)
                val added = ArrayList<Track>()
                var indexed = 0
                for (t in list) {
                    newIds.add(t.id)
                    val prev = oldById[t.id]
                    val m = if (prev != null && !TrackAnalyzer.needsAnalysis(prev) && TrackAnalyzer.needsAnalysis(t))
                        t.copy(bpm = prev.bpm, key = prev.key, energy = prev.energy, lufs = prev.lufs, cueInMs = prev.cueInMs, cueOutMs = prev.cueOutMs, waveform = prev.waveform, beatMs = prev.beatMs, introBass = prev.introBass, outroBass = prev.outroBass, peak = prev.peak, wfVer = prev.wfVer, midOutMs = prev.midOutMs, earlyInMs = prev.earlyInMs, structVer = prev.structVer)
                    else t
                    merged.add(m)
                    if (prev == null) added.add(m)
                    if (m.bpm > 0f && m.beatMs >= 0L && m.peak > 0f && m.wfVer >= TrackAnalyzer.WAVE_VER && m.structVer >= TrackAnalyzer.STRUCT_VER) indexed++
                }
                Pair(Triple(merged, added, newIds), indexed)
            } ?: return@launch

            val (triple, idxCnt) = diffRes
            val (merged, added, newIds) = triple
            val list = merged
            tracks = merged
            contextSource?.let { prevCtx ->
                val mergedById = merged.associateBy { it.id }
                val updatedCtx = prevCtx.mapNotNull { mergedById[it.id] }
                if (updatedCtx.isNotEmpty()) contextSource = updatedCtx
                else { contextSource = null; contextLabel = "" }
            }
            if (queue.isNotEmpty()) {
                val curTrack = queue.getOrNull(queueIndex)
                if (curTrack != null && !curTrack.isRadio && !curTrack.isRemoteJam && curTrack.id !in newIds) {
                    val remapped = merged.firstOrNull {
                        it.fileName.equals(curTrack.fileName, ignoreCase = true) &&
                            it.folderPath.equals(curTrack.folderPath, ignoreCase = true)
                    } ?: merged.firstOrNull { it.fileName.equals(curTrack.fileName, ignoreCase = true) }
                    if (remapped != null) queue[queueIndex] = remapped
                }
                var i = queue.lastIndex
                while (i > queueIndex) {
                    if (!queue[i].isRadio && !queue[i].isRemoteJam && queue[i].id !in newIds) queue.removeAt(i)
                    i--
                }
                ensureQueueAhead()
            } else if (list.isNotEmpty()) {
                ensureQueueAhead()
                preloadAround(ctx)
            }
            val cur = queue.getOrNull(queueIndex)
            _state.update {
                it.copy(
                    tracksCount = merged.size,
                    indexedCount = idxCnt,
                    allTracks = merged,
                    libraryRev = it.libraryRev + 1,
                    queue = queue.toList(),
                    current = cur ?: it.current,
                    next = queue.getOrNull(queueIndex + 1)
                )
            }
            if (_state.value.autoAnalyze) {
                if (added.isNotEmpty()) TrackAnalyzer.enqueueNewTracks(ctx, added)
                else startAutoAnalysisIfNeeded(ctx)
            }
        }
    }

    internal fun lufsGain(t: Track): Float {
        if (!_state.value.lufsNorm) return 1f
        val raw = 10f.pow(((_state.value.lufsTarget - t.lufs).coerceIn(-12f, 4f)) / 20f)
        val maxSafe = (0.98f / (if (t.peak > 0.05f) t.peak else 1f)).coerceIn(0.45f, 1.58f)
        return raw.coerceIn(0.35f, maxSafe)
    }
    fun savePlaybackCheckpoint(overridePosMs: Long? = null) {
        val cur = queue.getOrNull(queueIndex) ?: return
        if (cur.isRadio || cur.isRemoteJam) return
        val pos = (overridePosMs ?: _playbackPosMs.value).coerceIn(0L, cur.durationMs.coerceAtLeast(0L))
        appCtx?.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)?.edit()
            ?.putLong("last_track_id", cur.id)
            ?.putString("last_track_file", cur.fileName)
            ?.putLong("last_pos_ms", pos)
            ?.apply()
        lastCheckpointAtMs = System.currentTimeMillis()
    }

    fun setCrossfade(sec: Float) { _state.update { it.copy(crossfadeSec = sec.coerceIn(4f, 14f)) }; saveMixer() }
    fun setQuickFade(ms: Int) { _state.update { it.copy(quickFadeMs = ms.coerceIn(0, 500)) }; saveMixer() }
    fun setPlayPauseFade(ms: Int) { _state.update { it.copy(playPauseFadeMs = ms.coerceIn(0, 800)) }; saveMixer() }
    fun setAutoMix(enabled: Boolean) { _state.update { it.copy(autoMix = enabled) }; saveMixer() }
    fun toggleAutoMix(): Boolean { val nxt = !_state.value.autoMix; setAutoMix(nxt); return nxt }
    fun setBassSwap(enabled: Boolean) { _state.update { it.copy(bassSwap = enabled) }; saveMixer() }
    fun setVocalDuckMix(enabled: Boolean) { _state.update { it.copy(vocalDuckMix = enabled) }; saveMixer() }
    fun toggleRepeat(): DjRepeatMode {
        val nxt = if (_state.value.repeatMode == DjRepeatMode.OFF) DjRepeatMode.ONE else DjRepeatMode.OFF
        val rm = if (nxt == DjRepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        deckA?.repeatMode = rm; deckB?.repeatMode = rm
        _state.update { it.copy(repeatMode = nxt) }
        return nxt
    }

    fun sleepPlaylistRemainingTracks(): Int {
        val ctxList = contextSource
        if (ctxList != null && ctxList.isNotEmpty()) {
            val cur = queue.getOrNull(queueIndex)
            val idxInCtx = if (_state.value.orderMode == DjOrderMode.SEQUENTIAL && cur != null) {
                ctxList.indexOfFirst { it.id == cur.id }.takeIf { it >= 0 } ?: (contextPlayedCount % ctxList.size)
            } else {
                contextPlayedCount % ctxList.size
            }
            return (ctxList.size - idxInCtx).coerceAtLeast(1)
        }
        return sleepQueueRemainingTracks()
    }

    fun sleepQueueRemainingTracks(): Int =
        if (queue.isEmpty()) 0 else (queue.size - queueIndex).coerceAtLeast(1)

    fun estimateTracksRemainingMs(tracksAfterCurrent: Int, curPos: Long = _playbackPosMs.value, curDur: Long = _state.value.durationMs): Long {
        var total = (curDur - curPos).coerceAtLeast(0L)
        val endIdx = (queueIndex + tracksAfterCurrent).coerceAtMost(queue.lastIndex)
        for (i in (queueIndex + 1)..endIdx) {
            total += queue[i].durationMs.coerceAtLeast(0L)
        }
        return total
    }

    private fun isFinalSleepTrack(mode: SleepTimerMode = _sleepTimer.value.mode): Boolean =
        DjSleepTimerController.isFinalSleepTrack(mode, sleepTracksAfterCurrent)

    private fun onAdvancedTrackForSleep(delta: Int = 1) {
        if (delta == 0) return
        if (contextSource != null) contextPlayedCount = (contextPlayedCount + delta).coerceAtLeast(0)
        val cur = _sleepTimer.value
        if (cur.mode == SleepTimerMode.END_OF_PLAYLIST || cur.mode == SleepTimerMode.END_OF_QUEUE) {
            sleepTracksAfterCurrent = (sleepTracksAfterCurrent - delta).coerceAtLeast(0)
            val est = estimateTracksRemainingMs(sleepTracksAfterCurrent, 0L, queue.getOrNull(queueIndex)?.durationMs ?: 0L)
            _sleepTimer.value = SleepTimerState(cur.mode, est, 0L, sleepTracksAfterCurrent + 1, false)
        }
    }

    fun setSleepTimerMinutes(minutes: Int) {
        val mins = minutes.coerceIn(1, 1440)
        val ms = mins * 60_000L
        sleepEndRealtimeMs = SystemClock.elapsedRealtime() + ms
        sleepTargetClockMs = 0L
        sleepTracksAfterCurrent = 0
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        _sleepTimer.value = SleepTimerState(SleepTimerMode.COUNTDOWN, ms, 0L, 0, false)
    }

    fun setSleepTimerAtTime(hourOfDay: Int, minute: Int) {
        val h = hourOfDay.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val nowMs = System.currentTimeMillis()
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(java.util.Calendar.HOUR_OF_DAY, h)
            set(java.util.Calendar.MINUTE, m)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowMs + 1500L) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        val targetMs = cal.timeInMillis
        val rem = (targetMs - nowMs).coerceAtLeast(1000L)
        sleepEndRealtimeMs = SystemClock.elapsedRealtime() + rem
        sleepTargetClockMs = targetMs
        sleepTracksAfterCurrent = 0
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        _sleepTimer.value = SleepTimerState(SleepTimerMode.AT_TIME, rem, targetMs, 0, rem <= 10_000L)
    }

    fun addSleepTimerMinutes(deltaMinutes: Int) {
        val cur = _sleepTimer.value
        if (cur.mode != SleepTimerMode.COUNTDOWN && cur.mode != SleepTimerMode.AT_TIME) {
            if (deltaMinutes > 0) setSleepTimerMinutes(deltaMinutes)
            return
        }
        val now = SystemClock.elapsedRealtime()
        val nextEnd = sleepEndRealtimeMs.coerceAtLeast(now) + deltaMinutes * 60_000L
        val rem = nextEnd - now
        if (rem <= 0L) {
            cancelSleepTimer()
            return
        }
        sleepEndRealtimeMs = nextEnd
        if (cur.mode == SleepTimerMode.AT_TIME) {
            sleepTargetClockMs = System.currentTimeMillis() + rem
        }
        if (rem > 10_000L && sleepFadeMultiplier < 0.999f) {
            sleepFadeMultiplier = 1f
            applyDeckVolumes()
        }
        _sleepTimer.value = SleepTimerState(cur.mode, rem, sleepTargetClockMs, 0, rem <= 10_000L)
    }

    fun setSleepTimerEndOfTrack() {
        sleepEndRealtimeMs = 0L
        sleepTargetClockMs = 0L
        sleepTracksAfterCurrent = 0
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        val st = _state.value
        val rem = (st.durationMs - _playbackPosMs.value).coerceAtLeast(0L)
        _sleepTimer.value = SleepTimerState(SleepTimerMode.END_OF_TRACK, rem, 0L, 1, false)
    }

    fun setSleepTimerEndOfPlaylist() {
        sleepEndRealtimeMs = 0L
        sleepTargetClockMs = 0L
        val totalLeft = sleepPlaylistRemainingTracks().coerceAtLeast(1)
        sleepTracksAfterCurrent = (totalLeft - 1).coerceAtLeast(0)
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        val est = estimateTracksRemainingMs(sleepTracksAfterCurrent)
        _sleepTimer.value = SleepTimerState(SleepTimerMode.END_OF_PLAYLIST, est, 0L, totalLeft, false)
    }

    fun setSleepTimerEndOfQueue() {
        sleepEndRealtimeMs = 0L
        sleepTargetClockMs = 0L
        val totalLeft = sleepQueueRemainingTracks().coerceAtLeast(1)
        sleepTracksAfterCurrent = (totalLeft - 1).coerceAtLeast(0)
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        val est = estimateTracksRemainingMs(sleepTracksAfterCurrent)
        _sleepTimer.value = SleepTimerState(SleepTimerMode.END_OF_QUEUE, est, 0L, totalLeft, false)
    }

    fun cancelSleepTimer() {
        sleepEndRealtimeMs = 0L
        sleepTargetClockMs = 0L
        sleepTracksAfterCurrent = 0
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        _sleepTimer.value = SleepTimerState()
    }

    private fun finishSleepTimer() {
        sleepEndRealtimeMs = 0L
        sleepTargetClockMs = 0L
        sleepTracksAfterCurrent = 0
        _sleepTimer.value = SleepTimerState()
        if (_state.value.isPlaying) {
            sleepFadeMultiplier = 0f
            applyDeckVolumes()
            pause(smooth = false)
        }
        sleepFadeMultiplier = 1f
        applyDeckVolumes()
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Sleep timer paused playback" else "Таймер сна поставил паузу")
    }
    fun toggleSmartDj() { setOrderMode(if (_state.value.orderMode == DjOrderMode.SMART_SHUFFLE) DjOrderMode.SHUFFLE else DjOrderMode.SMART_SHUFFLE) }
    fun setOrderMode(mode: DjOrderMode) {
        val prev = _state.value.orderMode
        _state.update { it.copy(orderMode = mode, smartDj = mode == DjOrderMode.SMART_SHUFFLE) }
        saveMixer()
        if (prev != mode) regenerateQueue()
    }
    fun cycleOrderMode(): DjOrderMode {
        val nxt = when (_state.value.orderMode) {
            DjOrderMode.SEQUENTIAL -> DjOrderMode.SHUFFLE
            DjOrderMode.SHUFFLE -> DjOrderMode.SMART_SHUFFLE
            DjOrderMode.SMART_SHUFFLE -> DjOrderMode.SEQUENTIAL
        }
        setOrderMode(nxt)
        return nxt
    }
    fun setDiscoveryMode(mode: DjDiscoveryMode) {
        if (_state.value.discoveryMode == mode) return
        _state.update { it.copy(discoveryMode = mode) }
        saveMixer()
        regenerateQueue()
    }
    fun setMixLengthMode(mode: MixLengthMode) {
        if (_state.value.mixLengthMode == mode) return
        bypassedMidOutTrackId = -1L
        _state.update { cur ->
            val next = cur.copy(mixLengthMode = mode)
            val dur = next.durationMs.takeIf { it > 0L } ?: (next.current?.durationMs ?: 0L)
            next.copy(activeMidOutMs = computeMidMarkerMs(next, next.current, next.next, dur))
        }
        saveMixer()
    }
    fun cycleMixLengthMode(): MixLengthMode {
        val nxt = when (_state.value.mixLengthMode) {
            MixLengthMode.FULL -> MixLengthMode.CLUB_MID
            MixLengthMode.CLUB_MID -> MixLengthMode.DYNAMIC_AI
            MixLengthMode.DYNAMIC_AI -> MixLengthMode.FULL
        }
        setMixLengthMode(nxt)
        return nxt
    }
    fun setMixFxProfile(profile: MixFxProfile) {
        if (_state.value.mixFxProfile == profile) return
        _state.update { it.copy(mixFxProfile = profile) }
        saveMixer()
    }
    fun setTempoMatch(v: Boolean) { _state.update { it.copy(tempoMatch = v) }; saveMixer() }
    fun setLufsNorm(v: Boolean) { _state.update { it.copy(lufsNorm = v) }; saveMixer(); queue.getOrNull(queueIndex)?.let { setActiveLufsGain(lufsGain(it) )} }
    fun setLufsTarget(target: Float) { _state.update { it.copy(lufsTarget = target.coerceIn(-16f, -8f)) }; saveMixer(); queue.getOrNull(queueIndex)?.let { setActiveLufsGain(lufsGain(it) )} }
    fun setPrevRewinds(v: Boolean) { _state.update { it.copy(prevRewinds = v) }; saveMixer() }
    fun setAutoAnalyze(v: Boolean) {
        _state.update { it.copy(autoAnalyze = v) }
        saveMixer()
        if (v) appCtx?.let { startAutoAnalysisIfNeeded(it, force = true) }
        else TrackAnalyzer.stopBatch(userInitiated = true)
    }

    fun playTrackFromLibrary(track: Track) {
        val ctx = appCtx ?: return
        queue.getOrNull(queueIndex)?.takeIf { it.id != track.id }?.let { TasteGraph.recordManualTransition(it, track, weight = 1.4f) }
        PlaybackStatsStore.recordManualPick(track)
        if (PhoneConnectManager.state.value.controlPcMode) PhoneConnectManager.setControlPcMode(false)
        contextSource = null; contextLabel = ""; contextPlayedCount = 0
        if (activeMood != null) {
            activeMood = null; isManualMood = false
            _state.update { it.copy(activeMoodLabel = "", isRequestBusy = false) }
        }
        if (queue.getOrNull(queueIndex)?.id == track.id) { seekTo(0L); if (!_state.value.isPlaying) togglePlay(ctx); return }
        if (queue.isEmpty()) { queue.add(track); queueIndex = 0; ensureQueueAhead(); skipToIndex(0, autoPlayIfPaused = true); return }
        while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
        queue.add(track); ensureQueueAhead(); preloadAround(ctx)
        skipToIndex((queueIndex + 1).coerceIn(0, queue.lastIndex), autoPlayIfPaused = true)
    }

    fun enqueueNext(track: Track): Boolean {
        val ctx = appCtx ?: return false
        if (queue.isEmpty()) { queue.add(track); queueIndex = 0; ensureQueueAhead(); syncQueueState(_state.value.isPlaying, _state.value.isMixing); return true }
        if (queue.getOrNull(queueIndex)?.id == track.id) return false
        if (queue.getOrNull(queueIndex + 1)?.id == track.id) return false
        queue.getOrNull(queueIndex)?.let { TasteGraph.recordManualTransition(it, track, weight = 1.7f) }
        queue.add((queueIndex + 1).coerceAtMost(queue.size), track)
        if (_sleepTimer.value.mode == SleepTimerMode.END_OF_QUEUE) {
            sleepTracksAfterCurrent++
            _sleepTimer.value = _sleepTimer.value.copy(
                tracksLeft = sleepTracksAfterCurrent + 1,
                remainingMs = estimateTracksRemainingMs(sleepTracksAfterCurrent)
            )
        }
        preloadAround(ctx); syncQueueState(_state.value.isPlaying, _state.value.isMixing)
        return true
    }

    fun removeFromQueue(index: Int) {
        if (index !in queue.indices || index <= queueIndex) return
        val wasInSleepWindow = _sleepTimer.value.mode == SleepTimerMode.END_OF_QUEUE && index <= queueIndex + sleepTracksAfterCurrent
        queue.removeAt(index); ensureQueueAhead(); appCtx?.let { preloadAround(it) }
        if (wasInSleepWindow) {
            sleepTracksAfterCurrent = (sleepTracksAfterCurrent - 1).coerceAtLeast(0)
            _sleepTimer.value = _sleepTimer.value.copy(
                tracksLeft = sleepTracksAfterCurrent + 1,
                remainingMs = estimateTracksRemainingMs(sleepTracksAfterCurrent)
            )
        }
        syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun regenerateQueue() {
        if (tracks.isEmpty()) return
        if (queue.isNotEmpty()) while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
        ensureQueueAhead(); appCtx?.let { preloadAround(it) }
        syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun moveQueueItem(fromIdx: Int, toIdx: Int) {
        if (fromIdx !in queue.indices || toIdx !in queue.indices || fromIdx == toIdx) return
        if (fromIdx <= queueIndex || toIdx <= queueIndex) return
        val item = queue.removeAt(fromIdx)
        queue.add(toIdx, item)
        appCtx?.let { preloadAround(it) }
        syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun clearActiveContext() {
        contextSource = null
        contextLabel = ""
        contextPlayedCount = 0
        regenerateQueue()
    }

    fun syncPlayContext(list: List<Track>, label: String = "") {
        if (list.isEmpty()) return
        contextSource = list
        contextLabel = label
        activeMood = null; isManualMood = false
        _state.update { it.copy(activeMoodLabel = "", isRequestBusy = false) }
        regenerateQueue()
    }

    fun playTrackInContext(list: List<Track>, index: Int, label: String = "") {
        val ctx = appCtx ?: return
        if (index !in list.indices) return
        if (PhoneConnectManager.state.value.controlPcMode) PhoneConnectManager.setControlPcMode(false)
        val track = list[index]
        queue.getOrNull(queueIndex)?.takeIf { it.id != track.id }?.let { TasteGraph.recordManualTransition(it, track, weight = 1.15f) }
        PlaybackStatsStore.recordManualPick(track)
        contextSource = list
        contextLabel = label
        contextPlayedCount = index.coerceAtLeast(0)
        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        pendingVibeTrackId = -1L
        activeMood = null; isManualMood = false
        _state.update { it.copy(activeMoodLabel = "", isRequestBusy = false) }
        if (_state.value.orderMode == DjOrderMode.SEQUENTIAL) {
            val from = (index - 12).coerceAtLeast(0)
            val to = (index + 24).coerceAtMost(list.size)
            queue.clear()
            for (i in from until to) queue.add(list[i])
            queueIndex = index - from
        } else {
            queue.clear()
            queue.add(track)
            queueIndex = 0
        }
        ensureQueueAhead()
        preloadAround(ctx)
        startDirect(track)
    }

    fun playCollection(list: List<Track>, shuffle: Boolean = false, label: String = "") {
        if (list.isEmpty()) return
        if (!shuffle) {
            _state.update { it.copy(orderMode = DjOrderMode.SEQUENTIAL, smartDj = false) }
            saveMixer()
            playTrackInContext(list, 0, label)
            return
        }
        if (_state.value.orderMode == DjOrderMode.SEQUENTIAL) {
            _state.update { it.copy(orderMode = DjOrderMode.SHUFFLE, smartDj = false) }
            saveMixer()
        }
        val startIdx = kotlin.random.Random.nextInt(list.size)
        playTrackInContext(list, startIdx, label)
    }

    fun play(ctx: Context) {
        init(ctx); if (tracks.isEmpty()) { loadLibrary(ctx); return }
        if (!_state.value.isPlaying) togglePlay(ctx)
    }

    fun togglePlay(ctx: Context) {
        init(ctx)
        if (tracks.isEmpty()) { loadLibrary(ctx); return }
        if (queue.isEmpty()) ensureQueueAhead()
        val st = _state.value
        val cur = queue.getOrNull(queueIndex) ?: return
        if (!st.isPlaying && pendingVibeTrackId == cur.id) {
            dropVibeTrack(cur.id, underVoice = AiDjController.uiState.value.isSpeaking)
            return
        }
        val d = activeDeck() ?: return
        if (st.isPlaying) {
            pause()
        } else if (d.playbackState == Player.STATE_IDLE || d.playbackState == Player.STATE_ENDED || d.currentMediaItem == null) {
            startDirect(cur, fadeIn = true)
        } else {
            fadeActionJob?.cancel(); fadeActionJob = null
            cancelTail()
            procA.resetTransition(); procB.resetTransition()
            val spd = editorPlaybackSpeed; d.setPlaybackParameters(if (kotlin.math.abs(spd - 1f) < 0.01f) PlaybackParameters.DEFAULT else PlaybackParameters(spd, 1f))
            if (!requestAudioFocus()) return
            val fadeMs = _state.value.playPauseFadeMs
            val startM = when {
                fadeMs <= 20 -> 1f
                d.isPlaying -> pauseFadeMultiplier.coerceIn(0f, 1f)
                else -> 0f
            }
            pauseFadeMultiplier = startM
            setActiveLufsGain(lufsGain(cur)); setDeckVol(d, 1f)
            if (!d.isPlaying) d.play()
            if (karaokeActive) spareDeck()?.let { sp -> sp.seekTo(d.currentPosition.coerceAtLeast(0L)); if (!sp.isPlaying) sp.play() }
            syncQueueState(isPlaying = true, isMixing = false, posMs = d.currentPosition.coerceAtLeast(0L), status = AppStrings.current().statusOnAir)
            if (startM < 0.99f) launchFadeIn(startM)
        }
    }

    private fun launchFadeIn(startM: Float) {
        val fadeMs = _state.value.playPauseFadeMs
        if (fadeMs <= 20) {
            pauseFadeMultiplier = 1f; applyDeckVolumes(); return
        }
        val remMs = (fadeMs * (1f - startM).coerceIn(0.18f, 1f)).toLong().coerceAtLeast(48L)
        val steps = (remMs / 12L).toInt().coerceIn(4, 70)
        val stepDt = (remMs / steps).coerceAtLeast(10L)
        fadeActionJob = scope.launch {
            if (startM <= 0.01f) {
                var waited = 0L
                while (waited < 240L && activeDeck()?.playbackState == Player.STATE_BUFFERING) {
                    delay(15L); waited += 15L
                }
            }
            for (i in 1..steps) {
                delay(stepDt)
                val p = i.toFloat() / steps
                val curve = p * p * (1.45f - 0.45f * p)
                pauseFadeMultiplier = (startM + (1f - startM) * curve).coerceIn(0f, 1f)
                applyDeckVolumes()
            }
            pauseFadeMultiplier = 1f; applyDeckVolumes()
        }
    }

    fun pause(abandonFocus: Boolean = true, smooth: Boolean = true) {
        if (abandonFocus) { resumeOnFocusGain = false; focusResumeJob?.cancel(); focusResumeJob = null }
        val wasPlaying = _state.value.isPlaying
        cancelDjRequest()
        pendingVibeTrackId = -1L
        AiDjController.stopSpeaking()
        activeGuestTransitionId = -1L
        mixJob?.cancel(); mixJob = null; tempoReturnJob?.cancel(); tempoReturnJob = null
        cancelTail()
        fadeActionJob?.cancel(); fadeActionJob = null
        syncQueueState(isPlaying = false, isMixing = false, status = AppStrings.current().statusPaused)
        val d = activeDeck()
        val fadeMs = _state.value.playPauseFadeMs
        if (smooth && wasPlaying && d != null && fadeMs > 20) {
            val startM = pauseFadeMultiplier.coerceIn(0f, 1f)
            val effMs = (fadeMs * startM.coerceAtLeast(0.2f)).toLong().coerceAtLeast(48L)
            val steps = (effMs / 12L).toInt().coerceIn(4, 70)
            val stepDt = (effMs / steps).coerceAtLeast(10L)
            fadeActionJob = scope.launch {
                for (i in 1..steps) {
                    delay(stepDt)
                    val u = 1f - (i.toFloat() / steps)
                    pauseFadeMultiplier = (startM * u * u * (0.35f + 0.65f * u)).coerceIn(0f, 1f)
                    applyDeckVolumes()
                }
                pauseFadeMultiplier = 0f; applyDeckVolumes()
                val drainMs = if (NativeAudioEngine.loaded) NativeAudioEngine.getHwLatencyMs().coerceIn(30, 95).toLong() else 45L
                delay(drainMs)
                procA.resetTransition(); procB.resetTransition()
                d.pause(); if (karaokeActive) spareDeck()?.pause(); d.setPlaybackParameters(PlaybackParameters.DEFAULT); cancelTail()
                AudioSpectrumBus.clear()
                if (abandonFocus) abandonAudioFocus()
                pauseFadeMultiplier = 1f
                queue.getOrNull(queueIndex)?.let { setActiveLufsGain(lufsGain(it)); setDeckVol(activeDeck(), 1f) }
            }
        } else {
            pauseFadeMultiplier = 1f
            procA.resetTransition(); procB.resetTransition()
            d?.pause(); if (karaokeActive) spareDeck()?.pause(); d?.setPlaybackParameters(PlaybackParameters.DEFAULT); cancelTail()
            AudioSpectrumBus.clear()
            if (abandonFocus) abandonAudioFocus()
            queue.getOrNull(queueIndex)?.let { setActiveLufsGain(lufsGain(it)); setDeckVol(activeDeck(), 1f) }
        }
    }

    fun seekTo(ms: Long) {
        val st = _state.value
        if (st.isMixing) return
        val d = activeDeck() ?: return
        val clamped = ms.coerceIn(0L, st.durationMs.coerceAtLeast(1L))
        if (d.currentMediaItem == null) {
            pendingRestoreTrackId = st.current?.id ?: -1L
            pendingRestorePosMs = clamped
        } else {
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            d.seekTo(clamped)
            if (karaokeActive) spareDeck()?.seekTo(clamped)
        }
        val cur = st.current
        if (cur != null && st.mixLengthMode != MixLengthMode.FULL) {
            val midMs = AutoMixPlanner.resolveMidOutMs(cur, st.durationMs.takeIf { it > 0L } ?: cur.durationMs)
            if (midMs > 0L) {
                if (clamped >= midMs - 4000L) bypassedMidOutTrackId = cur.id
                else if (bypassedMidOutTrackId == cur.id && clamped < midMs - 8000L) bypassedMidOutTrackId = -1L
                val marker = computeMidMarkerMs(st, cur, st.next, st.durationMs.takeIf { it > 0L } ?: cur.durationMs)
                if (marker != st.activeMidOutMs) _state.update { it.copy(activeMidOutMs = marker) }
            }
        }
        publishPlaybackPos(clamped)
        savePlaybackCheckpoint(clamped)
        if (JamManager.isHostActive()) JamManager.onHostPlaybackChanged()
        onStateChanged?.invoke()
    }

    fun nextQuick() {
        if (queue.isEmpty()) return
        ensureQueueAhead()
        if (queueIndex + 1 in queue.indices) skipToIndex(queueIndex + 1)
    }

    fun previousQuick(forceTrack: Boolean = false) {
        val st = _state.value
        if (!forceTrack && st.prevRewinds && _playbackPosMs.value > 4000L && !st.isMixing) { seekTo(0L); return }
        if (queueIndex > 0) skipToIndex(queueIndex - 1) else seekTo(0L)
    }

    fun skipToIndex(targetIdx: Int, autoPlayIfPaused: Boolean = false, keepDj: Boolean = false) {
        val ctx = appCtx ?: return
        ensureDecksReady()
        if (targetIdx !in queue.indices) return
        fadeActionJob?.cancel(); fadeActionJob = null; pauseFadeMultiplier = 1f
        pendingVibeTrackId = -1L; preSpokenSourceTrackId = -1L
        if (!keepDj) AiDjController.stopSpeaking()
        val wasPlaying = _state.value.isPlaying
        val wasMixing = _state.value.isMixing
        val prevTrack = queue.getOrNull(queueIndex)
        val prevTrackId = prevTrack?.id
        val nextTrackId = queue.getOrNull(targetIdx)?.id
        val isQuickSkip = wasPlaying && !keepDj && targetIdx > queueIndex && prevTrack != null && prevTrackId != nextTrackId && _playbackPosMs.value in 1500L..15_000L
        val isMidSkip = !isQuickSkip && wasPlaying && !keepDj && targetIdx > queueIndex && prevTrack != null && prevTrackId != nextTrackId &&
            prevTrack.durationMs > 40_000L && _playbackPosMs.value in 15_001L..(prevTrack.durationMs * 0.45).toLong()
        if (isQuickSkip) {
            PlaybackStatsStore.recordQuickSkip(prevTrack!!)
        } else if (isMidSkip) {
            PlaybackStatsStore.recordMidSkip(prevTrack!!, _playbackPosMs.value)
        }
        if (AiDjStore.config.value.enabled && AiDjStore.config.value.effectiveDjKey.isNotBlank() && wasPlaying && !keepDj && _playbackPosMs.value >= 15_000L && prevTrackId != null && prevTrackId != nextTrackId) {
            val maxBeforeAuto = (nextDjTarget - 1).coerceAtLeast(0)
            if (tracksSinceLastDj < maxBeforeAuto) tracksSinceLastDj++
        }
        mixJob?.cancel(); mixJob = null; cancelTail()
        pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
        if (isFinalSleepTrack() && sleepFadeMultiplier < 0.999f) {
            sleepFadeMultiplier = 1f
            applyDeckVolumes()
        }
        val prevQueueIdx = queueIndex
        queueIndex = targetIdx
        if ((isQuickSkip || isMidSkip) && targetIdx == prevQueueIdx + 1 && _state.value.orderMode == DjOrderMode.SMART_SHUFFLE) {
            val keepUntil = (queueIndex + 1).coerceAtMost(queue.size)
            while (queue.size > keepUntil) queue.removeAt(queue.lastIndex)
        }
        ensureQueueAhead(); onAdvancedTrackForSleep(targetIdx - prevQueueIdx); preloadAround(ctx)
        var target = queue[queueIndex]
        if (target.isRemoteJam && target.uri.scheme != "file") {
            JamAudioCache.getCachedFile(ctx, target.id, target.fileName)?.let { f ->
                target = target.copy(uri = android.net.Uri.fromFile(f))
                queue[queueIndex] = target
            }
        }

        if (!wasPlaying && !autoPlayIfPaused) {
            deckA?.stop(); deckB?.stop(); procA.resetTransition(); procB.resetTransition()
            syncQueueState(isPlaying = false, isMixing = false, posMs = 0L, status = AppStrings.current().statusPaused)
            return
        }
        val fadeMs = _state.value.quickFadeMs
        val outD = activeDeck()
        if (fadeMs <= 20 || !wasPlaying || wasMixing || outD == null || outD.playbackState == Player.STATE_IDLE || (target.isRemoteJam && target.uri.scheme != "file")) { startDirect(target); return }
        ensureDeckDecoderMode(!activeIsA, target.id)
        val inD = spareDeck() ?: run { startDirect(target); return }
        if (!requestAudioFocus()) return
        val outBase = rawDeckVol(outD)
        val inBase = 1f
        activeIsA = !activeIsA
        setActiveLufsGain(lufsGain(target))
        procA.resetTransition(); procB.resetTransition()
        val cue = target.cueInMs.takeIf { it > 1000L && it < target.durationMs - 15000L } ?: 0L

        inD.stop(); inD.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, 0f)
        inD.setMediaItem(MediaItem.fromUri(target.uri), cue); inD.prepare()
        inD.play(); broadcastEq(ctx, inD.audioSessionId)
        syncQueueState(isPlaying = true, isMixing = false, posMs = cue, status = AppStrings.current().statusOnAir)

        mixJob = scope.launch {
            val steps = (fadeMs / 25).coerceIn(4, 24)
            val dt = (fadeMs / steps).toLong().coerceAtLeast(15L)
            for (i in 1..steps) {
                delay(dt); val p = i.toFloat() / steps
                setDeckVol(outD, (1f - p) * outBase)
                setDeckVol(inD, p * inBase)
            }
            outD.stop(); outD.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, inBase)
        }
    }

    private fun startDirect(t: Track, fadeIn: Boolean = false) {
        ensureDecksReady()
        if (t.isRemoteJam && t.uri.scheme != "file") {
            val ctxNow = appCtx ?: return
            val cached = JamAudioCache.getCachedFile(ctxNow, t.id, t.fileName)
            if (cached != null) {
                val localT = t.copy(uri = android.net.Uri.fromFile(cached))
                if (queue.getOrNull(queueIndex)?.id == t.id) queue[queueIndex] = localT
                startDirect(localT, fadeIn)
                return
            }
            mixJob?.cancel()
            mixJob = scope.launch {
                val res = withContext(Dispatchers.IO) { JamAudioCache.ensureDownloaded(ctxNow, t) }
                val f = res.getOrNull()
                if (f == null) {
                    val en = AppStrings.current().isEn
                    AppToast.show(res.exceptionOrNull()?.message ?: if (en) "Failed to load peer track" else "Не удалось загрузить трек участника", isError = true)
                    return@launch
                }
                val localT = t.copy(uri = android.net.Uri.fromFile(f))
                if (queue.getOrNull(queueIndex)?.id == t.id) {
                    queue[queueIndex] = localT
                    mixJob = null
                    startDirect(localT, fadeIn)
                }
            }
            return
        }
        if (!requestAudioFocus()) return
        if (PhoneConnectManager.state.value.controlPcMode) PhoneConnectManager.setControlPcMode(false)
        fadeActionJob?.cancel(); fadeActionJob = null
        mixJob?.cancel(); mixJob = null; tempoReturnJob?.cancel(); tempoReturnJob = null; tailJob?.cancel(); tailJob = null
        pendingVibeTrackId = -1L; preSpokenSourceTrackId = -1L
        cancelTail(); procA.resetTransition(); procB.resetTransition()
        if (karaokeActive) deactivateKaraoke(restoreOriginal = false)
        StemPlaybackController.onTrackChanged()
        sinkA?.setStemInstrumentalWindow(null, 0L); sinkB?.setStemInstrumentalWindow(null, 0L)
        ensureDeckDecoderMode(activeIsA, t.id)
        val d = activeDeck() ?: return
        val cue = if (t.id in zeroCueRetryTrackIds) {
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            0L
        } else if (t.id == pendingRestoreTrackId && pendingRestorePosMs > 0L) {
            val rp = pendingRestorePosMs
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            rp
        } else {
            t.cueInMs.takeIf { it > 1000L && it < t.durationMs - 15000L } ?: 0L
        }
        if (isFinalSleepTrack() && sleepFadeMultiplier < 0.999f) sleepFadeMultiplier = 1f
        val doFade = fadeIn && _state.value.playPauseFadeMs > 20
        pauseFadeMultiplier = if (doFade) 0f else 1f
        setActiveLufsGain(lufsGain(t)); val spd = editorPlaybackSpeed; d.setPlaybackParameters(if (abs(spd - 1f) < 0.01f) PlaybackParameters.DEFAULT else PlaybackParameters(spd, 1f)); setDeckVol(d, 1f)
        d.setMediaItem(MediaItem.fromUri(t.uri), cue); d.prepare()
        d.play(); appCtx?.let { broadcastEq(it, d.audioSessionId) }
        syncQueueState(isPlaying = true, isMixing = false, posMs = cue, status = AppStrings.current().statusOnAir)
        if (doFade) launchFadeIn(0f)
    }

    fun dropVibeTrack(trackId: Long, underVoice: Boolean) {
        if (pendingVibeTrackId != trackId) return
        pendingVibeTrackId = -1L
        val ctx = appCtx ?: return
        val cur = queue.getOrNull(queueIndex) ?: return
        if (cur.id != trackId) return
        val d = activeDeck() ?: return
        setActiveLufsGain(lufsGain(cur))
        val targetVol = 1f
        mixJob?.cancel(); mixJob = null
        cancelTail()

        if (!requestAudioFocus()) return
        if (underVoice) setDucked(true) else setDucked(false)
        if (d.currentMediaItem == null || d.playbackState == Player.STATE_IDLE) {
            val cue = cur.cueInMs.takeIf { it > 1000L && it < cur.durationMs - 15000L } ?: 0L
            d.setPlaybackParameters(PlaybackParameters.DEFAULT)
            d.setMediaItem(MediaItem.fromUri(cur.uri), cue); d.prepare()
        }
        setDeckVol(d, if (underVoice) 0f else targetVol)
        d.play()
        broadcastEq(ctx, d.audioSessionId)
        syncQueueState(
            isPlaying = true,
            isMixing = false,
            posMs = d.currentPosition.coerceAtLeast(0L),
            status = AppStrings.current().statusOnAir
        )

        if (underVoice) {
            mixJob?.cancel()
            mixJob = scope.launch {
                val steps = 20
                for (i in 1..steps) {
                    delay(30L)
                    setDeckVol(d, (i.toFloat() / steps) * targetVol)
                }
                setDeckVol(d, targetVol)
            }
        }
    }

    private fun performAutoVibeShift(ctx: Context, autoVibe: PreparedAutoVibe) {
        activeMood = autoVibe.plan; isManualMood = false
        val opener = autoVibe.openingTrack
        while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
        queue.add(opener)
        val targetIdx = queueIndex + 1

        AiDjController.stopSpeaking(startPendingTrack = false)
        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        ensureDeckDecoderMode(!activeIsA, opener.id)
        val outD = activeDeck(); val inD = spareDeck()
        val outBase = rawDeckVol(outD); val wasPlayingNow = _state.value.isPlaying
        pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
        queueIndex = targetIdx; onAdvancedTrackForSleep(); ensureQueueAhead(); preloadAround(ctx)
        activeIsA = !activeIsA; procA.resetTransition(); procB.resetTransition()

        val cue = opener.cueInMs.takeIf { it > 1000L && it < opener.durationMs - 15000L } ?: 0L
        setActiveLufsGain(lufsGain(opener))
        inD?.stop(); inD?.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, 0f)
        inD?.setMediaItem(MediaItem.fromUri(opener.uri), cue); inD?.prepare()
        inD?.playWhenReady = false

        pendingVibeTrackId = opener.id; tracksSinceLastDj = 0; rollNextDjTarget()
        _state.update { it.copy(activeMoodLabel = autoVibe.plan.label, nextDjTarget = nextDjTarget) }
        syncQueueState(isPlaying = false, isMixing = false, posMs = cue, status = autoVibe.plan.label)

        if (wasPlayingNow && outD != null) {
            mixJob = scope.launch {
                for (i in 1..24) { delay(35L); setDeckVol(outD, (1f - i / 24f) * outBase) }
                outD.stop(); outD.setPlaybackParameters(PlaybackParameters.DEFAULT)
            }
        } else outD?.stop()

        AiDjController.playReadyVibeShift(autoVibe.file, autoVibe.script, autoVibe.engine) { underVoice ->
            dropVibeTrack(opener.id, underVoice)
        }
    }

    private fun onTrackEndedNaturally() {
        if (JamManager.isGuestActive()) {
            pause(abandonFocus = false, smooth = false)
            return
        }
        if (isFinalSleepTrack()) {
            finishSleepTimer()
            return
        }
        if (queue.isEmpty()) return
        ensureQueueAhead()
        val targetIdx = queueIndex + 1
        if (targetIdx !in queue.indices) return
        val cur = queue.getOrNull(queueIndex)
        var target = queue[targetIdx]
        val aiCfg = AiDjStore.config.value
        val alreadySpoke = cur != null && cur.id == preSpokenSourceTrackId
        if (alreadySpoke) preSpokenSourceTrackId = -1L
        var keepDj = alreadySpoke
        if (!alreadySpoke && !JamManager.isAiDjSuppressed() && aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank()) {
            tracksSinceLastDj++
            if (tracksSinceLastDj >= nextDjTarget) {
                if (!isManualMood && cur != null) {
                    val auto = AiDjController.consumePreparedAutoVibe(cur.id)
                    if (auto != null) {
                        if (aiCfg.transitionStyle == DjTransitionStyle.CLEAN_BREAK) { appCtx?.let { performAutoVibeShift(it, auto); return } }
                        activeMood = auto.plan; isManualMood = false
                        while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
                        queue.add(auto.openingTrack); ensureQueueAhead(); appCtx?.let { preloadAround(it) }
                        target = auto.openingTrack; tracksSinceLastDj = 0; rollNextDjTarget(); keepDj = true
                        AiDjController.rememberActiveDirective(cur.id, auto.openingTrack.id, auto.directive)
                        _state.update { it.copy(activeMoodLabel = auto.plan.label, tracksSinceLastDj = 0, nextDjTarget = nextDjTarget) }
                        AiDjController.playOverMix(auto.file, auto.script, auto.engine)
                    }
                }
                if (!keepDj) {
                    tracksSinceLastDj = 0; rollNextDjTarget(); keepDj = true
                    val played = AiDjController.playPreparedForTransition(target.id) {
                        val curSt = _state.value
                        curSt.isPlaying && (curSt.current?.id == target.id || curSt.next?.id == target.id)
                    }
                    if (!played) AiDjController.speakLive(cur, target, isVibeShift = false)
                }
            }
        }
        skipToIndex(targetIdx, autoPlayIfPaused = true, keepDj = keepDj)
    }


    fun applyDjRequest(ctx: Context, rawPrompt: String) {
        val prompt = rawPrompt.trim(); if (prompt.isEmpty()) return
        init(ctx); ensureDecksReady()
        if (RadioStore.config.value.mode == RadioMode.ONLY) {
            DjRequestEngine.saveHistory(ctx, prompt); RadioEngine.clearCandidates()
            RadioEngine.ensurePrefetch(ctx, queue.getOrNull(queueIndex), tracks, prompt, playNow = true)
            _state.update { it.copy(activeMoodLabel = "Radio · " + prompt.take(20)) }; return
        }
        if (tracks.isEmpty()) return
        DjRequestEngine.saveHistory(ctx, prompt)
        requestJob?.cancel()
        _state.update { it.copy(isRequestBusy = true) }
        AiDjController.setLiveLoading(true)

        requestJob = scope.launch {
            try {
                val curSnap = queue.getOrNull(queueIndex); val allSnap = tracks
                val synth = AiDjController.resolveAndSynthesizeRequest(ctx, prompt, allSnap, curSnap)
                val recentArts = recentArtistChain()
                val discMode = _state.value.discoveryMode
                val firstTrack = DjRequestEngine.pickOpeningTrack(allSnap, synth.plan, curSnap?.id, emptySet(), recentArts, discMode) ?: allSnap.firstOrNull() ?: return@launch
                contextSource = null; contextLabel = ""
                activeMood = synth.plan; isManualMood = true
                _state.update { it.copy(activeMoodLabel = synth.plan.label, isRequestBusy = false) }

                val hadQueue = queue.isNotEmpty()
                val offset = if (!hadQueue) { queue.add(firstTrack); queueIndex = 0; 0 } else {
                    while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
                    queue.add(firstTrack); 1
                }
                ensureQueueAhead(); preloadAround(ctx)
                val targetIdx = (queueIndex + offset).coerceIn(0, queue.lastIndex)

                val speechFile = synth.speechFile
                if (speechFile != null && speechFile.exists()) {
                    mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
                    ensureDeckDecoderMode(!activeIsA, firstTrack.id)
                    val outD = activeDeck(); val inD = spareDeck()
                    val outBase = rawDeckVol(outD); val wasPlayingNow = _state.value.isPlaying
                    pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
                    queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx)
                    activeIsA = !activeIsA; procA.resetTransition(); procB.resetTransition()

                    val cue = firstTrack.cueInMs.takeIf { it > 1000L && it < firstTrack.durationMs - 15000L } ?: 0L
                    setActiveLufsGain(lufsGain(firstTrack))
                    inD?.stop(); inD?.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, 0f)
                    inD?.setMediaItem(MediaItem.fromUri(firstTrack.uri), cue); inD?.prepare()
                    inD?.playWhenReady = false

                    pendingVibeTrackId = firstTrack.id; tracksSinceLastDj = 0; rollNextDjTarget()
                    syncQueueState(isPlaying = false, isMixing = false, posMs = cue, status = synth.plan.label)
                    if (wasPlayingNow && outD != null) {
                        mixJob = scope.launch {
                            for (i in 1..18) { delay(25L); setDeckVol(outD, (1f - i / 18f) * outBase) }
                            outD.stop(); outD.setPlaybackParameters(PlaybackParameters.DEFAULT)
                        }
                    } else outD?.stop()

                    AiDjController.playReadyVibeShift(speechFile, synth.script, synth.engine) { underVoice ->
                        dropVibeTrack(firstTrack.id, underVoice)
                    }
                } else {
                    AiDjController.setLiveLoading(false)
                    val stNow = _state.value
                    if (hadQueue && stNow.isPlaying && !stNow.isMixing && queue.getOrNull(queueIndex) != null) mixNow(false)
                    else skipToIndex(targetIdx, autoPlayIfPaused = true)
                }
            } catch (e: CancellationException) {
                throw e
            } finally {
                _state.update { it.copy(isRequestBusy = false) }
                if (!AiDjController.uiState.value.isSpeaking) AiDjController.setLiveLoading(false)
            }
        }
    }

    fun summonDjNow() {
        val st = _state.value
        AiDjController.speakLive(st.current, null, isVibeShift = false, isTest = false)
    }

    fun mixNow(vibeShift: Boolean = false) {
        val ctx = appCtx ?: return
        ensureDecksReady()
        if (tracks.isEmpty() || queue.isEmpty()) return
        val st = _state.value
        if (st.isMixing && !vibeShift) return
        if (vibeShift) {
            requestJob?.cancel(); requestJob = null
            contextSource = null; contextLabel = ""
            if (activeMood != null) { activeMood = null; isManualMood = false; _state.update { it.copy(activeMoodLabel = "", isRequestBusy = false) } }
            mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
            val recentIds = HashSet<Long>().apply {
                queue.takeLast(35).forEach { add(it.id) }
                addAll(PlaybackStatsStore.getRecentCooldownIds(tracks, 0.60f, _state.value.discoveryMode))
            }
            val vibePool = mergedJamPool()
            val vibeT = TrackRepository.pickNext(queue.getOrNull(queueIndex), vibePool, recentIds, true, _state.value.discoveryMode, recentArtistChain()) ?: return
            while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
            queue.add(vibeT); ensureQueueAhead(); preloadAround(ctx)
        } else ensureQueueAhead()

        fadeActionJob?.cancel(); fadeActionJob = null; pauseFadeMultiplier = 1f
        val targetIdx = queueIndex + 1
        val cur = queue.getOrNull(queueIndex)
        var target = queue.getOrNull(targetIdx) ?: return

        val aiCfg = AiDjStore.config.value

        // Spotify-style Vibe Shift: fade out & silence current music, let DJ speak & cue in the new track
        if (vibeShift && !JamManager.isAiDjSuppressed() && aiCfg.enabled && aiCfg.speakOnVibe && aiCfg.effectiveDjKey.isNotBlank()) {
            ensureDeckDecoderMode(!activeIsA, target.id)
            val outD = activeDeck()
            val inD = spareDeck()
            val outBase = rawDeckVol(outD)
            val wasPlayingNow = st.isPlaying

            AiDjController.stopSpeaking(startPendingTrack = false)
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx)
            activeIsA = !activeIsA
            procA.resetTransition(); procB.resetTransition()

            val cue = target.cueInMs.takeIf { it > 1000L && it < target.durationMs - 15000L } ?: 0L
            setActiveLufsGain(lufsGain(target))
            inD?.stop()
            inD?.setPlaybackParameters(PlaybackParameters.DEFAULT)
            setDeckVol(inD, 0f)
            inD?.setMediaItem(MediaItem.fromUri(target.uri), cue); inD?.prepare()
            inD?.playWhenReady = false

            pendingVibeTrackId = target.id
            tracksSinceLastDj = 0; rollNextDjTarget()
            syncQueueState(isPlaying = false, isMixing = false, posMs = cue, status = AppStrings.current().statusVibeShift)

            if (wasPlayingNow && outD != null) {
                mixJob = scope.launch {
                    val steps = 20
                    for (i in 1..steps) {
                        delay(25L)
                        setDeckVol(outD, (1f - i.toFloat() / steps) * outBase)
                    }
                    outD.stop()
                    outD.setPlaybackParameters(PlaybackParameters.DEFAULT)
                }
            } else {
                outD?.stop()
            }

            AiDjController.speakVibeShift(cur, target) { underVoice ->
                dropVibeTrack(target.id, underVoice)
            }
            return
        }

        if (cur == null || !st.isPlaying || st.isMixing) {
            skipToIndex(targetIdx, autoPlayIfPaused = true)
            return
        }

        val alreadySpokeForCur = !vibeShift && cur.id == preSpokenSourceTrackId
        if (alreadySpokeForCur) preSpokenSourceTrackId = -1L
        // Periodic auto-DJ trigger every N tracks
        if (!vibeShift && !alreadySpokeForCur && !JamManager.isAiDjSuppressed() && aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank()) {
            tracksSinceLastDj++
            if (tracksSinceLastDj >= nextDjTarget) {
                var handledAuto = false
                if (!isManualMood) {
                    val auto = AiDjController.consumePreparedAutoVibe(cur.id)
                    if (auto != null) {
                        if (aiCfg.transitionStyle == DjTransitionStyle.CLEAN_BREAK) { performAutoVibeShift(ctx, auto); return }
                        activeMood = auto.plan; isManualMood = false
                        while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
                        queue.add(auto.openingTrack); ensureQueueAhead(); preloadAround(ctx)
                        target = auto.openingTrack; tracksSinceLastDj = 0; rollNextDjTarget(); handledAuto = true
                        AiDjController.rememberActiveDirective(cur.id, auto.openingTrack.id, auto.directive)
                        _state.update { it.copy(activeMoodLabel = auto.plan.label, tracksSinceLastDj = 0, nextDjTarget = nextDjTarget) }
                        AiDjController.playOverMix(auto.file, auto.script, auto.engine)
                    }
                }
                if (!handledAuto) {
                    tracksSinceLastDj = 0; rollNextDjTarget()
                    val played = AiDjController.playPreparedForTransition(target.id) {
                        val curSt = _state.value
                        curSt.isPlaying && (curSt.current?.id == target.id || curSt.next?.id == target.id)
                    }
                    if (!played) AiDjController.speakLive(cur, target, isVibeShift = false)
                }
            }
            _state.update { it.copy(tracksSinceLastDj = tracksSinceLastDj, nextDjTarget = nextDjTarget) }
        }

        ensureDeckDecoderMode(!activeIsA, target.id)
        val outD = activeDeck() ?: return; val inD = spareDeck() ?: return
        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        _mixProgress.value = 0f
        _state.update { it.copy(isMixing = true, mixProgress = 0f, next = target, queue = queue.toList(), status = if (vibeShift) AppStrings.current().statusVibeShift else AppStrings.current().statusMixing) }

        mixJob = scope.launch {
            val thisJob = coroutineContext[Job]
            var completed = false
            var hostTransitionNotified = false
            try {
            if (target.isRemoteJam && target.uri.scheme != "file") {
                val res = withContext(Dispatchers.IO) { JamAudioCache.ensureDownloaded(ctx, target) }
                val f = res.getOrNull()
                if (f == null) {
                    _mixProgress.value = 0f
                    _state.update { it.copy(isMixing = false, mixProgress = 0f, status = AppStrings.current().statusOnAir) }
                    val en = AppStrings.current().isEn
                    AppToast.show(res.exceptionOrNull()?.message ?: if (en) "Failed to load peer track" else "Не удалось загрузить трек участника", isError = true)
                    return@launch
                }
                target = target.copy(uri = android.net.Uri.fromFile(f))
                if (targetIdx in queue.indices && queue[targetIdx].id == target.id) {
                    queue[targetIdx] = target
                }
            }
            if (karaokeActive) {
                karaokeActive = false; karaokeTrackId = -1L; karaokeOrigUri = null
                StemPlaybackController.onTrackChanged()
            }
            val outP = activeProc(); val inP = spareProc()
            outP.resetTransition(); inP.resetTransition()
            val outSink = if (activeIsA) sinkA else sinkB
            val inSink = if (activeIsA) sinkB else sinkA
            inSink?.setStemInstrumentalWindow(null, 0L)
            setActiveLufsGain(lufsGain(cur)); setSpareLufsGain(lufsGain(target))
            val useBass = _state.value.bassSwap
            val useVocalDuck = _state.value.vocalDuckMix
            val useAutoMix = _state.value.autoMix && _state.value.orderMode == DjOrderMode.SMART_SHUFFLE
            val outDur = outD.duration.takeIf { it > 0L } ?: cur.durationMs
            val outPosNow = outD.currentPosition.coerceAtLeast(0L)
            val remMs = (outDur - outPosNow).coerceAtLeast(1800L)
            val djStemWin = StemPlaybackController.consumeDjWindow(cur.id, outPosNow)
            val hasStemMix = djStemWin != null
            if (djStemWin != null && outSink != null) {
                outSink.setStemInstrumentalWindow(djStemWin.pcmStereo16, djStemWin.startMs, djStemWin.sampleRate)
                outSink.setStemBlend(0f)
            } else {
                outSink?.setStemInstrumentalWindow(null, 0L)
            }

            if (useAutoMix) {
                val directive = if (!vibeShift) AiDjController.consumeMixDirective(cur.id, target.id) else null
                val (_, plannedMidCut) = computeExitForTrack(_state.value, cur, target, outDur)
                val isMidNow = !vibeShift && (plannedMidCut || (_state.value.mixLengthMode != MixLengthMode.FULL && outPosNow < (outDur * 0.74).toLong()))
                val plan = AutoMixPlanner.plan(cur, target, _state.value.tempoMatch, directive, isMidNow, _state.value.mixFxProfile)
                AutoMixPlanner.recordUsedStyle(plan.style)
                _state.update { it.copy(activeMixStyleLabel = if (hasStemMix) "${plan.styleLabel} · STEM" else plan.styleLabel) }
                val baseCue = AutoMixPlanner.resolveStartCueMs(target, plan.entryPoint, _state.value.mixLengthMode != MixLengthMode.FULL, plan.isShortBreak)
                inD.stop(); inD.setPlaybackParameters(PlaybackParameters(plan.matchSpeed))
                inD.setMediaItem(MediaItem.fromUri(target.uri), baseCue); inD.playWhenReady = false; setDeckVol(inD, 0f); inD.prepare()
                var waitMs = 0L
                while (waitMs < 500L && inD.playbackState != Player.STATE_READY) { delay(20L); waitMs += 20L }
                if (!plan.isShortBreak) {
                    val bw = AutoMixPlanner.waitForBeatPhaseMs(cur, target, outD.currentPosition.coerceAtLeast(0L) + 45L, baseCue)
                    if (bw > 0L) delay(bw)
                }
                val remNow = ((outD.duration.takeIf { it > 0L } ?: cur.durationMs) - outD.currentPosition.coerceAtLeast(0L)).coerceAtLeast(1800L)
                val fadeMs = plan.fadeMs.coerceAtMost((remNow - 180L).coerceAtLeast(1400L))
                val (ov0, iv0) = AutoMixPlanner.applyAt(0f, plan, useBass, outP, inP, useVocalDuck && !hasStemMix)
                setDeckVol(outD, ov0); setDeckVol(inD, iv0)
                var brakeTriggered = false
                if (plan.useVinylBrake && plan.brakeStartP <= 0.03f && plan.brakeDurationMs > 0) {
                    outP.triggerBrake(plan.brakeDurationMs)
                    brakeTriggered = true
                }
                var inStarted = false
                if (!plan.isShortBreak) { inD.play(); broadcastEq(ctx, inD.audioSessionId); inStarted = true }
                if (JamManager.isHostActive()) {
                    hostTransitionNotified = true
                    JamManager.onHostTransitionStarted(cur, target, plan, isAutoMix = true, fadeMs = fadeMs, useBassSwap = useBass, useVocalDuck = useVocalDuck, nextStartCueMs = baseCue, matchSpeed = plan.matchSpeed)
                }
                val steps = (fadeMs / 25L).coerceAtLeast(24L); val stepDt = (fadeMs / steps).coerceAtLeast(20L)
                for (i in 1..steps) {
                    delay(stepDt); val p = i.toFloat() / steps
                    if (plan.useVinylBrake && !brakeTriggered && p >= plan.brakeStartP && plan.brakeDurationMs > 0) {
                        outP.triggerBrake(plan.brakeDurationMs); brakeTriggered = true
                    }
                    if (!inStarted && p >= plan.inStartP) { inD.play(); broadcastEq(ctx, inD.audioSessionId); inStarted = true }
                    if (hasStemMix) {
                        val sr = (p / 0.28f).coerceIn(0f, 1f)
                        outSink?.setStemBlend(sr * sr * (3f - 2f * sr))
                    }
                    val (ov, iv) = AutoMixPlanner.applyAt(p, plan, useBass, outP, inP, useVocalDuck && !hasStemMix)
                    setDeckVol(outD, ov); setDeckVol(inD, iv); _mixProgress.value = p
                }
                if (!inStarted) { inD.play(); broadcastEq(ctx, inD.audioSessionId) }
                inP.resetTransition(); setDeckVol(inD, 1f)
                activeIsA = !activeIsA; queueIndex = targetIdx; onAdvancedTrackForSleep(); ensureQueueAhead(); preloadAround(ctx)
                completed = true
                if (hostTransitionNotified && JamManager.isHostActive()) { hostTransitionNotified = false; JamManager.onHostTransitionEnded() }
                syncQueueState(isPlaying = true, isMixing = false, posMs = inD.currentPosition, status = AppStrings.current().statusOnAir)

                if (plan.useEchoOut && plan.tailMs > 150L) {
                    outP.batch { dryGain = 0f; echoSend = 0f }
                    setDeckVol(outD, 0.85f)
                    val startWet = outP.echoWet
                    val tailMs = plan.tailMs
                    tailJob = scope.launch {
                        val tSteps = (tailMs / 35L).coerceAtLeast(10L)
                        for (k in 1..tSteps) {
                            delay(35L)
                            val frac = k.toFloat() / tSteps
                            outP.echoWet = startWet * (1f - frac * frac)
                        }
                        outD.stop(); outP.resetTransition(); outSink?.setStemInstrumentalWindow(null, 0L); setDeckVol(outD, 0f)
                    }
                } else {
                    outD.stop(); outP.resetTransition(); outSink?.setStemInstrumentalWindow(null, 0L); setDeckVol(outD, 0f)
                }

                if (abs(plan.matchSpeed - 1f) > 0.004f) {
                    launchTempoReturn(inD, plan.matchSpeed, 40, 80L)
                }
            } else {
                val outBase = 1f; val inBase = 1f
                val fadeMs = (_state.value.crossfadeSec * 1000f).toLong().coerceAtLeast(3000L).coerceAtMost((remMs - 250L).coerceAtLeast(1800L))
                inD.stop(); inP.bassGain = if (useBass) 0f else 1f; setDeckVol(inD, 0f)
                val matchSp = if (_state.value.tempoMatch && cur.bpm > 0f && target.bpm > 0f && (cur.bpm / target.bpm) in 0.94f..1.06f) (cur.bpm / target.bpm) else 1f
                inD.setPlaybackParameters(PlaybackParameters(matchSp))
                val cfCue = target.cueInMs.takeIf { it > 1000L && it < target.durationMs - 15000L } ?: 0L
                inD.setMediaItem(MediaItem.fromUri(target.uri), cfCue); inD.prepare()
                inD.play(); broadcastEq(ctx, inD.audioSessionId)
                if (JamManager.isHostActive()) {
                    hostTransitionNotified = true
                    JamManager.onHostTransitionStarted(cur, target, null, isAutoMix = false, fadeMs = fadeMs, useBassSwap = useBass, useVocalDuck = false, nextStartCueMs = cfCue, matchSpeed = matchSp)
                }
                _state.update { it.copy(isMixing = true, mixProgress = 0f, next = target, queue = queue.toList(), status = if (vibeShift) AppStrings.current().statusVibeShift else AppStrings.current().statusMixing) }

                val steps = (fadeMs / 50L).coerceAtLeast(20L)
                for (i in 1..steps) {
                    delay(50L); val p = i.toFloat() / steps
                    setDeckVol(outD, cos(p * PI / 2.0).toFloat() * outBase)
                    setDeckVol(inD, sin(p * PI / 2.0).toFloat() * inBase)
                    if (useBass) {
                        outP.bassGain = (1f - ((p - 0.30f) / 0.25f)).coerceIn(0f, 1f)
                        inP.bassGain = ((p - 0.45f) / 0.25f).coerceIn(0f, 1f)
                    }
                    _mixProgress.value = p
                }
                outD.stop(); outP.resetTransition(); inP.resetTransition(); setDeckVol(inD, inBase)
                activeIsA = !activeIsA; queueIndex = targetIdx; onAdvancedTrackForSleep(); ensureQueueAhead(); preloadAround(ctx)
                completed = true
                if (hostTransitionNotified && JamManager.isHostActive()) { hostTransitionNotified = false; JamManager.onHostTransitionEnded() }
                syncQueueState(isPlaying = true, isMixing = false, posMs = inD.currentPosition, status = AppStrings.current().statusOnAir)

                if (abs(matchSp - 1f) > 0.005f) {
                    launchTempoReturn(inD, matchSp, 20, 200L)
                }
            }
            } finally {
                if (hostTransitionNotified && JamManager.isHostActive()) JamManager.onHostTransitionEnded()
                if (!completed && mixJob === thisJob) {
                    _mixProgress.value = 0f
                    procA.resetTransition(); procB.resetTransition()
                    inD.stop(); inD.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, 0f)
                    if (_state.value.isMixing) {
                        _state.update {
                            it.copy(
                                isMixing = false,
                                mixProgress = 0f,
                                activeMixStyleLabel = "",
                                status = if (it.isPlaying) AppStrings.current().statusOnAir else AppStrings.current().statusPaused
                            )
                        }
                    }
                }
            }
        }
    }



    private fun startTicker() {
        tickerJob = scope.launch {
            while (isActive) {
                delay(if (_sleepTimer.value.isFadingOut) 60L else 200L)
                val st = _state.value
                val slp = _sleepTimer.value
                if (slp.mode == SleepTimerMode.COUNTDOWN || slp.mode == SleepTimerMode.AT_TIME) {
                    val rem = sleepEndRealtimeMs - SystemClock.elapsedRealtime()
                    if (rem <= 0L) {
                        finishSleepTimer()
                        continue
                    } else if (rem <= 10_000L) {
                        val t = (rem.toFloat() / 10_000f).coerceIn(0f, 1f)
                        sleepFadeMultiplier = t * t
                        applyDeckVolumes()
                        if (!slp.isFadingOut || abs(slp.remainingMs - rem) >= 180L) {
                            _sleepTimer.value = SleepTimerState(slp.mode, rem, sleepTargetClockMs, 0, true)
                        }
                    } else {
                        if (sleepFadeMultiplier < 0.999f) {
                            sleepFadeMultiplier = 1f
                            applyDeckVolumes()
                        }
                        if (slp.isFadingOut || (slp.remainingMs / 1000L) != (rem / 1000L)) {
                            _sleepTimer.value = SleepTimerState(slp.mode, rem, sleepTargetClockMs, 0, false)
                        }
                    }
                }
                if (!modeListenerActive) {
                    val callNow = isCallActive()
                    if (callNow) {
                        lastCallActive = true
                        if (st.isPlaying || AiDjController.uiState.value.isSpeaking) {
                            resumeOnFocusGain = true
                            pause(abandonFocus = false, smooth = false)
                            continue
                        }
                    } else if (lastCallActive) {
                        lastCallActive = false
                        if (resumeOnFocusGain && !st.isPlaying) scheduleFocusResume(750L)
                    }
                }
                if (st.isPlaying) {
                    val d = activeDeck() ?: continue
                    val pos = d.currentPosition.coerceAtLeast(0L)
                    val dur = d.duration.takeIf { it > 0L } ?: (st.current?.durationMs ?: 0L)
                    publishPlaybackPos(pos)
                    if (System.currentTimeMillis() - lastCheckpointAtMs > 5000L) savePlaybackCheckpoint(pos)
                    LastFmStore.onPlaybackTick(st.current, pos, dur)
                    PlaybackStatsStore.onPlaybackTick(st.current, pos, dur)
                    if (dur != st.durationMs) _state.update { it.copy(durationMs = dur) }
                    if (karaokeActive && !st.isMixing) {
                        spareDeck()?.let { sp ->
                            if (sp.playbackState == Player.STATE_READY) {
                                if (!sp.isPlaying) sp.play()
                                if (abs(sp.currentPosition - pos) > 45L) sp.seekTo(pos)
                            }
                        }
                    } else if (!st.isMixing && dur > 25_000L) {
                        val curT = st.current; val nextT = st.next
                        if (curT != null && nextT != null && !curT.isRemoteJam) {
                            val exitRef = if (st.activeMidOutMs in 15_000L..dur) st.activeMidOutMs else dur
                            val remExit = exitRef - pos
                            if (remExit in 12_000L..38_000L) {
                                appCtx?.let { c -> StemPlaybackController.prewarmDjOutro(c, curT, exitRef, st.crossfadeSec) }
                            }
                        }
                    }

                    val curSlp = _sleepTimer.value
                    val finalSleepTrack = isFinalSleepTrack(curSlp.mode)
                    if (finalSleepTrack && dur > 5000L) {
                        val remTrack = (dur - pos).coerceAtLeast(0L)
                        if (remTrack <= 250L && pos > 3000L) {
                            finishSleepTimer()
                            continue
                        } else if (remTrack <= 10_000L && dur > 15_000L) {
                            val t = (remTrack.toFloat() / 10_000f).coerceIn(0f, 1f)
                            sleepFadeMultiplier = t * t
                            applyDeckVolumes()
                            if (!curSlp.isFadingOut || abs(curSlp.remainingMs - remTrack) >= 180L) {
                                _sleepTimer.value = SleepTimerState(curSlp.mode, remTrack, 0L, 1, true)
                            }
                        } else {
                            if (sleepFadeMultiplier < 0.999f) {
                                sleepFadeMultiplier = 1f
                                applyDeckVolumes()
                            }
                            if (curSlp.isFadingOut || (curSlp.remainingMs / 1000L) != (remTrack / 1000L)) {
                                _sleepTimer.value = SleepTimerState(curSlp.mode, remTrack, 0L, 1, false)
                            }
                        }
                    } else if (curSlp.mode == SleepTimerMode.END_OF_PLAYLIST || curSlp.mode == SleepTimerMode.END_OF_QUEUE) {
                        if (sleepFadeMultiplier < 0.999f) {
                            sleepFadeMultiplier = 1f
                            applyDeckVolumes()
                        }
                        val estRem = estimateTracksRemainingMs(sleepTracksAfterCurrent, pos, dur)
                        val tLeft = sleepTracksAfterCurrent + 1
                        if (curSlp.tracksLeft != tLeft || (curSlp.remainingMs / 1000L) != (estRem / 1000L)) {
                            _sleepTimer.value = SleepTimerState(curSlp.mode, estRem, 0L, tLeft, false)
                        }
                    }

                    val blockForSleep = finalSleepTrack || _sleepTimer.value.isFadingOut
                    val curTrack = st.current
                    val nextTrack = st.next
                    val smartAuto = st.autoMix && st.orderMode == DjOrderMode.SMART_SHUFFLE
                    val (exitPointMs, isMidCut) = if (smartAuto) computeExitForTrack(st, curTrack, nextTrack, dur)
                        else (curTrack?.cueOutMs?.takeIf { it > 15000L && it < dur } ?: dur) to false
                    val expectedMarker = if (smartAuto && isMidCut && st.repeatMode != DjRepeatMode.ONE) exitPointMs else 0L
                    if (expectedMarker != st.activeMidOutMs) _state.update { it.copy(activeMidOutMs = expectedMarker) }

                    val directive = if (curTrack != null && nextTrack != null) AiDjController.peekMixDirective(curTrack.id, nextTrack.id) else null
                    val trigger = if (smartAuto && curTrack != null && nextTrack != null) {
                        AutoMixPlanner.computeTriggerPosMs(curTrack, nextTrack, exitPointMs, isMidCut, directive, st.mixFxProfile)
                    } else {
                        (exitPointMs - (st.crossfadeSec * 1000L).toLong()).coerceAtLeast(5000L)
                    }

                    val aiCfg = AiDjStore.config.value
                    val jamNoAi = JamManager.isAiDjSuppressed()
                    val dueForDj = !blockForSleep && !jamNoAi && aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank() && !st.isMixing && st.repeatMode != DjRepeatMode.ONE && dur > 15000L && curTrack != null && tracksSinceLastDj + 1 >= nextDjTarget
                    if (!dueForDj && !blockForSleep && !jamNoAi && smartAuto && aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank() && !st.isMixing && st.repeatMode != DjRepeatMode.ONE && dur > 20_000L && curTrack != null && nextTrack != null) {
                        val earliestExit = if (st.mixLengthMode != MixLengthMode.FULL && bypassedMidOutTrackId != curTrack.id) {
                            AutoMixPlanner.resolveMidOutMs(curTrack, dur).takeIf { it > 0L } ?: exitPointMs
                        } else exitPointMs
                        if (pos >= (earliestExit - 28_000L).coerceAtLeast(8_000L)) {
                            AiDjController.prepareMixDirectiveOnly(curTrack, nextTrack, st.mixLengthMode)
                        }
                    }
                    if (dueForDj && curTrack!!.id != preSpokenSourceTrackId) {
                        val wantAutoVibe = !isManualMood && contextLabel.isEmpty() && tracks.size >= 8
                        val prepAnchor = if (st.mixLengthMode != MixLengthMode.FULL && bypassedMidOutTrackId != curTrack.id) {
                            minOf(trigger, AutoMixPlanner.resolveMidOutMs(curTrack, dur).takeIf { it > 0L } ?: trigger)
                        } else trigger
                        if (pos >= (prepAnchor - 35_000L).coerceAtLeast(2_000L)) {
                            if (wantAutoVibe) AiDjController.prepareAutoVibeShift(curTrack, tracks, activeMood?.label.orEmpty(), st.mixLengthMode, isMidCut)
                            else AiDjController.prepareForUpcoming(curTrack, nextTrack, st.mixLengthMode, isMidCut)
                        }
                        if (aiCfg.transitionStyle == DjTransitionStyle.OVER_MIX) {
                            val readyAuto = if (wantAutoVibe) AiDjController.peekPreparedAutoVibe(curTrack.id) else null
                            val readyNextDur = if (readyAuto == null && nextTrack != null) AiDjController.peekPreparedDurationMs(nextTrack.id) else null
                            val speechDur = readyAuto?.durationMs ?: readyNextDur ?: 0L
                            if (speechDur > 0L) {
                                val effTrigger = if (readyAuto != null) {
                                    if (smartAuto) AutoMixPlanner.computeTriggerPosMs(curTrack, readyAuto.openingTrack, exitPointMs, isMidCut, readyAuto.directive, st.mixFxProfile)
                                    else (exitPointMs - (st.crossfadeSec * 1000L).toLong()).coerceAtLeast(5000L)
                                } else trigger
                                val overlapMs = minOf(1800L, (speechDur * 0.30f).toLong())
                                val preSpeakMs = (speechDur - overlapMs).coerceIn(1200L, 16_000L)
                                val speechStartPos = (effTrigger - preSpeakMs).coerceAtLeast(4000L)
                                if (pos >= speechStartPos) {
                                    if (readyAuto != null) {
                                        val auto = AiDjController.consumePreparedAutoVibe(curTrack.id)
                                        if (auto != null) {
                                            AiDjController.rememberActiveDirective(curTrack.id, auto.openingTrack.id, auto.directive)
                                            preSpokenSourceTrackId = curTrack.id
                                            tracksSinceLastDj = 0; rollNextDjTarget()
                                            activeMood = auto.plan; isManualMood = false
                                            while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
                                            queue.add(auto.openingTrack); ensureQueueAhead(); appCtx?.let { preloadAround(it) }
                                            _state.update { it.copy(activeMoodLabel = auto.plan.label, queue = queue.toList(), next = queue.getOrNull(queueIndex + 1), tracksSinceLastDj = 0, nextDjTarget = nextDjTarget) }
                                            AiDjController.playOverMix(auto.file, auto.script, auto.engine)
                                            continue
                                        }
                                    } else if (st.next != null) {
                                        val nxt = st.next
                                        val played = AiDjController.playPreparedForTransition(nxt.id) {
                                            val curSt = _state.value
                                            curSt.isPlaying && (curSt.current?.id == curTrack.id || curSt.current?.id == nxt.id)
                                        }
                                        if (played) {
                                            preSpokenSourceTrackId = curTrack.id
                                            tracksSinceLastDj = 0; rollNextDjTarget()
                                            _state.update { it.copy(tracksSinceLastDj = 0, nextDjTarget = nextDjTarget) }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (!blockForSleep && !JamManager.isGuestActive() && !st.isMixing && st.repeatMode != DjRepeatMode.ONE && dur > 15000L && pos >= trigger) mixNow(false)
                }
            }
        }
    }

    private fun launchTempoReturn(deck: ExoPlayer, startSpeed: Float, steps: Int, stepMs: Long) {
        tempoReturnJob?.cancel()
        tempoReturnJob = scope.launch {
            for (k in 1..steps) {
                delay(stepMs)
                if (activeDeck() !== deck || _state.value.isMixing || abs(editorPlaybackSpeed - 1f) >= 0.01f) return@launch
                val sp = startSpeed + (1f - startSpeed) * (k.toFloat() / steps)
                deck.setPlaybackParameters(if (k == steps) PlaybackParameters.DEFAULT else PlaybackParameters(sp))
            }
        }
    }

    fun release() {
        savePlaybackCheckpoint()
        EqStore.flushNow()
        PlaybackStatsStore.flushNow()
        TasteGraph.flushNow()
        JamManager.stopSession(silent = true, fromRelease = true)
        PhoneConnectManager.stopLibraryServer(fromServiceStop = true)
        pendingVibeTrackId = -1L
        AudioSpectrumBus.clear()
        abandonAudioFocus()
        resumeOnFocusGain = false; consecutiveErrors = 0
        fadeActionJob?.cancel(); fadeActionJob = null; focusResumeJob?.cancel(); focusResumeJob = null; preSpokenSourceTrackId = -1L
        activeIsA = true; rawVolA = 1f; rawVolB = 1f; duckMultiplier = 1f; focusDuckMultiplier = 1f; pauseFadeMultiplier = 1f; sleepFadeMultiplier = 1f; sleepEndRealtimeMs = 0L; sleepTargetClockMs = 0L; sleepTracksAfterCurrent = 0; _sleepTimer.value = SleepTimerState()
        ResonaAudioEngine.releaseOutput(); sinkA = null; sinkB = null; nativeSessionA = 0; nativeSessionB = 0
        TrackAnalyzer.stopBatch(userInitiated = false)
        AiDjController.release()
        mediaRescanJob?.cancel(); mediaRescanJob = null
        mediaObserver?.let { obs ->
            appCtx?.let { ctx -> runCatching { ctx.contentResolver.unregisterContentObserver(obs) } }
        }
        mediaObserver = null; mediaObserverRegistered = false
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            (modeChangedListener as? AudioManager.OnModeChangedListener)?.let { l ->
                runCatching { audioManager?.removeOnModeChangedListener(l) }
            }
        }
        modeChangedListener = null; modeListenerRegistered = false; modeListenerActive = false
        queueFillJob?.cancel(); queueFillJob = null; requestJob?.cancel(); duckJob?.cancel(); mixJob?.cancel(); mixJob = null; tempoReturnJob?.cancel(); tempoReturnJob = null; tailJob?.cancel(); tailJob = null; tickerJob?.cancel(); tickerJob = null
        appCtx?.let { ctx ->
            openSessions.forEach { sid ->
                ctx.sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid); putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                })
            }; openSessions.clear()
        }
        deckA?.release(); deckB?.release(); deckA = null; deckB = null
        _state.update { it.copy(isPlaying = false, isMixing = false) }
    }

    fun receiveHandoff(fileName: String?, matchKey: String?, posMs: Long, shouldPlay: Boolean) {
        scope.launch {
            val ctx = appCtx ?: return@launch
            init(ctx)
            val match = tracks.firstOrNull { !fileName.isNullOrBlank() && it.fileName.equals(fileName, ignoreCase = true) }
                ?: tracks.firstOrNull { !matchKey.isNullOrBlank() && "${it.artist.trim().lowercase()}::${it.title.trim().lowercase()}" == matchKey }
                ?: return@launch
            val safePos = posMs.coerceIn(0L, (match.durationMs - 1500L).coerceAtLeast(0L))
            pendingRestoreTrackId = match.id
            pendingRestorePosMs = safePos
            if (queue.isEmpty()) {
                queue.add(match); queueIndex = 0; ensureQueueAhead()
            } else {
                val targetIdx = queueIndex + 1
                while (queue.size > targetIdx) queue.removeAt(queue.lastIndex)
                queue.add(match); queueIndex = targetIdx; ensureQueueAhead()
            }
            preloadAround(ctx)
            if (shouldPlay) startDirect(match)
            else {
                deckA?.stop(); deckB?.stop()
                syncQueueState(isPlaying = false, isMixing = false, posMs = safePos, status = AppStrings.current().statusPaused)
            }
        }
    }

    private fun maybeScheduleRadioPrefetch() {
        val ctx = appCtx ?: return
        val rCfg = RadioStore.config.value
        if (rCfg.mode == RadioMode.OFF) return
        val cur = queue.getOrNull(queueIndex)
        if (cur != null && cur.id != lastRadioCountedId) {
            lastRadioCountedId = cur.id
            if (cur.isRadio) localsSinceRadio = 0 else localsSinceRadio++
        }
        val ahead = if (queueIndex + 1 < queue.size) queue.subList(queueIndex + 1, queue.size) else emptyList()
        val readyAhead = ahead.count { it.isRadio }
        val need = if (rCfg.mode == RadioMode.ONLY) readyAhead < 2 else readyAhead < 1
        if (need) RadioEngine.ensurePrefetch(ctx, cur ?: tracks.randomOrNull(), tracks, activeMoodPrompt(), playNow = false)
    }

    fun onRadioModeChanged(mode: RadioMode) {
        scope.launch {
            when (mode) {
                RadioMode.OFF -> {
                    var i = queue.lastIndex
                    while (i > queueIndex) { if (queue[i].isRadio) queue.removeAt(i); i-- }
                    ensureQueueAhead()
                    _state.update { it.copy(queue = queue.toList(), next = queue.getOrNull(queueIndex + 1)) }
                }
                RadioMode.MIX -> { localsSinceRadio = RadioStore.config.value.mixEveryN; maybeScheduleRadioPrefetch() }
                RadioMode.ONLY -> { localsSinceRadio = 99; RadioEngine.clearCandidates(); maybeScheduleRadioPrefetch() }
            }
        }
    }

    fun injectRadioTrack(track: Track, playNow: Boolean = false) {
        scope.launch {
            val ctx = appCtx ?: return@launch
            val rCfg = RadioStore.config.value
            if ((rCfg.mode == RadioMode.OFF && !playNow) || queue.any { it.id == track.id }) return@launch
            if (queue.isEmpty()) {
                queue.add(track); queueIndex = 0; preloadAround(ctx)
                if (playNow) startDirect(track) else syncQueueState(_state.value.isPlaying, _state.value.isMixing)
                return@launch
            }
            val insertIdx = when {
                playNow -> (queueIndex + 1).coerceAtMost(queue.size)
                rCfg.mode == RadioMode.ONLY -> { var idx = queueIndex + 1; while (idx < queue.size && queue[idx].isRadio) idx++; idx.coerceAtMost(queue.size) }
                else -> (queueIndex + 1 + (rCfg.mixEveryN - localsSinceRadio).coerceAtLeast(0)).coerceAtMost(queue.size)
            }
            queue.add(insertIdx, track)
            if (rCfg.mode == RadioMode.ONLY) {
                var i = queue.lastIndex; var kept = 0
                while (i > queueIndex) { if (!queue[i].isRadio) { if (kept < 2) kept++ else queue.removeAt(i) }; i-- }
            }
            preloadAround(ctx)
            _state.update { it.copy(queue = queue.toList(), next = queue.getOrNull(queueIndex + 1)) }
            if (playNow) {
                if (_state.value.isPlaying && !_state.value.isMixing) mixNow(false) else skipToIndex(insertIdx, autoPlayIfPaused = true)
            } else if (rCfg.mode == RadioMode.ONLY) maybeScheduleRadioPrefetch()
        }
    }

    fun updateTrackMetadata(ctx: Context, updated: Track, coverChanged: Boolean = false) {
        scope.launch {
            if (coverChanged) ArtworkLoader.invalidate(updated.id)
            tracks = tracks.map { if (it.id == updated.id) updated else it }
            contextSource = contextSource?.map { if (it.id == updated.id) updated else it }
            for (i in queue.indices) {
                if (queue[i].id == updated.id) queue[i] = updated
            }
            val cur = queue.getOrNull(queueIndex)
            _state.update {
                it.copy(
                    allTracks = tracks,
                    libraryRev = it.libraryRev + 1,
                    queue = queue.toList(),
                    current = cur ?: it.current,
                    next = queue.getOrNull(queueIndex + 1)
                )
            }
            if (coverChanged) TrackMetaStore.bumpArtworkRevision()
            onStateChanged?.invoke()
        }
    }

    fun reanalyzeTrackNow(ctx: Context, track: Track, onDone: (Track?) -> Unit) {
        scope.launch {
            val meta = withContext(Dispatchers.IO) { TrackAnalyzer.analyzeSingle(ctx, track) }
            if (meta != null) {
                val k = TrackRepository.indexKey(track)
                withContext(Dispatchers.IO) { TrackRepository.mergeIndexEntries(ctx, mapOf(k to meta)) }
                val upd = TrackRepository.applyMeta(track, meta)
                updateTrackMetadata(ctx, upd, coverChanged = false)
                onDone(upd)
            } else onDone(null)
        }
    }

    fun removeDeletedTrack(ctx: Context, trackId: Long) {
        scope.launch {
            TrackMetaStore.removeTrack(ctx, trackId)
            tracks = tracks.filterNot { it.id == trackId }
            contextSource = contextSource?.filterNot { it.id == trackId }
            val wasCur = queue.getOrNull(queueIndex)?.id == trackId
            if (wasCur) {
                if (queueIndex + 1 in queue.indices) {
                    val remIdx = queueIndex
                    skipToIndex(queueIndex + 1, autoPlayIfPaused = _state.value.isPlaying)
                    if (remIdx in queue.indices && queue[remIdx].id == trackId) { queue.removeAt(remIdx); if (queueIndex > remIdx) queueIndex-- }
                } else { pause(smooth = false); queue.removeAll { it.id == trackId }; queueIndex = 0 }
            } else {
                val beforeCur = queue.take(queueIndex).count { it.id == trackId }
                queue.removeAll { it.id == trackId }
                queueIndex = (queueIndex - beforeCur).coerceIn(0, (queue.size - 1).coerceAtLeast(0))
            }
            ensureQueueAhead()
            _state.update {
                it.copy(
                    tracksCount = tracks.size, allTracks = tracks, libraryRev = it.libraryRev + 1,
                    queue = queue.toList(), queueIndex = queueIndex,
                    current = queue.getOrNull(queueIndex), next = queue.getOrNull(queueIndex + 1)
                )
            }
            onStateChanged?.invoke()
        }
    }

    private fun preloadJamHostTracks(ctx: Context) {
        val upcoming = queue.drop(queueIndex).take(3).filter { it.isRemoteJam && it.uri.scheme != "file" }
        if (upcoming.isEmpty()) return
        JamAudioCache.preload(ctx, upcoming) { tid, file ->
            scope.launch { replaceRemoteTrackUri(tid, file) }
        }
    }

    private fun replaceRemoteTrackUri(trackId: Long, file: java.io.File) {
        val localUri = android.net.Uri.fromFile(file)
        for (i in queue.indices) {
            val t = queue[i]
            if (t.id == trackId && t.isRemoteJam && t.uri.scheme != "file") {
                queue[i] = t.copy(uri = localUri)
            }
        }
        if (jamExtraTracks.any { it.id == trackId && it.uri.scheme != "file" }) {
            jamExtraTracks = jamExtraTracks.map { t ->
                if (t.id == trackId && t.isRemoteJam) t.copy(uri = localUri) else t
            }
        }
    }

    fun setJamExtraTracks(extra: List<Track>) {
        scope.launch {
            jamExtraTracks = extra
            if (JamManager.isHostActive()) {
                val keepUntil = (queueIndex + 2).coerceAtMost(queue.size)
                while (queue.size > keepUntil) queue.removeAt(queue.lastIndex)
                ensureQueueAhead()
                appCtx?.let { preloadAround(it); preloadJamHostTracks(it) }
                syncQueueState(_state.value.isPlaying, _state.value.isMixing)
            }
        }
    }

    fun playJamInjectedTrack(track: Track, playNow: Boolean) {
        val ctx = appCtx ?: return
        scope.launch {
            val playable = if (track.isRemoteJam && track.uri.scheme != "file") {
                val res = withContext(Dispatchers.IO) { JamAudioCache.ensureDownloaded(ctx, track) }
                val f = res.getOrNull()
                if (f == null) {
                    val en = AppStrings.current().isEn
                    AppToast.show(res.exceptionOrNull()?.message ?: if (en) "Failed to load peer track" else "Не удалось загрузить трек участника", isError = true)
                    return@launch
                }
                track.copy(uri = android.net.Uri.fromFile(f))
            } else track

            if (queue.isEmpty()) {
                queue.add(playable); queueIndex = 0; ensureQueueAhead(); preloadAround(ctx)
                if (playNow) startDirect(playable) else syncQueueState(_state.value.isPlaying, _state.value.isMixing)
                return@launch
            }
            if (playNow) {
                while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
                queue.add(playable)
                ensureQueueAhead(); preloadAround(ctx)
                skipToIndex((queueIndex + 1).coerceIn(0, queue.lastIndex), autoPlayIfPaused = true)
            } else {
                if (queue.getOrNull(queueIndex)?.id == playable.id || queue.getOrNull(queueIndex + 1)?.id == playable.id) return@launch
                queue.add((queueIndex + 1).coerceAtMost(queue.size), playable)
                preloadAround(ctx)
                syncQueueState(_state.value.isPlaying, _state.value.isMixing)
            }
        }
    }

    fun setJamSyncSpeed(speed: Float) {
        val s = speed.coerceIn(0.95f, 1.05f)
        if (abs(jamSyncSpeed - s) < 0.0008f) return
        jamSyncSpeed = s
        if (!_state.value.isMixing) {
            val eff = if (abs(editorPlaybackSpeed - 1f) >= 0.01f) editorPlaybackSpeed else s
            activeDeck()?.setPlaybackParameters(
                if (abs(eff - 1f) < 0.001f) PlaybackParameters.DEFAULT else PlaybackParameters(eff, 1f)
            )
        }
    }

    fun syncGuestQueue(resolvedQueue: List<Track>, targetIdx: Int) {
        if (resolvedQueue.isEmpty()) return
        val safeIdx = targetIdx.coerceIn(0, resolvedQueue.lastIndex)
        queue.clear()
        queue.addAll(resolvedQueue)
        queueIndex = safeIdx
        appCtx?.let { preloadAround(it) }
        val cur = queue.getOrNull(queueIndex)
        _state.update {
            it.copy(
                queue = queue.toList(),
                queueIndex = queueIndex,
                current = cur,
                next = queue.getOrNull(queueIndex + 1),
                durationMs = cur?.durationMs ?: it.durationMs
            )
        }
    }

    fun prepareGuestBuffering(targetTrack: Track) {
        if (_state.value.isMixing && activeGuestTransitionId != -1L) return
        val d = activeDeck()
        val loadedId = d?.currentMediaItem?.mediaId
        if (loadedId != null && loadedId != targetTrack.id.toString()) {
            d.stop()
            d.clearMediaItems()
        }
        val foundIdx = queue.indexOfFirst { it.id == targetTrack.id }
        if (foundIdx >= 0) queueIndex = foundIdx
        val en = AppStrings.current().isEn
        val bufStatus = if (en) "Loading track..." else "Загрузка трека..."
        publishPlaybackPos(0L)
        _state.update {
            it.copy(
                current = targetTrack,
                durationMs = targetTrack.durationMs,
                isPlaying = false,
                isMixing = false,
                status = bufStatus
            )
        }
    }

    private fun startGuestDirect(t: Track, posMs: Long, shouldPlay: Boolean) {
        ensureDecksReady()
        fadeActionJob?.cancel(); fadeActionJob = null
        activeGuestTransitionId = -1L
        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        cancelTail(); procA.resetTransition(); procB.resetTransition()
        jamSyncSpeed = 1.0f
        lastGuestErrorTrackId = Long.MIN_VALUE
        ensureDeckDecoderMode(activeIsA, t.id)
        val d = activeDeck() ?: return
        d.stop()
        d.clearMediaItems()
        val safePos = posMs.coerceIn(0L, (t.durationMs - 800L).coerceAtLeast(0L))
        setActiveLufsGain(lufsGain(t))
        d.setPlaybackParameters(PlaybackParameters.DEFAULT)
        setDeckVol(d, 1f)
        d.setMediaItem(MediaItem.Builder().setUri(t.uri).setMediaId(t.id.toString()).build(), safePos)
        d.prepare()
        if (shouldPlay && requestAudioFocus()) {
            d.play()
            appCtx?.let { broadcastEq(it, d.audioSessionId) }
            syncQueueState(isPlaying = true, isMixing = false, posMs = safePos, status = AppStrings.current().statusOnAir)
        } else {
            d.playWhenReady = false
            syncQueueState(isPlaying = false, isMixing = false, posMs = safePos, status = AppStrings.current().statusPaused)
        }
    }

    fun syncGuestPlayback(targetTrack: Track, hostPlaying: Boolean, targetPosMs: Long) {
        if (_state.value.isMixing && activeGuestTransitionId != -1L) return
        ensureDecksReady()
        val d = activeDeck() ?: return
        val loadedId = d.currentMediaItem?.mediaId
        val err = d.playerError
        if (err != null && loadedId == targetTrack.id.toString()) {
            if (lastGuestErrorTrackId != targetTrack.id) {
                lastGuestErrorTrackId = targetTrack.id
                val en = AppStrings.current().isEn
                AppToast.show(
                    if (en) "Can't play ${targetTrack.title}: ${err.errorCodeName}"
                    else "Ошибка декодера (${targetTrack.title}): ${err.errorCodeName}",
                    isError = true
                )
            }
            return
        }
        val sameTrackLoaded = loadedId == targetTrack.id.toString() && d.playbackState != Player.STATE_IDLE && err == null

        if (!sameTrackLoaded) {
            val foundIdx = queue.indexOfFirst { it.id == targetTrack.id }
            if (foundIdx >= 0) {
                queueIndex = foundIdx
                queue[foundIdx] = targetTrack
            } else {
                queue.add(0, targetTrack); queueIndex = 0
            }
            lastGuestHardSeekMs = SystemClock.elapsedRealtime()
            startGuestDirect(targetTrack, targetPosMs, hostPlaying)
            return
        }

        val dur = d.duration.takeIf { it > 0L } ?: targetTrack.durationMs.coerceAtLeast(1L)
        val clampedTarget = targetPosMs.coerceIn(0L, (dur - 500L).coerceAtLeast(0L))

        if (hostPlaying && !_state.value.isPlaying) {
            if (!requestAudioFocus()) return
            jamSyncSpeed = 1.0f
            d.setPlaybackParameters(PlaybackParameters.DEFAULT)
            if (abs(d.currentPosition - clampedTarget) > 120L) d.seekTo(clampedTarget)
            setActiveLufsGain(lufsGain(targetTrack)); setDeckVol(d, 1f)
            d.play()
            lastGuestHardSeekMs = SystemClock.elapsedRealtime()
            syncQueueState(isPlaying = true, isMixing = false, posMs = clampedTarget, status = AppStrings.current().statusOnAir)
        } else if (!hostPlaying && _state.value.isPlaying) {
            jamSyncSpeed = 1.0f
            pause(abandonFocus = false, smooth = false)
            if (abs(d.currentPosition - clampedTarget) > 200L) {
                d.seekTo(clampedTarget)
                publishPlaybackPos(clampedTarget)
            }
        } else if (!hostPlaying && !_state.value.isPlaying) {
            if (abs(d.currentPosition - clampedTarget) > 300L || abs(_playbackPosMs.value - clampedTarget) > 300L) {
                d.seekTo(clampedTarget)
                publishPlaybackPos(clampedTarget)
            }
        } else if (hostPlaying && _state.value.isPlaying && d.playbackState == Player.STATE_READY) {
            val localPos = d.currentPosition.coerceAtLeast(0L)
            val drift = clampedTarget - localPos
            JamManager.reportGuestDrift(drift.toInt())
            val nowRt = SystemClock.elapsedRealtime()
            when {
                abs(drift) > 180L && nowRt - lastGuestHardSeekMs > 1200L -> {
                    lastGuestHardSeekMs = nowRt
                    setJamSyncSpeed(1.0f)
                    d.seekTo(clampedTarget)
                    publishPlaybackPos(clampedTarget)
                }
                abs(drift) > 18L -> {
                    val nudge = (drift.toFloat() / 1400f).coerceIn(-0.022f, 0.022f)
                    setJamSyncSpeed(1.0f + nudge)
                }
                else -> setJamSyncSpeed(1.0f)
            }
        }
    }

    fun executeGuestTransition(toTrack: Track, tr: JamActiveTransition, estHostNowMs: Long) {
        val ctx = appCtx ?: return
        ensureDecksReady()
        val elapsedMs = (estHostNowMs - tr.startedHostMs).coerceAtLeast(0L)
        val remainingMs = tr.fadeMs - elapsedMs
        val outD = activeDeck()
        val inD = spareDeck()
        if (remainingMs < 500L || !_state.value.isPlaying || outD == null || inD == null) {
            val pos = (tr.nextStartCueMs + elapsedMs).coerceAtLeast(0L)
            syncGuestPlayback(toTrack, true, pos)
            return
        }

        activeGuestTransitionId = tr.id
        jamSyncSpeed = 1.0f
        outD.setPlaybackParameters(PlaybackParameters.DEFAULT)
        mixJob?.cancel(); mixJob = null; tailJob?.cancel(); tailJob = null
        ensureDeckDecoderMode(!activeIsA, toTrack.id)
        val readyInD = spareDeck() ?: return

        val foundIdx = queue.indexOfFirst { it.id == toTrack.id }
        val targetIdx = if (foundIdx >= 0) foundIdx else {
            queue.add((queueIndex + 1).coerceAtMost(queue.size), toTrack)
            (queueIndex + 1).coerceAtMost(queue.lastIndex)
        }

        _mixProgress.value = (elapsedMs.toFloat() / tr.fadeMs.coerceAtLeast(500L)).coerceIn(0f, 1f)
        _state.update {
            it.copy(
                isMixing = true,
                mixProgress = _mixProgress.value,
                activeMixStyleLabel = tr.plan?.styleLabel ?: "JAM MIX",
                next = toTrack,
                queue = queue.toList(),
                status = AppStrings.current().statusMixing
            )
        }

        mixJob = scope.launch {
            var completed = false
            try {
                val playableTo = if (toTrack.isRemoteJam && toTrack.uri.scheme != "file") {
                    val res = withContext(Dispatchers.IO) { JamAudioCache.ensureDownloaded(ctx, toTrack) }
                    val f = res.getOrNull() ?: return@launch
                    toTrack.copy(uri = android.net.Uri.fromFile(f))
                } else toTrack
                if (targetIdx in queue.indices) queue[targetIdx] = playableTo

                val outP = activeProc(); val inP = spareProc()
                outP.resetTransition(); inP.resetTransition()
                queue.getOrNull(queueIndex)?.let { setActiveLufsGain(lufsGain(it)) }
                setSpareLufsGain(lufsGain(playableTo))

                val plan = tr.plan
                val fadeMs = tr.fadeMs.coerceAtLeast(500L)
                if (tr.isAutoMix && plan != null) {
                    val pNow0 = ((JamManager.estimatedHostNowMs() - tr.startedHostMs).toFloat() / fadeMs).coerceIn(0f, 0.98f)
                    val inOffsetMs = if (!plan.isShortBreak) (pNow0 * fadeMs).toLong()
                    else if (pNow0 > plan.inStartP) ((pNow0 - plan.inStartP) * fadeMs).toLong() else 0L
                    val cue = (tr.nextStartCueMs + inOffsetMs).coerceIn(0L, (playableTo.durationMs - 1000L).coerceAtLeast(0L))

                    readyInD.stop()
                    readyInD.clearMediaItems()
                    readyInD.setPlaybackParameters(PlaybackParameters(plan.matchSpeed))
                    readyInD.setMediaItem(MediaItem.Builder().setUri(playableTo.uri).setMediaId(playableTo.id.toString()).build(), cue)
                    readyInD.playWhenReady = false
                    setDeckVol(readyInD, 0f)
                    readyInD.prepare()

                    var waited = 0L
                    while (waited < 650L && readyInD.playbackState != Player.STATE_READY) { delay(20L); waited += 20L }

                    var brakeTriggered = false
                    var inStarted = false
                    if (!plan.isShortBreak || pNow0 >= plan.inStartP) {
                        readyInD.play(); broadcastEq(ctx, readyInD.audioSessionId); inStarted = true
                    }
                    while (isActive) {
                        val p = ((JamManager.estimatedHostNowMs() - tr.startedHostMs).toFloat() / fadeMs).coerceIn(0f, 1f)
                        if (plan.useVinylBrake && !brakeTriggered && p >= plan.brakeStartP && plan.brakeDurationMs > 0) {
                            outP.triggerBrake(plan.brakeDurationMs); brakeTriggered = true
                        }
                        if (!inStarted && p >= plan.inStartP) {
                            readyInD.play(); broadcastEq(ctx, readyInD.audioSessionId); inStarted = true
                        }
                        val (ov, iv) = AutoMixPlanner.applyAt(p, plan, tr.useBassSwap, outP, inP, tr.useVocalDuck)
                        setDeckVol(outD, ov); setDeckVol(readyInD, iv); _mixProgress.value = p
                        if (p >= 1f) break
                        delay(24L)
                    }
                    if (!inStarted) { readyInD.play(); broadcastEq(ctx, readyInD.audioSessionId) }
                    inP.resetTransition(); setDeckVol(readyInD, 1f)
                    activeIsA = !activeIsA; queueIndex = targetIdx; preloadAround(ctx)
                    completed = true
                    activeGuestTransitionId = -1L
                    syncQueueState(isPlaying = true, isMixing = false, posMs = readyInD.currentPosition, status = AppStrings.current().statusOnAir)

                    if (plan.useEchoOut && plan.tailMs > 150L) {
                        outP.batch { dryGain = 0f; echoSend = 0f }
                        setDeckVol(outD, 0.85f)
                        val startWet = outP.echoWet
                        val tailMs = plan.tailMs
                        tailJob = scope.launch {
                            val tSteps = (tailMs / 35L).coerceAtLeast(10L)
                            for (k in 1..tSteps) {
                                delay(35L)
                                val frac = k.toFloat() / tSteps
                                outP.echoWet = startWet * (1f - frac * frac)
                            }
                            outD.stop(); outP.resetTransition(); setDeckVol(outD, 0f)
                        }
                    } else {
                        outD.stop(); outP.resetTransition(); setDeckVol(outD, 0f)
                    }

                    if (abs(plan.matchSpeed - 1f) > 0.004f) {
                        for (k in 1..40) { delay(80L); readyInD.setPlaybackParameters(PlaybackParameters(plan.matchSpeed + (1f - plan.matchSpeed) * (k / 40f))) }
                    }
                } else {
                    val pNow0 = ((JamManager.estimatedHostNowMs() - tr.startedHostMs).toFloat() / fadeMs).coerceIn(0f, 0.98f)
                    val cue = (tr.nextStartCueMs + (pNow0 * fadeMs).toLong()).coerceIn(0L, (playableTo.durationMs - 1000L).coerceAtLeast(0L))
                    readyInD.stop()
                    readyInD.clearMediaItems()
                    inP.bassGain = if (tr.useBassSwap) 0f else 1f
                    setDeckVol(readyInD, 0f)
                    readyInD.setPlaybackParameters(PlaybackParameters(tr.matchSpeed))
                    readyInD.setMediaItem(MediaItem.Builder().setUri(playableTo.uri).setMediaId(playableTo.id.toString()).build(), cue)
                    readyInD.prepare(); readyInD.play(); broadcastEq(ctx, readyInD.audioSessionId)
                    while (isActive) {
                        val p = ((JamManager.estimatedHostNowMs() - tr.startedHostMs).toFloat() / fadeMs).coerceIn(0f, 1f)
                        setDeckVol(outD, cos(p * PI / 2.0).toFloat())
                        setDeckVol(readyInD, sin(p * PI / 2.0).toFloat())
                        if (tr.useBassSwap) {
                            outP.bassGain = (1f - ((p - 0.30f) / 0.25f)).coerceIn(0f, 1f)
                            inP.bassGain = ((p - 0.45f) / 0.25f).coerceIn(0f, 1f)
                        }
                        _mixProgress.value = p
                        if (p >= 1f) break
                        delay(40L)
                    }
                    outD.stop(); outP.resetTransition(); inP.resetTransition(); setDeckVol(readyInD, 1f)
                    activeIsA = !activeIsA; queueIndex = targetIdx; preloadAround(ctx)
                    completed = true
                    activeGuestTransitionId = -1L
                    syncQueueState(isPlaying = true, isMixing = false, posMs = readyInD.currentPosition, status = AppStrings.current().statusOnAir)
                    if (abs(tr.matchSpeed - 1f) > 0.005f) {
                        for (k in 1..20) { delay(200L); readyInD.setPlaybackParameters(PlaybackParameters(tr.matchSpeed + (1f - tr.matchSpeed) * (k / 20f))) }
                    }
                }
            } finally {
                val ownsTr = (activeGuestTransitionId == tr.id)
                if (ownsTr) activeGuestTransitionId = -1L
                if (!completed && ownsTr) {
                    _mixProgress.value = 0f
                    procA.resetTransition(); procB.resetTransition()
                    readyInD.stop(); readyInD.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(readyInD, 0f)
                    if (_state.value.isMixing) {
                        _state.update {
                            it.copy(
                                isMixing = false,
                                mixProgress = 0f,
                                activeMixStyleLabel = "",
                                status = if (it.isPlaying) AppStrings.current().statusOnAir else AppStrings.current().statusPaused
                            )
                        }
                    }
                }
            }
        }
    }

    fun onJamEnded() {
        scope.launch {
            jamExtraTracks = emptyList()
            activeGuestTransitionId = -1L
            mixJob?.cancel(); mixJob = null; cancelTail()
            procA.resetTransition(); procB.resetTransition()
            _mixProgress.value = 0f
            setJamSyncSpeed(1.0f)
            val cur = queue.getOrNull(queueIndex)
            val clearedRemote = cur?.isRemoteJam == true
            if (clearedRemote) {
                pause(smooth = false)
                deckA?.stop(); deckA?.clearMediaItems()
                deckB?.stop(); deckB?.clearMediaItems()
                queue.clear()
                queueIndex = 0
                ensureQueueAhead()
            } else {
                var i = queue.lastIndex
                while (i > queueIndex) {
                    if (queue[i].isRemoteJam) queue.removeAt(i)
                    i--
                }
                ensureQueueAhead()
            }
            syncQueueState(_state.value.isPlaying, false, posMs = if (clearedRemote) 0L else null)
        }
    }

    fun onRadioTrackDisliked(trackId: Long) {
        scope.launch {
            if (queue.getOrNull(queueIndex)?.id == trackId) {
                val remIdx = queueIndex
                if (queueIndex + 1 in queue.indices) {
                    skipToIndex(queueIndex + 1, autoPlayIfPaused = _state.value.isPlaying)
                    if (remIdx in queue.indices && queue[remIdx].id == trackId) { queue.removeAt(remIdx); if (queueIndex > remIdx) queueIndex-- }
                } else pause()
            } else queue.removeAll { it.id == trackId }
            ensureQueueAhead()
            _state.update { it.copy(queue = queue.toList(), queueIndex = queueIndex, current = queue.getOrNull(queueIndex), next = queue.getOrNull(queueIndex + 1)) }
            maybeScheduleRadioPrefetch()
        }
    }
}