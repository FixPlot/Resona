package com.aidj.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.BufferedInputStream

@Immutable
data class KaraokeUiState(
    val trackId: Long = -1L,
    val isActive: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Float = 0f,
    val vocalLevel: Float = 0.15f,
    val model: String = "",
    val error: String? = null
)

data class DjStemWindow(
    val trackId: Long,
    val startMs: Long,
    val endMs: Long,
    val sampleRate: Int,
    val pcmStereo16: ShortArray
)

object StemPlaybackController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(KaraokeUiState())
    val state = _state.asStateFlow()

    private var karaokeJob: Job? = null
    private var djPrewarmJob: Job? = null
    @Volatile private var djPrewarmKey: String = ""
    @Volatile private var preparedDjWindow: DjStemWindow? = null

    fun toggleKaraoke(ctx: Context, track: Track) {
        val cur = _state.value
        if (cur.trackId == track.id && (cur.isActive || cur.isLoading)) {
            disableKaraoke(restoreOriginal = cur.isActive)
            return
        }
        startKaraoke(ctx, track)
    }

    fun startKaraoke(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        if (PluginManager.findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT) == null) {
            val en = AppStrings.current().isEn
            AppToast.show(if (en) "Install Resona Stem Engine first" else "Сначала установи Resona Stem Engine", isError = true)
            return
        }
        clearDjWindow()
        karaokeJob?.cancel()
        val keepLevel = _state.value.vocalLevel.coerceIn(0f, 1f)
        val model = PluginManager.getStemModel()
        _state.value = KaraokeUiState(
            trackId = track.id, isActive = false, isLoading = true,
            progress = 0.02f, vocalLevel = keepLevel, model = model
        )
        karaokeJob = scope.launch {
            val res = PluginManager.requestStemSeparation(
                ctx = app, track = track, model = model,
                wantVocals = true, wantInst = true, vocalsOnly16k = false
            ) { p ->
                _state.update { if (it.trackId == track.id && it.isLoading) it.copy(progress = p) else it }
            }
            val ok = res?.getOrNull()
            if (ok?.instUri != null && ok.vocalsUri != null) {
                if (!isActive || _state.value.trackId != track.id) return@launch
                val vocLvl = _state.value.vocalLevel
                _state.update {
                    it.copy(isActive = true, isLoading = false, progress = 1f, model = ok.model, error = null)
                }
                withContext(Dispatchers.Main) {
                    DjEngine.activateKaraokeStems(track.id, ok.instUri, ok.vocalsUri, vocLvl)
                }
            } else {
                val err = res?.exceptionOrNull()?.message ?: "Stem Engine unavailable"
                _state.update {
                    if (it.trackId == track.id) it.copy(isActive = false, isLoading = false, progress = 0f, error = err) else it
                }
                withContext(Dispatchers.Main) {
                    val en = AppStrings.current().isEn
                    AppToast.show(if (en) "Karaoke failed: $err" else "Ошибка караоке: $err", isError = true)
                }
            }
        }
    }

    fun setVocalLevel(level: Float) {
        val clamped = level.coerceIn(0f, 1f)
        _state.update { it.copy(vocalLevel = clamped) }
        DjEngine.setKaraokeVocalLevel(clamped)
    }

    fun disableKaraoke(restoreOriginal: Boolean = true) {
        karaokeJob?.cancel(); karaokeJob = null
        val keepLvl = _state.value.vocalLevel
        _state.value = KaraokeUiState(vocalLevel = keepLvl)
        DjEngine.deactivateKaraoke(restoreOriginal)
    }

    fun onTrackChanged() {
        karaokeJob?.cancel(); karaokeJob = null
        val keepLvl = _state.value.vocalLevel
        if (_state.value.isActive || _state.value.isLoading) {
            _state.value = KaraokeUiState(vocalLevel = keepLvl)
        }
        clearDjWindow()
    }

    fun prewarmDjOutro(ctx: Context, track: Track, exitMs: Long, fadeSec: Float) {
        if (PluginManager.findActivePlugin(ResonaPluginContract.CAP_STEM_SPLIT) == null) return
        if (!PluginManager.isUseStemsForDj()) return
        if (_state.value.isActive || _state.value.isLoading) return
        val dur = track.durationMs.takeIf { it > 15_000L } ?: return
        val fadeMs = (fadeSec * 1000f).toLong().coerceIn(4_000L, 14_000L)
        val startMs = (exitMs - fadeMs - 3_500L).coerceAtLeast(0L)
        val endMs = (exitMs + 3_000L).coerceAtMost(dur)
        if (endMs - startMs < 5_000L || endMs - startMs > 26_000L) return

        val key = "${track.id}_${startMs / 1000L}_${endMs / 1000L}"
        if (djPrewarmKey == key) return
        if (preparedDjWindow?.trackId == track.id) return
        djPrewarmKey = key
        djPrewarmJob?.cancel()
        val app = ctx.applicationContext
        djPrewarmJob = scope.launch {
            val res = PluginManager.requestStemSeparation(
                ctx = app, track = track, model = "fast",
                startMs = startMs, endMs = endMs,
                wantVocals = false, wantInst = true, vocalsOnly16k = false
            )
            val instUri = res?.getOrNull()?.instUri ?: return@launch
            if (!isActive || djPrewarmKey != key) return@launch
            val decoded = runCatching { readStereo16Wav(app, instUri) }.getOrNull() ?: return@launch
            if (!isActive || djPrewarmKey != key) return@launch
            preparedDjWindow = DjStemWindow(
                trackId = track.id, startMs = startMs, endMs = endMs,
                sampleRate = decoded.first, pcmStereo16 = decoded.second
            )
        }
    }

    fun consumeDjWindow(trackId: Long, posMs: Long): DjStemWindow? {
        val w = preparedDjWindow ?: return null
        if (w.trackId != trackId) return null
        if (posMs < w.startMs - 4_000L || posMs > w.endMs - 1_500L) return null
        preparedDjWindow = null
        return w
    }

    fun clearDjWindow() {
        djPrewarmJob?.cancel(); djPrewarmJob = null
        djPrewarmKey = ""
        preparedDjWindow = null
    }

    private fun readStereo16Wav(ctx: Context, uri: Uri): Pair<Int, ShortArray>? {
        val raw = ctx.contentResolver.openInputStream(uri)?.use { BufferedInputStream(it, 32768).readBytes() }
            ?: return null
        if (raw.size < 44) return null
        fun u16(o: Int): Int = (raw[o].toInt() and 0xFF) or ((raw[o + 1].toInt() and 0xFF) shl 8)
        fun u32(o: Int): Int = u16(o) or (u16(o + 2) shl 16)
        if (raw[0] != 'R'.code.toByte() || raw[1] != 'I'.code.toByte() ||
            raw[8] != 'W'.code.toByte() || raw[9] != 'A'.code.toByte()
        ) return null
        var off = 12
        var sr = 44100; var ch = 2; var bps = 16
        var dataOff = -1; var dataLen = 0
        while (off + 8 <= raw.size) {
            val id = String(raw, off, 4, Charsets.US_ASCII)
            val sz = u32(off + 4).coerceAtLeast(0)
            val body = off + 8
            if (id == "fmt " && body + 16 <= raw.size) {
                ch = u16(body + 2); sr = u32(body + 4); bps = u16(body + 14)
            } else if (id == "data") {
                dataOff = body; dataLen = minOf(sz, raw.size - body); break
            }
            off = body + sz + (sz and 1)
        }
        if (dataOff < 0 || ch != 2 || bps != 16 || dataLen < 4096) return null
        val samples = dataLen / 2
        val out = ShortArray(samples)
        var p = dataOff
        for (i in 0 until samples) {
            val lo = raw[p].toInt() and 0xFF
            val hi = raw[p + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
            p += 2
        }
        return sr to out
    }
}
