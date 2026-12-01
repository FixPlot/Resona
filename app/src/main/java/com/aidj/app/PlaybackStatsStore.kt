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

    fun importStats(entries: Map<Long, TrackPlayStat>, replace: Boolean) {
        val next = if (replace) HashMap(entries) else HashMap(_stats.value).apply {
            entries.forEach { (id, inc) ->
                val prev = this[id]
                this[id] = if (prev == null) inc else TrackPlayStat(
                    playCount = maxOf(prev.playCount, inc.playCount),
                    lastPlayedMs = maxOf(prev.lastPlayedMs, inc.lastPlayedMs)
                )
            }
        }
        _stats.value = next
        scheduleSave(next)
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

    fun buildAiContextPrompt(allTracks: List<Track>, current: Track?, next: Track?): String {
        if (allTracks.isEmpty()) return ""
        val stMap = _stats.value
        val favIds = FavoritesStore.ids.value
        val nowMs = System.currentTimeMillis()
        val sevenDaysAgoMs = nowMs - 7L * 86400_000L
        val sb = StringBuilder()

        val recent = allTracks.filter { it.id != current?.id && (stMap[it.id]?.lastPlayedMs ?: 0L) > 0L }
            .sortedByDescending { stMap[it.id]?.lastPlayedMs ?: 0L }
            .take(8)
        if (recent.isNotEmpty()) {
            sb.append("Недавно слушали в этом плеере: ")
            sb.appendLine(recent.joinToString("; ") { "${it.artist} — ${it.title}" })
        }

        val topPlayed = allTracks.filter { (stMap[it.id]?.playCount ?: 0) > 0 }
            .sortedWith(compareByDescending<Track> { stMap[it.id]?.playCount ?: 0 }.thenByDescending { stMap[it.id]?.lastPlayedMs ?: 0L })
            .take(8)
        if (topPlayed.isNotEmpty()) {
            sb.append("Локальный топ в плеере: ")
            sb.appendLine(topPlayed.joinToString("; ") { "${it.artist} — ${it.title} (${stMap[it.id]?.playCount ?: 0}x)" })
        }

        val favs = allTracks.filter { it.id in favIds }.take(8)
        if (favs.isNotEmpty()) {
            sb.append("Избранное в плеере (сердечко): ")
            sb.appendLine(favs.joinToString("; ") { "${it.artist} — ${it.title}" })
        }

        val forgotten = allTracks.filter { val lp = stMap[it.id]?.lastPlayedMs ?: 0L; lp in 1L..sevenDaysAgoMs }
            .sortedBy { stMap[it.id]?.lastPlayedMs ?: Long.MAX_VALUE }
            .take(6)
        if (forgotten.isNotEmpty()) {
            sb.append("Забытые треки (>7 дн. не включались): ")
            sb.appendLine(forgotten.joinToString("; ") { "${it.artist} — ${it.title}" })
        }

        val dates = allTracks.mapNotNull { it.dateAddedSec.takeIf { d -> d > 0L } }
        val hasDateSpread = dates.size >= 2 && ((dates.maxOrNull() ?: 0L) - (dates.minOrNull() ?: 0L) > 86400L)
        if (hasDateSpread) {
            val newest = allTracks.filter { it.dateAddedSec > 0L }
                .sortedByDescending { it.dateAddedSec }
                .take(6)
            if (newest.isNotEmpty()) {
                sb.append("Свежедобавленные в библиотеку: ")
                sb.appendLine(newest.joinToString("; ") { "${it.artist} — ${it.title}" })
            }
        }

        val unplayed = allTracks.filter { (stMap[it.id]?.playCount ?: 0) == 0 && (stMap[it.id]?.lastPlayedMs ?: 0L) == 0L }
        if (unplayed.isNotEmpty()) {
            sb.appendLine("Ещё не прослушано в плеере: ${unplayed.size} из ${allTracks.size} треков.")
        }

        val newestIds = if (hasDateSpread) {
            allTracks.filter { it.dateAddedSec > 0L }.sortedByDescending { it.dateAddedSec }.take(25).mapTo(HashSet()) { it.id }
        } else emptySet()

        listOf("Текущий трек" to current, "Следующий трек" to next).forEach { (label, tr) ->
            if (tr != null && !tr.isRadio) {
                val ps = stMap[tr.id]
                val notes = ArrayList<String>()
                if (tr.id in favIds) notes.add("в избранном в плеере")
                when {
                    ps == null || (ps.playCount == 0 && ps.lastPlayedMs == 0L) -> notes.add("ещё ни разу не играл в этом плеере")
                    ps.lastPlayedMs in 1L..sevenDaysAgoMs -> {
                        val days = ((nowMs - ps.lastPlayedMs) / 86400_000L).coerceAtLeast(7L)
                        notes.add("забытый трек — не включался $days дн.")
                    }
                    ps.playCount >= 3 -> notes.add("в локальном топе (${ps.playCount} просл.)")
                }
                if (tr.id in newestIds) notes.add("недавно добавлен в библиотеку")
                if (notes.isNotEmpty()) sb.appendLine("Плеер ($label — ${tr.artist} — ${tr.title}): ${notes.joinToString(", ")}.")
            }
        }
        return sb.toString().trim()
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
