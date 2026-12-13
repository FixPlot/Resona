package com.aidj.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File

enum class DjDiscoveryMode { BALANCED, FRESH, FAVORITES }

@Immutable
data class TrackPlayStat(
    val playCount: Int = 0,
    val lastPlayedMs: Long = 0L,
    val lastSkippedMs: Long = 0L
)

object PlaybackStatsStore {
    private val _stats = MutableStateFlow(emptyMap<Long, TrackPlayStat>())
    val stats = _stats.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appCtx: Context? = null
    private var saveJob: Job? = null
    private val statsLock = Any()
    private val fileLock = Any()
    private val loadedDeferred = CompletableDeferred<Unit>()
    private var replacedInMem = false
    @Volatile private var statsRev = 0
    @Volatile private var cachedTop100Rev = -1
    @Volatile private var cachedTop100Ranks: Map<Long, Int> = emptyMap()
    private data class SkippedVibe(val tsMs: Long, val genre: String, val energy: Float)
    private val sessionSkippedArtists = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val sessionSkippedGenres = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Int>>()
    private val sessionSkippedVibes = java.util.concurrent.CopyOnWriteArrayList<SkippedVibe>()

    @Volatile private var sessionTrackId = -1L
    private var sessionListenedMs = 0L
    private var lastTickRtMs = 0L
    private var lastTrackPosMs = 0L
    private var markedRecent = false
    private var countedPlay = false
    private var sessionEventTsMs = 0L

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        LocalStatsStore.init(app)
        scope.launch {
            try {
                val loaded = loadFile(app)
                if (loaded.isNotEmpty()) {
                    synchronized(statsLock) {
                        if (!replacedInMem) {
                            val merged = HashMap(loaded)
                            _stats.value.forEach { (id, cur) ->
                                val prev = merged[id]
                                merged[id] = if (prev == null) cur else TrackPlayStat(
                                    playCount = maxOf(prev.playCount, cur.playCount),
                                    lastPlayedMs = maxOf(prev.lastPlayedMs, cur.lastPlayedMs),
                                    lastSkippedMs = maxOf(prev.lastSkippedMs, cur.lastSkippedMs)
                                )
                            }
                            _stats.value = merged
                            statsRev++
                        }
                    }
                }
            } finally {
                loadedDeferred.complete(Unit)
            }
        }
    }

    fun onTrackStateChanged(track: Track?, isPlaying: Boolean) {
        if (track == null || track.isRadio) {
            if (countedPlay && sessionEventTsMs > 0L && sessionTrackId > 0L) {
                LocalStatsStore.updateEventDuration(sessionEventTsMs, sessionTrackId, sessionListenedMs)
            }
            lastTickRtMs = 0L
            return
        }
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != sessionTrackId) {
            if (countedPlay && sessionEventTsMs > 0L && sessionTrackId > 0L) {
                LocalStatsStore.updateEventDuration(sessionEventTsMs, sessionTrackId, sessionListenedMs)
            }
            sessionTrackId = track.id
            sessionListenedMs = 0L
            lastTrackPosMs = 0L
            markedRecent = false
            countedPlay = false
            sessionEventTsMs = 0L
            lastTickRtMs = if (isPlaying) nowRt else 0L
        } else {
            if (!isPlaying && countedPlay && sessionEventTsMs > 0L) {
                LocalStatsStore.updateEventDuration(sessionEventTsMs, sessionTrackId, sessionListenedMs)
            }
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
            if (sessionEventTsMs > 0L) {
                LocalStatsStore.updateEventDuration(sessionEventTsMs, track.id, sessionListenedMs)
                sessionEventTsMs = 0L
            }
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
            if (!track.isRemoteJam) updateStat(track.id, incPlay = false)
        }
        val playThresh = minOf(18_000L, (effDur * 0.40).toLong()).coerceAtLeast(5000L)
        if (!countedPlay && sessionListenedMs >= playThresh) {
            countedPlay = true
            if (!track.isRemoteJam) updateStat(track.id, incPlay = true)
            sessionEventTsMs = LocalStatsStore.recordPlay(track, sessionListenedMs)
            val listenedGenre = GenreStore.genreFor(track)
            if (listenedGenre.isNotEmpty()) {
                sessionSkippedGenres.remove(listenedGenre)
                sessionSkippedVibes.removeAll { it.genre == listenedGenre }
            }
        }
    }

    fun importStats(entries: Map<Long, TrackPlayStat>, replace: Boolean) {
        val snap = synchronized(statsLock) {
            if (replace) replacedInMem = true
            val next = if (replace) HashMap(entries) else HashMap(_stats.value).apply {
                entries.forEach { (id, inc) ->
                    val prev = this[id]
                    this[id] = if (prev == null) inc else TrackPlayStat(
                        playCount = maxOf(prev.playCount, inc.playCount),
                        lastPlayedMs = maxOf(prev.lastPlayedMs, inc.lastPlayedMs),
                        lastSkippedMs = maxOf(prev.lastSkippedMs, inc.lastSkippedMs)
                    )
                }
            }
            _stats.value = next
            statsRev++
            next
        }
        scheduleSave(snap)
    }

    private fun updateStat(trackId: Long, incPlay: Boolean) {
        val now = System.currentTimeMillis()
        val snap = synchronized(statsLock) {
            val cur = _stats.value.toMutableMap()
            val prev = cur[trackId] ?: TrackPlayStat()
            cur[trackId] = prev.copy(
                playCount = if (incPlay) prev.playCount + 1 else prev.playCount,
                lastPlayedMs = now,
                lastSkippedMs = if (incPlay) 0L else prev.lastSkippedMs
            )
            _stats.value = cur
            statsRev++
            cur
        }
        scheduleSave(snap)
    }

    fun recordQuickSkip(track: Track) {
        if (track.isRadio || track.isRemoteJam) return
        val now = System.currentTimeMillis()
        val snap = synchronized(statsLock) {
            val cur = _stats.value.toMutableMap()
            val prev = cur[track.id] ?: TrackPlayStat()
            cur[track.id] = prev.copy(lastSkippedMs = now)
            _stats.value = cur
            statsRev++
            cur
        }
        val primaryArt = splitTrackArtists(track.artist).firstOrNull()?.lowercase(java.util.Locale.ROOT)
        if (!primaryArt.isNullOrBlank() && primaryArt != "unknown") {
            sessionSkippedArtists[primaryArt] = now
        }
        val skippedGenre = GenreStore.genreFor(track)
        if (skippedGenre.isNotEmpty()) {
            val prev = sessionSkippedGenres[skippedGenre]
            val cnt = if (prev != null && now - prev.first < 900_000L) (prev.second + 1).coerceAtMost(4) else 1
            sessionSkippedGenres[skippedGenre] = now to cnt
            sessionSkippedVibes.removeAll { now - it.tsMs > 900_000L }
            sessionSkippedVibes.add(SkippedVibe(now, skippedGenre, track.energy))
            while (sessionSkippedVibes.size > 12) sessionSkippedVibes.removeAt(0)
        }
        scheduleSave(snap)
    }

    private fun top100RankMap(): Map<Long, Int> {
        val rev = statsRev
        if (rev == cachedTop100Rev) return cachedTop100Ranks
        synchronized(statsLock) {
            val r2 = statsRev
            if (r2 == cachedTop100Rev) return cachedTop100Ranks
            val ranked = _stats.value.entries
                .filter { it.value.playCount > 0 }
                .sortedWith { a, b ->
                    val c = b.value.playCount.compareTo(a.value.playCount)
                    if (c != 0) c else b.value.lastPlayedMs.compareTo(a.value.lastPlayedMs)
                }
                .take(100)
            val map = HashMap<Long, Int>(ranked.size)
            ranked.forEachIndexed { idx, e -> map[e.key] = idx }
            cachedTop100Ranks = map
            cachedTop100Rev = r2
            return map
        }
    }

    fun getRecentCooldownIds(pool: List<Track>, maxFraction: Float = 0.65f): Set<Long> {
        if (pool.size <= 1) return emptySet()
        val stMap = _stats.value
        if (stMap.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        val playWindowMs = when {
            pool.size >= 150 -> 12_600_000L
            pool.size >= 60 -> 5_400_000L
            pool.size >= 25 -> 2_100_000L
            else -> 600_000L
        }
        val skipWindowMs = 86_400_000L
        val hits = ArrayList<Pair<Long, Long>>()
        for (t in pool) {
            val st = stMap[t.id] ?: continue
            val pAge = if (st.lastPlayedMs > 0L) now - st.lastPlayedMs else Long.MAX_VALUE
            val sAge = if (st.lastSkippedMs > 0L) now - st.lastSkippedMs else Long.MAX_VALUE
            val inPlay = pAge in 0L..playWindowMs
            val inSkip = sAge in 0L..skipWindowMs
            if (inPlay || inSkip) {
                val stamp = maxOf(if (inPlay) st.lastPlayedMs else 0L, if (inSkip) st.lastSkippedMs else 0L)
                hits.add(t.id to stamp)
            }
        }
        if (hits.isEmpty()) return emptySet()
        val cap = (pool.size * maxFraction).toInt().coerceAtLeast(1)
        if (hits.size <= cap) return hits.mapTo(HashSet(hits.size)) { it.first }
        return hits.sortedByDescending { it.second }.take(cap).mapTo(HashSet(cap)) { it.first }
    }

    fun getRecentlyPlayedArtists(allTracks: List<Track>, limit: Int = 10): List<String> {
        if (allTracks.isEmpty()) return emptyList()
        val stMap = _stats.value
        val cutoff = System.currentTimeMillis() - 6L * 3600_000L
        val recent = allTracks
            .mapNotNull { t -> val lp = stMap[t.id]?.lastPlayedMs ?: 0L; if (lp >= cutoff) lp to t else null }
            .sortedByDescending { it.first }
        val seen = HashSet<String>()
        val out = ArrayList<String>(limit)
        for ((_, tr) in recent) {
            val art = splitTrackArtists(tr.artist).firstOrNull()?.trim().orEmpty()
            if (art.isNotEmpty() && !art.equals("Unknown", true) && seen.add(art.lowercase(java.util.Locale.ROOT))) {
                out.add(art)
                if (out.size >= limit) break
            }
        }
        return out
    }

    fun scoreTrackRotation(
        track: Track,
        poolSize: Int,
        mode: DjDiscoveryMode,
        recentArtists: List<String>,
        ignoreTopPenalty: Boolean = false
    ): Float {
        var delta = 0f
        val now = System.currentTimeMillis()
        val st = _stats.value[track.id]
        val plays = st?.playCount ?: 0
        val lastPlayed = st?.lastPlayedMs ?: 0L
        val lastSkipped = st?.lastSkippedMs ?: 0L

        if (lastPlayed > 0L) {
            val ageMs = (now - lastPlayed).coerceAtLeast(0L)
            if (ageMs < 86_400_000L) {
                val recFrac = 1f - (ageMs.toFloat() / 86_400_000f)
                delta -= 42f * recFrac * recFrac
            }
        }
        if (lastSkipped > 0L) {
            val ageMs = (now - lastSkipped).coerceAtLeast(0L)
            if (ageMs < 86_400_000L) {
                val skipFrac = 1f - (ageMs.toFloat() / 86_400_000f)
                delta -= 68f * skipFrac
            }
        }

        val primaryArtLow = splitTrackArtists(track.artist).firstOrNull()?.lowercase(java.util.Locale.ROOT).orEmpty()
        if (primaryArtLow.isNotEmpty() && primaryArtLow != "unknown") {
            val artSkipTs = sessionSkippedArtists[primaryArtLow] ?: 0L
            if (artSkipTs > 0L && now - artSkipTs < 1_200_000L) {
                delta -= 36f * (1f - (now - artSkipTs).toFloat() / 1_200_000f)
            }
        }
        if (sessionSkippedGenres.isNotEmpty()) {
            val trGenre = GenreStore.genreFor(track)
            if (trGenre.isNotEmpty()) {
                val gEntry = sessionSkippedGenres[trGenre]
                if (gEntry != null) {
                    val age = now - gEntry.first
                    if (age in 0L..900_000L) {
                        val decay = 1f - (age.toFloat() / 900_000f)
                        val basePen = 20f + (gEntry.second - 1).coerceAtMost(3) * 14f
                        delta -= basePen * decay
                    }
                }
                var vibePen = 0f
                for (sv in sessionSkippedVibes) {
                    val age = now - sv.tsMs
                    if (age !in 0L..900_000L) continue
                    val compat = GenreStore.genreCompatibility(trGenre, sv.genre)
                    if (compat >= 0.55f && kotlin.math.abs(track.energy - sv.energy) <= 0.16f) {
                        val p = 12f * compat * (1f - age.toFloat() / 900_000f)
                        if (p > vibePen) vibePen = p
                    }
                }
                delta -= vibePen
            }
        }
        if (primaryArtLow.isNotEmpty() && primaryArtLow != "unknown") {
            if (poolSize > 6 && recentArtists.isNotEmpty()) {
                val rIdx = recentArtists.indexOfFirst { it.equals(primaryArtLow, ignoreCase = true) }
                if (rIdx >= 0) {
                    delta -= when (rIdx) {
                        0 -> 54f
                        1 -> 38f
                        2 -> 24f
                        else -> 12f
                    }
                }
            }
        }

        if (!ignoreTopPenalty) {
            val topRank = top100RankMap()[track.id] ?: -1
            val sevenDaysMs = 7L * 86_400_000L
            when (mode) {
                DjDiscoveryMode.BALANCED -> {
                    if (topRank >= 0) delta -= 14f + (1f - topRank / 100f) * 18f
                    if (plays > 0) delta -= kotlin.math.ln(1.0 + plays).toFloat() * 4.5f
                    if (plays == 0 && lastPlayed == 0L) delta += 18f
                    else if (lastPlayed in 1L..(now - sevenDaysMs)) delta += 14f
                }
                DjDiscoveryMode.FRESH -> {
                    if (topRank >= 0) delta -= 28f + (1f - topRank / 100f) * 28f
                    if (plays > 0) delta -= kotlin.math.ln(1.0 + plays).toFloat() * 8.0f
                    if (plays == 0 && lastPlayed == 0L) delta += 34f
                    else if (lastPlayed in 1L..(now - sevenDaysMs)) delta += 25f
                }
                DjDiscoveryMode.FAVORITES -> {
                    if (track.id in FavoritesStore.ids.value) delta += 22f
                    if (plays >= 2) delta += minOf(18f, kotlin.math.ln(plays.toDouble()).toFloat() * 6f)
                }
            }
        }
        return delta
    }

    fun weightedPick(scored: List<Pair<Track, Float>>, topK: Int = 8): Track? {
        if (scored.isEmpty()) return null
        val slice = if (scored.size <= topK) scored else scored.sortedByDescending { it.second }.take(topK)
        if (slice.size == 1) return slice[0].first
        val minScore = slice.minOf { it.second }
        var totalW = 0.0
        val weights = DoubleArray(slice.size) { i ->
            val base = (slice[i].second - minScore + 8f).coerceAtLeast(1f).toDouble()
            val w = base * kotlin.math.sqrt(base)
            totalW += w
            w
        }
        if (totalW <= 0.0) return slice.random().first
        var r = Math.random() * totalW
        for (i in slice.indices) {
            r -= weights[i]
            if (r <= 0.0) return slice[i].first
        }
        return slice.last().first
    }

    private fun writeStatsFileNow(app: Context, latest: Map<Long, TrackPlayStat>) {
        synchronized(fileLock) {
            runCatching {
                val root = JSONObject()
                latest.forEach { (id, st) ->
                    root.put(id.toString(), JSONObject().put("c", st.playCount).put("t", st.lastPlayedMs).put("s", st.lastSkippedMs))
                }
                val f = File(app.filesDir, "playback_stats.json")
                val tmp = File(app.filesDir, "playback_stats.json.tmp")
                tmp.writeText(root.toString())
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }

    fun flushNow() {
        val app = appCtx ?: return
        synchronized(statsLock) {
            val hadPending = saveJob?.isActive == true
            saveJob?.cancel(); saveJob = null
            if (!hadPending) return
        }
        scope.launch {
            loadedDeferred.await()
            val latest = synchronized(statsLock) { HashMap(_stats.value) }
            writeStatsFileNow(app, latest)
        }
    }

    private fun scheduleSave(@Suppress("UNUSED_PARAMETER") snap: Map<Long, TrackPlayStat>) {
        val app = appCtx ?: return
        synchronized(statsLock) {
            saveJob?.cancel()
            saveJob = scope.launch {
                loadedDeferred.await()
                delay(1200L)
                val latest = synchronized(statsLock) { HashMap(_stats.value) }
                writeStatsFileNow(app, latest)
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
            map[id] = TrackPlayStat(o.optInt("c", 0), o.optLong("t", 0L), o.optLong("s", 0L))
        }
        map
    }.getOrDefault(emptyMap())
}
