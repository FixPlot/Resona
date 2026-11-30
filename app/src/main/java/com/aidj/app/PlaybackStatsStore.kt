package com.aidj.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

@Immutable
data class TrackPlayStat(
    val playCount: Int = 0,
    val lastPlayedMs: Long = 0L
)

object PlaybackStatsStore {
    private val _stats = MutableStateFlow(emptyMap<Long, TrackPlayStat>())
    val stats = _stats.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appCtx: Context? = null
    private var saveJob: Job? = null

    @Volatile private var sessionTrackId = -1L
    private var sessionListenedMs = 0L
    private var lastTickRtMs = 0L
    private var lastTrackPosMs = 0L
    private var markedRecent = false
    private var countedPlay = false

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            val loaded = loadFile(app)
            if (loaded.isNotEmpty()) _stats.value = loaded
        }
    }

    fun onTrackStateChanged(track: Track?, isPlaying: Boolean) {
        if (track == null || track.isRadio) { lastTickRtMs = 0L; return }
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != sessionTrackId) {
            sessionTrackId = track.id
            sessionListenedMs = 0L
            lastTrackPosMs = 0L
            markedRecent = false
            countedPlay = false
            lastTickRtMs = if (isPlaying) nowRt else 0L
        } else {
            lastTickRtMs = if (isPlaying) nowRt else 0L
        }
    }

    fun onPlaybackTick(track: Track?, posMs: Long, durMs: Long) {
        if (track == null || track.isRadio) return
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != sessionTrackId) {
            onTrackStateChanged(track, isPlaying = true)
            lastTrackPosMs = posMs
            return
        }
        if (countedPlay && lastTrackPosMs > 15_000L && posMs < 5_000L) {
            sessionListenedMs = 0L
            markedRecent = false
            countedPlay = false
        }
        val posDelta = posMs - lastTrackPosMs
        lastTrackPosMs = posMs
        if (lastTickRtMs > 0L && posDelta in 1L..2500L) {
            val dt = (nowRt - lastTickRtMs).coerceIn(0L, 1500L)
            sessionListenedMs += minOf(dt, posDelta + 150L)
        }
        lastTickRtMs = nowRt

        val effDur = durMs.takeIf { it > 0L } ?: track.durationMs
        if (!markedRecent && sessionListenedMs >= 3000L) {
            markedRecent = true
            updateStat(track.id, incPlay = false)
        }
        val playThresh = minOf(18_000L, (effDur * 0.40).toLong()).coerceAtLeast(5000L)
        if (!countedPlay && sessionListenedMs >= playThresh) {
            countedPlay = true
            updateStat(track.id, incPlay = true)
        }
    }

    private fun updateStat(trackId: Long, incPlay: Boolean) {
        val now = System.currentTimeMillis()
        val cur = _stats.value.toMutableMap()
        val prev = cur[trackId] ?: TrackPlayStat()
        cur[trackId] = TrackPlayStat(
            playCount = if (incPlay) prev.playCount + 1 else prev.playCount,
            lastPlayedMs = now
        )
        _stats.value = cur
        scheduleSave(cur)
    }

    private fun scheduleSave(snap: Map<Long, TrackPlayStat>) {
        val app = appCtx ?: return
        saveJob?.cancel()
        saveJob = scope.launch {
            delay(1200L)
            runCatching {
                val root = JSONObject()
                snap.forEach { (id, st) ->
                    root.put(id.toString(), JSONObject().put("c", st.playCount).put("t", st.lastPlayedMs))
                }
                val f = File(app.filesDir, "playback_stats.json")
                val tmp = File(app.filesDir, "playback_stats.json.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }

    private fun loadFile(ctx: Context): Map<Long, TrackPlayStat> = runCatching {
        val f = File(ctx.filesDir, "playback_stats.json")
        if (!f.exists() || f.length() < 4L) return emptyMap()
        val root = JSONObject(f.readText())
        val map = HashMap<Long, TrackPlayStat>(root.length())
        val keys = root.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = k.toLongOrNull() ?: continue
            val o = root.optJSONObject(k) ?: continue
            map[id] = TrackPlayStat(o.optInt("c", 0), o.optLong("t", 0L))
        }
        map
    }.getOrDefault(emptyMap())
}
