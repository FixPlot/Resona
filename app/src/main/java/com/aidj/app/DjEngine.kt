package com.aidj.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.os.Build
import androidx.annotation.OptIn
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

data class DjUiState(
    val tracksCount: Int = 0,
    val indexedCount: Int = 0,
    val current: Track? = null,
    val next: Track? = null,
    val isPlaying: Boolean = false,
    val isMixing: Boolean = false,
    val mixProgress: Float = 0f,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val mode: OutputMode = OutputMode.MIXER,
    val crossfadeSec: Float = 9f,
    val bassSwap: Boolean = true,
    val eqSessionCount: Int = 0,
    val status: String = "Нажми Play — диджей готов",
)

@OptIn(UnstableApi::class)
object DjEngine {
    private val _state = MutableStateFlow(DjUiState())
    val state = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var appCtx: Context? = null
    private var deckA: ExoPlayer? = null
    private var deckB: ExoPlayer? = null
    private val procA = BassSwapAudioProcessor()
    private val procB = BassSwapAudioProcessor()
    private var activeIsA = true
    private var tracks: List<Track> = emptyList()
    private val recent = ArrayDeque<Long>()
    private val history = ArrayDeque<Track>()
    private val openSessions = HashSet<Int>()
    private var tickerJob: Job? = null
    private var mixJob: Job? = null
    var onStateChanged: (() -> Unit)? = null

    private fun activeDeck() = if (activeIsA) deckA else deckB
    private fun spareDeck() = if (activeIsA) deckB else deckA
    private fun activeProc() = if (activeIsA) procA else procB
    private fun spareProc() = if (activeIsA) procB else procA

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appCtx = c
        if (deckA == null) {
            deckA = buildDeck(c, procA)
            deckB = buildDeck(c, procB)
        }
        if (tickerJob == null) startTicker()
    }

    fun activeAudioSessionId(): Int = activeDeck()?.audioSessionId ?: 0

    private fun broadcastEq(ctx: Context, sid: Int) {
        if (sid > 0 && openSessions.add(sid)) {
            ctx.sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            })
            _state.update { it.copy(eqSessionCount = openSessions.size) }
        }
    }

    private fun buildDeck(ctx: Context, proc: BassSwapAudioProcessor): ExoPlayer {
        val rf = object : DefaultRenderersFactory(ctx) {
            override fun buildAudioSink(c: Context, f: Boolean, p: Boolean): AudioSink =
                DefaultAudioSink.Builder(c).setAudioProcessors(arrayOf(proc)).build()
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()
        return ExoPlayer.Builder(ctx, rf).build().apply {
            setAudioAttributes(attrs, false)
            addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(sid: Int) {
                    if (sid > 0 && openSessions.add(sid)) {
                        ctx.sendBroadcast(Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                            putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                            putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                            putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
                        })
                        _state.update { it.copy(eqSessionCount = openSessions.size) }
                    }
                }
            })
        }
    }

    fun loadLibrary(ctx: Context) {
        init(ctx)
        scope.launch {
            _state.update { it.copy(status = "Сканирую SpotifyFLAC...") }
            val list = withContext(Dispatchers.IO) { TrackRepository.scanTracks(ctx) }
            tracks = list
            val idxCnt = list.count { it.bpm > 0f }
            val nextT = TrackRepository.pickNext(_state.value.current, tracks, recent.toSet(), false)
            _state.update {
                it.copy(
                    tracksCount = list.size, indexedCount = idxCnt,
                    next = it.next ?: nextT,
                    status = if (list.isEmpty()) "Треки не найдены — проверь доступ к аудио"
                    else "Готово: ${list.size} треков" + if (idxCnt > 0) " (BPM: $idxCnt)" else ""
                )
            }
            onStateChanged?.invoke()
        }
    }

    private fun lufsGain(t: Track): Float =
        10f.pow(((-14f - t.lufs).coerceIn(-8f, 4f)) / 20f).coerceIn(0.35f, 1.0f)

    fun setMode(mode: OutputMode) {
        if (mode == OutputMode.POWERAMP) pause()
        _state.update { it.copy(mode = mode, status = if (mode == OutputMode.MIXER) "Режим: Встроенный DJ-микшер" else "Режим: Внешний Poweramp") }
    }

    fun setCrossfade(sec: Float) = _state.update { it.copy(crossfadeSec = sec.coerceIn(4f, 14f)) }
    fun setBassSwap(enabled: Boolean) = _state.update { it.copy(bassSwap = enabled) }

    fun togglePlay(ctx: Context) {
        init(ctx)
        if (tracks.isEmpty()) { loadLibrary(ctx); return }
        val st = _state.value
        if (st.mode == OutputMode.POWERAMP) {
            val t = st.current ?: TrackRepository.pickNext(null, tracks, recent.toSet(), false) ?: return
            sendToPoweramp(ctx, t, false); return
        }
        if (st.current == null) {
            val first = st.next ?: TrackRepository.pickNext(null, tracks, recent.toSet(), false) ?: return
            startDirect(first)
            return
        }
        val d = activeDeck() ?: return
        if (st.isPlaying) {
            d.pause(); spareDeck()?.pause()
            _state.update { it.copy(isPlaying = false, status = "Пауза") }
        } else {
            d.play()
            _state.update { it.copy(isPlaying = true, status = "В эфире") }
        }
        onStateChanged?.invoke()
    }

    fun pause() {
        mixJob?.cancel()
        deckA?.pause(); deckB?.pause()
        _state.update { it.copy(isPlaying = false, isMixing = false, mixProgress = 0f) }
        onStateChanged?.invoke()
    }

    private fun remember(id: Long) {
        recent.addLast(id)
        while (recent.size > 40) recent.removeFirst()
    }

    fun seekTo(ms: Long) {
        val st = _state.value
        if (st.mode != OutputMode.MIXER || st.isMixing) return
        val d = activeDeck() ?: return
        val clamped = ms.coerceIn(0L, st.durationMs.coerceAtLeast(1L))
        d.seekTo(clamped)
        _state.update { it.copy(positionMs = clamped) }
    }

    fun previous() {
        val st = _state.value
        if (st.mode == OutputMode.POWERAMP) return
        if (st.positionMs > 3500L && !st.isMixing) { seekTo(0L); return }
        val prev = history.removeLastOrNull() ?: run { seekTo(0L); return }
        startDirect(prev, saveHistory = false)
    }

    private fun startDirect(t: Track, saveHistory: Boolean = true) {
        if (saveHistory) _state.value.current?.let { history.addLast(it); if (history.size > 30) history.removeFirst() }
        mixJob?.cancel()
        spareDeck()?.stop()
        val d = activeDeck() ?: return
        activeProc().bassGain = 1f
        d.setPlaybackParameters(PlaybackParameters.DEFAULT)
        d.volume = lufsGain(t)
        d.setMediaItem(MediaItem.fromUri(t.uri))
        d.prepare()
        if (t.cueInMs > 1000L && t.cueInMs < t.durationMs - 15000L) d.seekTo(t.cueInMs)
        d.play()
        appCtx?.let { broadcastEq(it, d.audioSessionId) }
        remember(t.id)
        val nxt = TrackRepository.pickNext(t, tracks, recent.toSet(), false)
        _state.update { it.copy(current = t, next = nxt, isPlaying = true, isMixing = false, mixProgress = 0f, durationMs = t.durationMs, status = "В эфире") }
        onStateChanged?.invoke()
    }

    fun mixNow(vibeShift: Boolean = false) {
        val ctx = appCtx ?: return
        if (tracks.isEmpty()) return
        val st = _state.value
        val cur = st.current
        val target = (if (vibeShift) TrackRepository.pickNext(cur, tracks, recent.toSet(), true) else st.next)
            ?: TrackRepository.pickNext(cur, tracks, recent.toSet(), vibeShift) ?: return

        if (st.mode == OutputMode.POWERAMP) { sendToPoweramp(ctx, target, vibeShift); return }
        if (cur == null || !st.isPlaying) { startDirect(target); return }
        if (st.isMixing) return

        mixJob = scope.launch {
            val outD = activeDeck() ?: return@launch
            val inD = spareDeck() ?: return@launch
            val outP = activeProc()
            val inP = spareProc()
            val outBase = lufsGain(cur)
            val inBase = lufsGain(target)
            val useBass = _state.value.bassSwap
            val fadeMs = (_state.value.crossfadeSec * 1000f).toLong().coerceAtLeast(3000L)

            inP.bassGain = if (useBass) 0f else 1f
            inD.volume = 0f
            val matchSpeed = if (cur.bpm > 0f && target.bpm > 0f && (cur.bpm / target.bpm) in 0.94f..1.06f) (cur.bpm / target.bpm) else 1f
            inD.setPlaybackParameters(PlaybackParameters(matchSpeed))
            inD.setMediaItem(MediaItem.fromUri(target.uri))
            inD.prepare()
            if (target.cueInMs > 1000L && target.cueInMs < target.durationMs - 15000L) inD.seekTo(target.cueInMs)
            inD.play()
            broadcastEq(ctx, inD.audioSessionId)

            val tag = if (vibeShift) "✨ Меняю вайб → ${target.title}" else "🎛 Свожу → ${target.title}"
            _state.update { it.copy(isMixing = true, mixProgress = 0f, next = target, status = tag) }

            val steps = (fadeMs / 50L).coerceAtLeast(20L)
            for (i in 1..steps) {
                delay(50L)
                val p = i.toFloat() / steps.toFloat()
                outD.volume = (cos(p * PI / 2.0).toFloat() * outBase).coerceIn(0f, 1f)
                inD.volume = (sin(p * PI / 2.0).toFloat() * inBase).coerceIn(0f, 1f)
                if (useBass) {
                    outP.bassGain = (1f - ((p - 0.30f) / 0.25f)).coerceIn(0f, 1f)
                    inP.bassGain = ((p - 0.45f) / 0.25f).coerceIn(0f, 1f)
                }
                _state.update { it.copy(mixProgress = p) }
            }

            outD.stop(); outP.bassGain = 1f; inP.bassGain = 1f; inD.volume = inBase
            activeIsA = !activeIsA
            history.addLast(cur); if (history.size > 30) history.removeFirst()
            remember(target.id)
            val nxt = TrackRepository.pickNext(target, tracks, recent.toSet(), false)
            _state.update { it.copy(current = target, next = nxt, isMixing = false, mixProgress = 0f, durationMs = target.durationMs, status = "В эфире") }
            onStateChanged?.invoke()

            if (abs(matchSpeed - 1f) > 0.005f) {
                for (k in 1..20) {
                    delay(200L)
                    val sp = matchSpeed + (1f - matchSpeed) * (k / 20f)
                    inD.setPlaybackParameters(PlaybackParameters(sp))
                }
            }
        }
    }

    private fun sendToPoweramp(ctx: Context, track: Track, vibeShift: Boolean) {
        remember(track.id)
        val nxt = TrackRepository.pickNext(track, tracks, recent.toSet(), false)
        var ok = false
        try {
            val svc = Intent("com.maxmpz.audioplayer.API_COMMAND").apply {
                component = ComponentName("com.maxmpz.audioplayer", "com.maxmpz.audioplayer.player.PlayerService")
                putExtra("cmd", 20); data = track.uri
            }
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(svc) else ctx.startService(svc)
            ok = true
        } catch (_: Exception) {}
        if (!ok) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(track.uri, "audio/*")
                    setPackage("com.maxmpz.audioplayer")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                })
                ok = true
            } catch (_: Exception) {}
        }
        _state.update {
            it.copy(
                current = track, next = nxt, isPlaying = ok,
                status = if (ok) (if (vibeShift) "⚡ Poweramp: новый вайб" else "⚡ Передано в Poweramp")
                else "Не удалось открыть Poweramp"
            )
        }
        onStateChanged?.invoke()
    }

    private fun startTicker() {
        tickerJob = scope.launch {
            while (isActive) {
                delay(400L)
                val st = _state.value
                if (st.mode == OutputMode.MIXER && st.isPlaying) {
                    val d = activeDeck() ?: continue
                    val pos = d.currentPosition.coerceAtLeast(0L)
                    val dur = d.duration.takeIf { it > 0L } ?: (st.current?.durationMs ?: 0L)
                    _state.update { it.copy(positionMs = pos, durationMs = dur) }
                    val cueOut = st.current?.cueOutMs?.takeIf { it > 15000L && it < dur } ?: dur
                    val trigger = (cueOut - (st.crossfadeSec * 1000L).toLong()).coerceAtLeast(5000L)
                    if (!st.isMixing && dur > 15000L && pos >= trigger) mixNow(false)
                }
            }
        }
    }

    fun release() {
        mixJob?.cancel(); tickerJob?.cancel(); tickerJob = null
        val ctx = appCtx
        if (ctx != null) {
            openSessions.forEach { sid ->
                ctx.sendBroadcast(Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                    putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                    putExtra(AudioEffect.EXTRA_PACKAGE_NAME, ctx.packageName)
                })
            }
            openSessions.clear()
        }
        deckA?.release(); deckB?.release(); deckA = null; deckB = null
        _state.update { it.copy(isPlaying = false, isMixing = false) }
    }
}
