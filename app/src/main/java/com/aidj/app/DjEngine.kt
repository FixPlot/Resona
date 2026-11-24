package com.aidj.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.os.Build
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.*

enum class OutputMode { MIXER, POWERAMP }
enum class DjRepeatMode { OFF, ONE }

@Immutable
data class DjUiState(
    val tracksCount: Int = 0,
    val allTracks: List<Track> = emptyList(),
    val indexedCount: Int = 0,
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = 0,
    val current: Track? = null,
    val next: Track? = null,
    val isPlaying: Boolean = false,
    val isMixing: Boolean = false,
    val mixProgress: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val mode: OutputMode = OutputMode.MIXER,
    val crossfadeSec: Float = 9f,
    val quickFadeMs: Int = 250,
    val bassSwap: Boolean = true,
    val repeatMode: DjRepeatMode = DjRepeatMode.OFF,
    val smartDj: Boolean = true,
    val tempoMatch: Boolean = true,
    val lufsNorm: Boolean = true,
    val prevRewinds: Boolean = true,
    val eqSessionCount: Int = 0,
    val tracksSinceLastDj: Int = 0,
    val activeOutputSpec: String = "",
    val status: String = "Tap Play — DJ is ready",
)

@OptIn(UnstableApi::class)
object DjEngine {
    private val _state = MutableStateFlow(DjUiState())
    val state = _state.asStateFlow()
    private val _playbackPosMs = MutableStateFlow(0L)
    val playbackPosMs = _playbackPosMs.asStateFlow()
    private val _mixProgress = MutableStateFlow(0f)
    val mixProgress = _mixProgress.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var appCtx: Context? = null
    private var deckA: ExoPlayer? = null
    private var deckB: ExoPlayer? = null
    private val procA = BassSwapAudioProcessor()
    private val procB = BassSwapAudioProcessor()
    private val eqProcA = DspEqualizerProcessor { activeIsA }
    private val eqProcB = DspEqualizerProcessor { !activeIsA }
    @Volatile private var activeIsA = true
    private var rawVolA = 1f
    private var rawVolB = 1f
    @Volatile private var duckMultiplier = 1f
    private var duckJob: Job? = null
    private var tracksSinceLastDj = 0
    private var pendingRestoreTrackId: Long = -1L
    private var pendingRestorePosMs: Long = 0L
    private var pendingVibeTrackId: Long = -1L
    private var lastCheckpointAtMs: Long = 0L

    private var tracks: List<Track> = emptyList()
    private val queue = ArrayList<Track>()
    private var queueIndex = 0
    private val openSessions = HashSet<Int>()
    private var tickerJob: Job? = null
    private var mixJob: Job? = null
    private var queueFillJob: Job? = null
    private var queueGen = 0L
    var onStateChanged: (() -> Unit)? = null

    private fun activeDeck() = if (activeIsA) deckA else deckB
    private fun spareDeck() = if (activeIsA) deckB else deckA
    private fun activeProc() = if (activeIsA) procA else procB
    private fun spareProc() = if (activeIsA) procB else procA
    fun activeAudioSessionId(): Int = activeDeck()?.audioSessionId ?: 0

    private fun ensureDecksReady(): Boolean {
        if (deckA != null && deckB != null) return true
        val c = appCtx ?: return false
        init(c)
        return deckA != null && deckB != null
    }

    private fun setDeckVol(deck: ExoPlayer?, vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        if (deck === deckA) rawVolA = v else if (deck === deckB) rawVolB = v
        deck?.volume = (v * duckMultiplier).coerceIn(0f, 1f)
    }

    private fun rawDeckVol(deck: ExoPlayer?): Float = when {
        deck === deckA -> rawVolA
        deck === deckB -> rawVolB
        else -> 1f
    }

    fun setDucked(ducked: Boolean) {
        duckJob?.cancel()
        val target = if (ducked) 0.24f else 1.0f
        val start = duckMultiplier
        if (abs(start - target) < 0.01f) {
            duckMultiplier = target
            deckA?.volume = (rawVolA * duckMultiplier).coerceIn(0f, 1f)
            deckB?.volume = (rawVolB * duckMultiplier).coerceIn(0f, 1f)
            return
        }
        val durationMs = if (ducked) 380L else 560L
        val steps = (durationMs / 20L).coerceAtLeast(6L)
        duckJob = scope.launch {
            for (i in 1..steps) {
                delay(20L)
                val p = i.toFloat() / steps
                val ease = p * p * (3f - 2f * p)
                duckMultiplier = start + (target - start) * ease
                deckA?.volume = (rawVolA * duckMultiplier).coerceIn(0f, 1f)
                deckB?.volume = (rawVolB * duckMultiplier).coerceIn(0f, 1f)
            }
            duckMultiplier = target
            deckA?.volume = (rawVolA * duckMultiplier).coerceIn(0f, 1f)
            deckB?.volume = (rawVolB * duckMultiplier).coerceIn(0f, 1f)
        }
    }

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        EqStore.init(c)
        LastFmStore.init(c)
        AiDjStore.init(c)
        AiDjController.init(c)
        if (deckA == null) {
            val pr = c.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)
            _state.update {
                it.copy(
                    crossfadeSec = pr.getFloat("cf", 9f),
                    quickFadeMs = pr.getInt("qf", 250),
                    bassSwap = pr.getBoolean("bs", true),
                    smartDj = pr.getBoolean("sdj", true),
                    tempoMatch = pr.getBoolean("tm", true),
                    lufsNorm = pr.getBoolean("ln", true),
                    prevRewinds = pr.getBoolean("pr", true),
                    status = AppStrings.current().statusReadyPrompt
                )
            }
            deckA = buildDeck(c, procA, eqProcA, true); deckB = buildDeck(c, procB, eqProcB, false)
        }
        if (tickerJob == null) startTicker()
    }

    private fun broadcastEq(ctx: Context, sid: Int) {
        if (EqStore.config.value.dvcEnabled) return
        if (sid > 0 && openSessions.add(sid)) {
            ctx.sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            })
            _state.update { it.copy(eqSessionCount = openSessions.size) }
        }
    }


    fun recreateDecksForAudioConfig() {
        val ctx = appCtx ?: return
        val wasPlaying = _state.value.isPlaying
        val cur = queue.getOrNull(queueIndex)
        val resumePos = _playbackPosMs.value.coerceAtLeast(0L)
        val rm = if (_state.value.repeatMode == DjRepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF

        mixJob?.cancel(); mixJob = null
        AudioSpectrumBus.clear()
        applyDvcSessionMode()

        deckA?.release(); deckB?.release()
        deckA = buildDeck(ctx, procA, eqProcA, true).apply { repeatMode = rm }
        deckB = buildDeck(ctx, procB, eqProcB, false).apply { repeatMode = rm }
        activeIsA = true
        procA.bassGain = 1f; procB.bassGain = 1f

        if (cur != null && _state.value.mode == OutputMode.MIXER) {
            pendingRestoreTrackId = cur.id
            pendingRestorePosMs = resumePos
            if (wasPlaying) startDirect(cur)
        }
    }

    fun applyDvcSessionMode() {
        val ctx = appCtx ?: return
        if (EqStore.config.value.dvcEnabled) {
            openSessions.forEach { sid ->
                ctx.sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                })
            }
            openSessions.clear()
            _state.update { it.copy(eqSessionCount = 0) }
        } else {
            deckA?.audioSessionId?.let { if (it > 0) broadcastEq(ctx, it) }
            deckB?.audioSessionId?.let { if (it > 0) broadcastEq(ctx, it) }
        }
    }

    private fun buildDeck(ctx: Context, proc: BassSwapAudioProcessor, eqProc: DspEqualizerProcessor, isDeckA: Boolean): ExoPlayer {
        val rf = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(c: Context, f: Boolean, p: Boolean): AudioSink {
                val fallback = DefaultAudioSink.Builder(c).setAudioProcessors(arrayOf(proc, eqProc)).build()
                return AAudioSink(
                    delegate = fallback,
                    bassProc = proc,
                    eqProc = eqProc,
                    isPrimaryDeck = { activeIsA == isDeckA },
                    onOutputInfo = { spec, sid ->
                        scope.launch {
                            _state.update { it.copy(activeOutputSpec = spec) }
                            if (sid > 0) broadcastEq(ctx, sid)
                        }
                    }
                )
            }
        }
        val attrs = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        val player = ExoPlayer.Builder(ctx, rf).build()
        player.setAudioAttributes(attrs, false)
        player.setWakeMode(C.WAKE_MODE_LOCAL)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(sid: Int) = broadcastEq(ctx, sid)
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED && activeDeck() === player) {
                    val st = _state.value
                    if (st.isPlaying && !st.isMixing && st.repeatMode != DjRepeatMode.ONE) onTrackEndedNaturally()
                }
            }
        })
        return player
    }

    private fun pickPoolTrack(last: Track?, pool: List<Track>, recentIds: Set<Long>, smart: Boolean): Track? =
        if (smart) TrackRepository.pickNext(last, pool, recentIds, false)
        else pool.filter { it.id !in recentIds }.ifEmpty { pool }.randomOrNull()

    private fun ensureQueueAhead() {
        if (tracks.isEmpty()) return
        val smart = _state.value.smartDj
        val recentIds = queue.takeLast(45).mapTo(HashSet()) { it.id }
        while (queue.size - queueIndex < 4) {
            val nxt = pickPoolTrack(queue.lastOrNull(), tracks, recentIds, smart) ?: break
            queue.add(nxt); recentIds.add(nxt.id)
        }
        val need = 22 - (queue.size - queueIndex)
        if (need <= 0) return
        val gen = ++queueGen
        val poolSnap = tracks
        val seedLast = queue.lastOrNull()
        val recentSnap = HashSet(recentIds)
        queueFillJob?.cancel()
        queueFillJob = scope.launch {
            val extra = withContext(Dispatchers.Default) {
                val res = ArrayList<Track>(need)
                var prev = seedLast
                repeat(need) {
                    val nxt = pickPoolTrack(prev, poolSnap, recentSnap, smart) ?: return@withContext res
                    res.add(nxt); recentSnap.add(nxt.id); prev = nxt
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

    fun applyAnalyzedTrack(fileName: String, meta: org.json.JSONObject) {
        scope.launch {
            var changed = false
            tracks = tracks.map { t ->
                if (t.fileName == fileName) { changed = true; TrackRepository.applyMeta(t, meta) } else t
            }
            for (i in queue.indices) {
                if (queue[i].fileName == fileName) {
                    queue[i] = TrackRepository.applyMeta(queue[i], meta)
                    changed = true
                }
            }
            if (changed) {
                val cur = queue.getOrNull(queueIndex)
                val nxt = queue.getOrNull(queueIndex + 1)
                val idxCnt = tracks.count { it.bpm > 0f }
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

    private fun syncQueueState(isPlaying: Boolean, isMixing: Boolean, posMs: Long? = null, status: String? = null) {
        if (posMs != null) _playbackPosMs.value = posMs
        if (!isMixing) _mixProgress.value = 0f
        val cur = queue.getOrNull(queueIndex)
        val nxt = queue.getOrNull(queueIndex + 1)
        _state.update {
            it.copy(
                queue = queue.toList(), queueIndex = queueIndex, current = cur, next = nxt,
                isPlaying = isPlaying, isMixing = isMixing, mixProgress = if (isMixing) it.mixProgress else 0f,
                positionMs = posMs ?: it.positionMs, durationMs = cur?.durationMs ?: it.durationMs,
                tracksSinceLastDj = tracksSinceLastDj,
                status = status ?: it.status
            )
        }
        LastFmStore.onTrackStateChanged(cur, isPlaying)
        savePlaybackCheckpoint(posMs)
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
            val idxCnt = list.count { it.bpm > 0f }
            if (resetQueue) {
                mixJob?.cancel(); mixJob = null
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
                    queue = queue.toList(), queueIndex = queueIndex,
                    current = activeTrack, next = queue.getOrNull(queueIndex + 1),
                    isPlaying = stillPlaying,
                    positionMs = _playbackPosMs.value,
                    durationMs = activeTrack?.durationMs ?: 0L,
                    status = if (list.isEmpty()) AppStrings.current().statusNoTracks else String.format(AppStrings.current().statusTracksReady, list.size) + if (idxCnt > 0) " (BPM: $idxCnt)" else ""
                )
            }
            onStateChanged?.invoke()
        }
    }

    private fun lufsGain(t: Track) = if (!_state.value.lufsNorm) 1f else 10f.pow(((-14f - t.lufs).coerceIn(-8f, 4f)) / 20f).coerceIn(0.35f, 1.0f)
    fun setMode(mode: OutputMode) { if (mode == OutputMode.POWERAMP) pause(); _state.update { it.copy(mode = mode, status = if (mode == OutputMode.MIXER) AppStrings.current().modeMixerToast else AppStrings.current().modePowerampToast) } }
    fun savePlaybackCheckpoint(overridePosMs: Long? = null) {
        val cur = queue.getOrNull(queueIndex) ?: return
        val pos = (overridePosMs ?: _playbackPosMs.value).coerceIn(0L, cur.durationMs.coerceAtLeast(0L))
        appCtx?.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)?.edit()
            ?.putLong("last_track_id", cur.id)
            ?.putString("last_track_file", cur.fileName)
            ?.putLong("last_pos_ms", pos)
            ?.apply()
        lastCheckpointAtMs = System.currentTimeMillis()
    }

    private fun saveMixer() {
        val st = _state.value
        appCtx?.getSharedPreferences("ai_dj_mixer", Context.MODE_PRIVATE)?.edit()
            ?.putFloat("cf", st.crossfadeSec)?.putInt("qf", st.quickFadeMs)
            ?.putBoolean("bs", st.bassSwap)?.putBoolean("sdj", st.smartDj)?.putBoolean("tm", st.tempoMatch)
            ?.putBoolean("ln", st.lufsNorm)?.putBoolean("pr", st.prevRewinds)?.apply()
    }
    fun setCrossfade(sec: Float) { _state.update { it.copy(crossfadeSec = sec.coerceIn(4f, 14f)) }; saveMixer() }
    fun setQuickFade(ms: Int) { _state.update { it.copy(quickFadeMs = ms.coerceIn(0, 500)) }; saveMixer() }
    fun setBassSwap(enabled: Boolean) { _state.update { it.copy(bassSwap = enabled) }; saveMixer() }
    fun toggleRepeat() {
        val nxt = if (_state.value.repeatMode == DjRepeatMode.OFF) DjRepeatMode.ONE else DjRepeatMode.OFF
        val rm = if (nxt == DjRepeatMode.ONE) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        deckA?.repeatMode = rm; deckB?.repeatMode = rm
        _state.update { it.copy(repeatMode = nxt) }
    }
    fun toggleSmartDj() { _state.update { it.copy(smartDj = !it.smartDj) }; saveMixer() }
    fun setTempoMatch(v: Boolean) { _state.update { it.copy(tempoMatch = v) }; saveMixer() }
    fun setLufsNorm(v: Boolean) { _state.update { it.copy(lufsNorm = v) }; saveMixer() }
    fun setPrevRewinds(v: Boolean) { _state.update { it.copy(prevRewinds = v) }; saveMixer() }

    fun playTrackFromLibrary(track: Track) {
        val ctx = appCtx ?: return
        if (queue.getOrNull(queueIndex)?.id == track.id) { seekTo(0L); if (!_state.value.isPlaying) togglePlay(ctx); return }
        if (queue.isEmpty()) { queue.add(track); queueIndex = 0; ensureQueueAhead(); skipToIndex(0, autoPlayIfPaused = true); return }
        val targetIdx = queueIndex + 1
        while (queue.size > targetIdx) queue.removeAt(queue.lastIndex)
        queue.add(track); ensureQueueAhead(); preloadAround(ctx)
        skipToIndex(targetIdx, autoPlayIfPaused = true)
    }

    fun enqueueNext(track: Track) {
        val ctx = appCtx ?: return
        if (queue.isEmpty()) { queue.add(track); queueIndex = 0; ensureQueueAhead(); syncQueueState(_state.value.isPlaying, _state.value.isMixing); return }
        queue.add((queueIndex + 1).coerceAtMost(queue.size), track)
        preloadAround(ctx); syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun removeFromQueue(index: Int) {
        if (index !in queue.indices || index <= queueIndex) return
        queue.removeAt(index); ensureQueueAhead(); appCtx?.let { preloadAround(it) }
        syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun regenerateQueue() {
        if (tracks.isEmpty()) return
        if (queue.isNotEmpty()) while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
        ensureQueueAhead(); appCtx?.let { preloadAround(it) }
        syncQueueState(_state.value.isPlaying, _state.value.isMixing)
    }

    fun togglePlay(ctx: Context) {
        init(ctx)
        if (tracks.isEmpty()) { loadLibrary(ctx); return }
        if (queue.isEmpty()) ensureQueueAhead()
        val st = _state.value
        val cur = queue.getOrNull(queueIndex) ?: return
        if (st.mode == OutputMode.POWERAMP) { sendToPoweramp(ctx, cur, false); return }
        if (!st.isPlaying && pendingVibeTrackId == cur.id) {
            dropVibeTrack(cur.id, underVoice = AiDjController.uiState.value.isSpeaking)
            return
        }
        val d = activeDeck() ?: return
        if (st.isPlaying) {
            pendingVibeTrackId = -1L
            AiDjController.stopSpeaking()
            mixJob?.cancel(); mixJob = null
            procA.bassGain = 1f; procB.bassGain = 1f
            d.pause(); spareDeck()?.stop()
            AudioSpectrumBus.clear()
            setDeckVol(d, lufsGain(cur))
            syncQueueState(isPlaying = false, isMixing = false, status = AppStrings.current().statusPaused)
        } else if (d.playbackState == Player.STATE_IDLE || d.playbackState == Player.STATE_ENDED || d.currentMediaItem == null) {
            startDirect(cur)
        } else {
            setDeckVol(d, lufsGain(cur))
            d.play(); syncQueueState(isPlaying = true, isMixing = false, status = AppStrings.current().statusOnAir)
        }
    }

    fun pause() {
        pendingVibeTrackId = -1L
        AiDjController.stopSpeaking()
        mixJob?.cancel(); mixJob = null
        procA.bassGain = 1f; procB.bassGain = 1f
        activeDeck()?.pause(); spareDeck()?.stop()
        AudioSpectrumBus.clear()
        queue.getOrNull(queueIndex)?.let { setDeckVol(activeDeck(), lufsGain(it)) }
        syncQueueState(isPlaying = false, isMixing = false, status = AppStrings.current().statusPaused)
    }

    fun seekTo(ms: Long) {
        val st = _state.value
        if (st.mode != OutputMode.MIXER || st.isMixing) return
        val d = activeDeck() ?: return
        val clamped = ms.coerceIn(0L, st.durationMs.coerceAtLeast(1L))
        if (d.currentMediaItem == null) {
            pendingRestoreTrackId = st.current?.id ?: -1L
            pendingRestorePosMs = clamped
        } else {
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            d.seekTo(clamped)
        }
        _playbackPosMs.value = clamped
        savePlaybackCheckpoint(clamped)
        onStateChanged?.invoke()
    }

    fun nextQuick() {
        if (queue.isEmpty()) return
        ensureQueueAhead()
        if (queueIndex + 1 in queue.indices) skipToIndex(queueIndex + 1)
    }

    fun previousQuick(forceTrack: Boolean = false) {
        val st = _state.value
        if (st.mode == OutputMode.POWERAMP) { if (queueIndex > 0) skipToIndex(queueIndex - 1); return }
        if (!forceTrack && st.prevRewinds && _playbackPosMs.value > 4000L && !st.isMixing) { seekTo(0L); return }
        if (queueIndex > 0) skipToIndex(queueIndex - 1) else seekTo(0L)
    }

    fun skipToIndex(targetIdx: Int, autoPlayIfPaused: Boolean = false, keepDj: Boolean = false) {
        val ctx = appCtx ?: return
        ensureDecksReady()
        if (targetIdx !in queue.indices) return
        pendingVibeTrackId = -1L
        if (!keepDj) AiDjController.stopSpeaking()
        val wasPlaying = _state.value.isPlaying
        val wasMixing = _state.value.isMixing
        val prevTrackId = queue.getOrNull(queueIndex)?.id
        val nextTrackId = queue.getOrNull(targetIdx)?.id
        if (wasPlaying && !keepDj && _playbackPosMs.value >= 15_000L && prevTrackId != null && prevTrackId != nextTrackId) {
            val maxBeforeAuto = (AiDjStore.config.value.everyNTracks - 1).coerceAtLeast(0)
            if (tracksSinceLastDj < maxBeforeAuto) tracksSinceLastDj++
        }
        mixJob?.cancel(); mixJob = null
        pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
        queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx)
        val target = queue[queueIndex]

        if (_state.value.mode == OutputMode.POWERAMP) { sendToPoweramp(ctx, target, false); return }
        if (!wasPlaying && !autoPlayIfPaused) {
            deckA?.stop(); deckB?.stop(); procA.bassGain = 1f; procB.bassGain = 1f
            syncQueueState(isPlaying = false, isMixing = false, posMs = 0L, status = AppStrings.current().statusPaused)
            return
        }
        val fadeMs = _state.value.quickFadeMs
        if (fadeMs <= 20 || !wasPlaying || wasMixing) { startDirect(target); return }

        val outD = activeDeck() ?: run { startDirect(target); return }
        val inD = spareDeck() ?: run { startDirect(target); return }
        val outBase = rawDeckVol(outD)
        val inBase = lufsGain(target)
        activeIsA = !activeIsA
        procA.bassGain = 1f; procB.bassGain = 1f
        val cue = target.cueInMs.takeIf { it > 1000L && it < target.durationMs - 15000L } ?: 0L

        inD.stop(); inD.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(inD, 0f)
        inD.setMediaItem(MediaItem.fromUri(target.uri)); inD.prepare()
        if (cue > 0L) inD.seekTo(cue)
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

    private fun startDirect(t: Track) {
        ensureDecksReady()
        mixJob?.cancel(); mixJob = null
        pendingVibeTrackId = -1L
        spareDeck()?.stop(); procA.bassGain = 1f; procB.bassGain = 1f
        val d = activeDeck() ?: return
        val cue = if (t.id == pendingRestoreTrackId && pendingRestorePosMs > 0L) {
            val rp = pendingRestorePosMs
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            rp
        } else {
            t.cueInMs.takeIf { it > 1000L && it < t.durationMs - 15000L } ?: 0L
        }
        d.setPlaybackParameters(PlaybackParameters.DEFAULT); setDeckVol(d, lufsGain(t))
        d.setMediaItem(MediaItem.fromUri(t.uri)); d.prepare()
        if (cue > 0L) d.seekTo(cue)
        d.play(); appCtx?.let { broadcastEq(it, d.audioSessionId) }
        syncQueueState(isPlaying = true, isMixing = false, posMs = cue, status = AppStrings.current().statusOnAir)
    }

    fun dropVibeTrack(trackId: Long, underVoice: Boolean) {
        if (pendingVibeTrackId != trackId) return
        pendingVibeTrackId = -1L
        val ctx = appCtx ?: return
        val cur = queue.getOrNull(queueIndex) ?: return
        if (cur.id != trackId) return
        val d = activeDeck() ?: return
        val targetVol = lufsGain(cur)
        spareDeck()?.stop()

        if (underVoice) setDucked(true) else setDucked(false)
        if (d.currentMediaItem == null || d.playbackState == Player.STATE_IDLE) {
            val cue = cur.cueInMs.takeIf { it > 1000L && it < cur.durationMs - 15000L } ?: 0L
            d.setPlaybackParameters(PlaybackParameters.DEFAULT)
            d.setMediaItem(MediaItem.fromUri(cur.uri))
            d.prepare()
            if (cue > 0L) d.seekTo(cue)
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
                val steps = 16
                for (i in 1..steps) {
                    delay(25L)
                    setDeckVol(d, (i.toFloat() / steps) * targetVol)
                }
                setDeckVol(d, targetVol)
            }
        }
    }

    private fun onTrackEndedNaturally() {
        if (queue.isEmpty()) return
        ensureQueueAhead()
        val targetIdx = queueIndex + 1
        if (targetIdx !in queue.indices) return
        val cur = queue.getOrNull(queueIndex)
        val target = queue[targetIdx]
        val aiCfg = AiDjStore.config.value
        var keepDj = false
        if (aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank()) {
            tracksSinceLastDj++
            if (tracksSinceLastDj >= aiCfg.everyNTracks) {
                tracksSinceLastDj = 0
                keepDj = true
                val played = AiDjController.playPreparedForTransition(target.id) {
                    val curSt = _state.value
                    curSt.isPlaying && (curSt.current?.id == target.id || curSt.next?.id == target.id)
                }
                if (!played) AiDjController.speakLive(cur, target, isVibeShift = false)
            }
        }
        skipToIndex(targetIdx, autoPlayIfPaused = true, keepDj = keepDj)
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
            mixJob?.cancel(); mixJob = null
            val recentIds = queue.takeLast(35).mapTo(HashSet()) { it.id }
            val vibeT = TrackRepository.pickNext(queue.getOrNull(queueIndex), tracks, recentIds, true) ?: return
            while (queue.size > queueIndex + 1) queue.removeAt(queue.lastIndex)
            queue.add(vibeT); ensureQueueAhead(); preloadAround(ctx)
        } else ensureQueueAhead()

        val targetIdx = queueIndex + 1
        val cur = queue.getOrNull(queueIndex)
        val target = queue.getOrNull(targetIdx) ?: return
        if (st.mode == OutputMode.POWERAMP) { queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx); sendToPoweramp(ctx, target, vibeShift); return }

        val aiCfg = AiDjStore.config.value

        // Spotify-style Vibe Shift: fade out & silence current music, let DJ speak & cue in the new track
        if (vibeShift && aiCfg.enabled && aiCfg.speakOnVibe && aiCfg.effectiveDjKey.isNotBlank()) {
            val outD = activeDeck()
            val inD = spareDeck()
            val outBase = rawDeckVol(outD)
            val wasPlayingNow = st.isPlaying

            AiDjController.stopSpeaking(startPendingTrack = false)
            pendingRestoreTrackId = -1L; pendingRestorePosMs = 0L
            queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx)
            activeIsA = !activeIsA
            procA.bassGain = 1f; procB.bassGain = 1f

            val cue = target.cueInMs.takeIf { it > 1000L && it < target.durationMs - 15000L } ?: 0L
            inD?.stop()
            inD?.setPlaybackParameters(PlaybackParameters.DEFAULT)
            setDeckVol(inD, 0f)
            inD?.setMediaItem(MediaItem.fromUri(target.uri))
            inD?.prepare()
            if (cue > 0L) inD?.seekTo(cue)
            inD?.playWhenReady = false

            pendingVibeTrackId = target.id
            tracksSinceLastDj = 0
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

        // Periodic auto-DJ trigger every N tracks
        if (!vibeShift) {
            tracksSinceLastDj++
            if (aiCfg.enabled && aiCfg.effectiveDjKey.isNotBlank() && tracksSinceLastDj >= aiCfg.everyNTracks) {
                tracksSinceLastDj = 0
                val played = AiDjController.playPreparedForTransition(target.id) {
                    val curSt = _state.value
                    curSt.isPlaying && (curSt.current?.id == target.id || curSt.next?.id == target.id)
                }
                if (!played) AiDjController.speakLive(cur, target, isVibeShift = false)
            }
            _state.update { it.copy(tracksSinceLastDj = tracksSinceLastDj) }
        }

        mixJob = scope.launch {
            val outD = activeDeck() ?: return@launch; val inD = spareDeck() ?: return@launch
            val outP = activeProc(); val inP = spareProc()
            val outBase = lufsGain(cur); val inBase = lufsGain(target)
            val useBass = _state.value.bassSwap
            val fadeMs = (_state.value.crossfadeSec * 1000f).toLong().coerceAtLeast(3000L)

            inD.stop(); inP.bassGain = if (useBass) 0f else 1f; setDeckVol(inD, 0f)
            val matchSp = if (_state.value.tempoMatch && cur.bpm > 0f && target.bpm > 0f && (cur.bpm / target.bpm) in 0.94f..1.06f) (cur.bpm / target.bpm) else 1f
            inD.setPlaybackParameters(PlaybackParameters(matchSp))
            inD.setMediaItem(MediaItem.fromUri(target.uri)); inD.prepare()
            if (target.cueInMs > 1000L && target.cueInMs < target.durationMs - 15000L) inD.seekTo(target.cueInMs)
            inD.play(); broadcastEq(ctx, inD.audioSessionId)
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
            outD.stop(); outP.bassGain = 1f; inP.bassGain = 1f; setDeckVol(inD, inBase)
            activeIsA = !activeIsA; queueIndex = targetIdx; ensureQueueAhead(); preloadAround(ctx)
            syncQueueState(isPlaying = true, isMixing = false, posMs = inD.currentPosition, status = AppStrings.current().statusOnAir)

            if (abs(matchSp - 1f) > 0.005f) {
                for (k in 1..20) { delay(200L); inD.setPlaybackParameters(PlaybackParameters(matchSp + (1f - matchSp) * (k / 20f))) }
            }
        }
    }

    private fun sendToPoweramp(ctx: Context, track: Track, vibeShift: Boolean) {
        var ok = false
        try {
            val svc = Intent("com.maxmpz.audioplayer.API_COMMAND").apply {
                component = ComponentName("com.maxmpz.audioplayer", "com.maxmpz.audioplayer.player.PlayerService")
                putExtra("cmd", 20); data = track.uri
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc); ok = true
        } catch (_: Exception) {}
        if (!ok) runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(track.uri, "audio/*"); setPackage("com.maxmpz.audioplayer")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }); ok = true
        }
        syncQueueState(isPlaying = ok, isMixing = false, posMs = 0L, status = if (ok) (if (vibeShift) AppStrings.current().statusPowerampVibe else "Poweramp") else AppStrings.current().statusPowerampNotFound)
    }

    private fun startTicker() {
        tickerJob = scope.launch {
            while (isActive) {
                delay(350L); val st = _state.value
                if (st.mode == OutputMode.MIXER && st.isPlaying) {
                    val d = activeDeck() ?: continue
                    val pos = d.currentPosition.coerceAtLeast(0L)
                    val dur = d.duration.takeIf { it > 0L } ?: (st.current?.durationMs ?: 0L)
                    _playbackPosMs.value = pos
                    if (System.currentTimeMillis() - lastCheckpointAtMs > 5000L) savePlaybackCheckpoint(pos)
                    LastFmStore.onPlaybackTick(st.current, pos, dur)
                    if (dur != st.durationMs) _state.update { it.copy(durationMs = dur) }
                    val cueOut = st.current?.cueOutMs?.takeIf { it > 15000L && it < dur } ?: dur
                    val trigger = (cueOut - (st.crossfadeSec * 1000L).toLong()).coerceAtLeast(5000L)

                    val aiCfg = AiDjStore.config.value
                    if (aiCfg.enabled && !st.isMixing && st.repeatMode != DjRepeatMode.ONE && dur > 15000L &&
                        tracksSinceLastDj + 1 >= aiCfg.everyNTracks && pos >= (trigger - 26_000L).coerceAtLeast(3_000L)
                    ) {
                        AiDjController.prepareForUpcoming(st.current, st.next)
                    }

                    if (!st.isMixing && st.repeatMode != DjRepeatMode.ONE && dur > 15000L && pos >= trigger) mixNow(false)
                }
            }
        }
    }

    fun release() {
        savePlaybackCheckpoint()
        pendingVibeTrackId = -1L
        AudioSpectrumBus.clear()
        TrackAnalyzer.stopBatch()
        AiDjController.release()
        duckJob?.cancel(); mixJob?.cancel(); tickerJob?.cancel(); tickerJob = null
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
}
