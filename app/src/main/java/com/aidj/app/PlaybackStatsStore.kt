package com.aidj.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

enum class DjDiscoveryMode { BALANCED, FRESH, FAVORITES }

@Immutable
data class TrackPlayStat(
    val playCount: Int = 0,
    val lastPlayedMs: Long = 0L,
    val lastSkippedMs: Long = 0L,
    val completedCount: Int = 0,
    val manualPickCount: Int = 0,
    val skipCount: Int = 0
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
    private data class SessionSignal(
        val tsMs: Long,
        val genre: String,
        val bpm: Float,
        val energy: Float,
        val artistLow: String,
        val polarity: Float // >0 positive (manual/replay/complete), <0 negative (skip)
    )
    private data class DaypartProfile(
        val bucket: Int,
        val eventsSize: Int,
        val builtAtMs: Long,
        val confidence: Float,
        val topGenre: String,
        val genreShare: Map<String, Float>,
        val artistShare: Map<String, Float>,
        val avgBpm: Float
    )
    private val sessionSkippedArtists = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val sessionSkippedGenres = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Int>>()
    private val sessionSignals = java.util.concurrent.CopyOnWriteArrayList<SessionSignal>()
    @Volatile private var cachedDaypart: DaypartProfile? = null

    @Volatile private var sessionTrackId = -1L
    private var sessionListenedMs = 0L
    private var lastTickRtMs = 0L
    private var lastTrackPosMs = 0L
    private var markedRecent = false
    private var countedPlay = false
    private var countedComplete = false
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
                                    lastSkippedMs = maxOf(prev.lastSkippedMs, cur.lastSkippedMs),
                                    completedCount = maxOf(prev.completedCount, cur.completedCount),
                                    manualPickCount = maxOf(prev.manualPickCount, cur.manualPickCount),
                                    skipCount = maxOf(prev.skipCount, cur.skipCount)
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
            countedComplete = false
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
            if (lastTrackPosMs > 25_000L) recordReplay(track)
            if (sessionEventTsMs > 0L) {
                LocalStatsStore.updateEventDuration(sessionEventTsMs, track.id, sessionListenedMs)
                sessionEventTsMs = 0L
            }
            sessionListenedMs = 0L
            markedRecent = false
            countedPlay = false
            countedComplete = false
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
                sessionSignals.removeAll { it.polarity < 0f && it.genre == listenedGenre }
            }
        }
        val completeThresh = if (effDur >= 25_000L) {
            minOf((effDur * 0.78).toLong(), effDur - 8_000L).coerceAtLeast(22_000L)
        } else (effDur * 0.80).toLong().coerceAtLeast(10_000L)
        if (!countedComplete && effDur > 12_000L && sessionListenedMs >= completeThresh) {
            countedComplete = true
            if (!track.isRemoteJam) updateStat(track.id, incPlay = false, incComplete = true)
            pushSessionSignal(track, polarity = 1.0f)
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
                        lastSkippedMs = maxOf(prev.lastSkippedMs, inc.lastSkippedMs),
                        completedCount = maxOf(prev.completedCount, inc.completedCount),
                        manualPickCount = maxOf(prev.manualPickCount, inc.manualPickCount),
                        skipCount = maxOf(prev.skipCount, inc.skipCount)
                    )
                }
            }
            _stats.value = next
            statsRev++
            next
        }
        scheduleSave(snap)
    }

    private fun updateStat(
        trackId: Long,
        incPlay: Boolean,
        incComplete: Boolean = false,
        incManual: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val snap = synchronized(statsLock) {
            val cur = _stats.value.toMutableMap()
            val prev = cur[trackId] ?: TrackPlayStat()
            cur[trackId] = prev.copy(
                playCount = if (incPlay) prev.playCount + 1 else prev.playCount,
                lastPlayedMs = now,
                lastSkippedMs = if (incPlay || incManual) 0L else prev.lastSkippedMs,
                completedCount = if (incComplete) prev.completedCount + 1 else prev.completedCount,
                manualPickCount = if (incManual) prev.manualPickCount + 1 else prev.manualPickCount
            )
            _stats.value = cur
            statsRev++
            cur
        }
        scheduleSave(snap)
    }

    private fun pushSessionSignal(track: Track, polarity: Float) {
        val now = System.currentTimeMillis()
        val g = GenreStore.genreFor(track)
        val art = splitTrackArtists(track.artist).firstOrNull()?.lowercase(Locale.ROOT).orEmpty().takeUnless { it == "unknown" }.orEmpty()
        sessionSignals.removeAll { now - it.tsMs > 2_400_000L }
        sessionSignals.add(SessionSignal(now, g, track.bpm, track.energy, art, polarity))
        while (sessionSignals.size > 16) sessionSignals.removeAt(0)
    }

    fun recordManualPick(track: Track) {
        if (track.isRadio || track.isRemoteJam) return
        val g = GenreStore.genreFor(track)
        val art = splitTrackArtists(track.artist).firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
        if (g.isNotEmpty()) {
            sessionSkippedGenres.remove(g)
            sessionSignals.removeAll { it.polarity < 0f && it.genre == g }
        }
        if (art.isNotEmpty() && art != "unknown") {
            sessionSkippedArtists.remove(art)
            sessionSignals.removeAll { it.polarity < 0f && it.artistLow == art }
        }
        updateStat(track.id, incPlay = false, incManual = true)
        pushSessionSignal(track, polarity = 1.6f)
    }

    fun recordReplay(track: Track) {
        if (track.isRadio || track.isRemoteJam) return
        updateStat(track.id, incPlay = false, incManual = true)
        pushSessionSignal(track, polarity = 1.4f)
    }

    fun recordQuickSkip(track: Track) {
        if (track.isRadio || track.isRemoteJam) return
        val now = System.currentTimeMillis()
        val snap = synchronized(statsLock) {
            val cur = _stats.value.toMutableMap()
            val prev = cur[track.id] ?: TrackPlayStat()
            cur[track.id] = prev.copy(lastSkippedMs = now, skipCount = prev.skipCount + 1)
            _stats.value = cur
            statsRev++
            cur
        }
        val primaryArt = splitTrackArtists(track.artist).firstOrNull()?.lowercase(Locale.ROOT)
        if (!primaryArt.isNullOrBlank() && primaryArt != "unknown") {
            sessionSkippedArtists[primaryArt] = now
        }
        val skippedGenre = GenreStore.genreFor(track)
        if (skippedGenre.isNotEmpty()) {
            val prev = sessionSkippedGenres[skippedGenre]
            val cnt = if (prev != null && now - prev.first < 900_000L) (prev.second + 1).coerceAtMost(4) else 1
            sessionSkippedGenres[skippedGenre] = now to cnt
        }
        pushSessionSignal(track, polarity = -1.4f)
        scheduleSave(snap)
    }

    fun recordMidSkip(track: Track, @Suppress("UNUSED_PARAMETER") listenedMs: Long) {
        if (track.isRadio || track.isRemoteJam) return
        val now = System.currentTimeMillis()
        val snap = synchronized(statsLock) {
            val cur = _stats.value.toMutableMap()
            val prev = cur[track.id] ?: TrackPlayStat()
            cur[track.id] = prev.copy(lastSkippedMs = now, skipCount = prev.skipCount + 1)
            _stats.value = cur
            statsRev++
            cur
        }
        pushSessionSignal(track, polarity = -0.7f)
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

    fun getRecentCooldownIds(
        pool: List<Track>,
        maxFraction: Float = 0.60f,
        mode: DjDiscoveryMode = DjDiscoveryMode.BALANCED
    ): Set<Long> {
        if (pool.size <= 1) return emptySet()
        val stMap = _stats.value
        if (stMap.isEmpty()) return emptySet()
        val now = System.currentTimeMillis()
        val basePlayWindowMs = when {
            pool.size >= 400 -> 36L * 3_600_000L
            pool.size >= 150 -> 20L * 3_600_000L
            pool.size >= 60 -> 8L * 3_600_000L
            pool.size >= 25 -> 3L * 3_600_000L
            else -> 900_000L
        }
        val modeMul = when (mode) {
            DjDiscoveryMode.FRESH -> 1.5f
            DjDiscoveryMode.BALANCED -> 1.0f
            DjDiscoveryMode.FAVORITES -> 0.35f
        }
        val playWindowMs = (basePlayWindowMs * modeMul).toLong().coerceAtLeast(600_000L)
        val skipWindowMs = 36L * 3_600_000L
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

    private fun hourToDaypart(hour: Int): Int = when (hour) {
        in 5..11 -> 1   // Morning
        in 12..17 -> 2  // Day
        in 18..21 -> 3  // Evening
        else -> 0       // Night (22..4)
    }

    private fun currentDaypartProfile(now: Long): DaypartProfile {
        val cal = Calendar.getInstance().apply { timeInMillis = now }
        val bucket = hourToDaypart(cal.get(Calendar.HOUR_OF_DAY))
        val evList = LocalStatsStore.events.value
        val cur = cachedDaypart
        if (cur != null && cur.bucket == bucket && cur.eventsSize == evList.size && (now - cur.builtAtMs) < 900_000L) {
            return cur
        }
        val genreW = HashMap<String, Float>()
        val artistW = HashMap<String, Float>()
        var totalW = 0f
        var genreTot = 0f
        var artistTot = 0f
        var bpmSum = 0f
        var bpmW = 0f
        val prevBucket = (bucket + 3) % 4
        val nextBucket = (bucket + 1) % 4
        val evCal = Calendar.getInstance()

        val limit = minOf(evList.size, 2000)
        for (i in 0 until limit) {
            val ev = evList[i]
            evCal.timeInMillis = ev.tsMs
            val eb = hourToDaypart(evCal.get(Calendar.HOUR_OF_DAY))
            val bWeight = when (eb) {
                bucket -> 1.0f
                prevBucket, nextBucket -> 0.22f
                else -> 0f
            }
            if (bWeight <= 0f) continue
            val ageDays = ((now - ev.tsMs).coerceAtLeast(0L) / 86_400_000f)
            val recW = 1f / (1f + ageDays / 25f)
            val durW = (ev.listenedMs / 120_000f).coerceIn(0.35f, 1.8f)
            val w = bWeight * recW * durW
            totalW += w

            val g = GenreStore.normalizeGenre(ev.genre)
            if (g.isNotEmpty()) {
                genreW[g] = (genreW[g] ?: 0f) + w
                genreTot += w
            }
            val a = splitTrackArtists(ev.artist).firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
            if (a.isNotEmpty() && a != "unknown") {
                artistW[a] = (artistW[a] ?: 0f) + w
                artistTot += w
            }
            if (ev.bpm in 45f..230f) {
                bpmSum += ev.bpm * w
                bpmW += w
            }
        }
        val topG = genreW.maxByOrNull { it.value }?.key.orEmpty()
        val gShares = if (genreTot > 0f) genreW.mapValues { it.value / genreTot } else emptyMap()
        val aShares = if (artistTot > 0f) artistW.mapValues { it.value / artistTot } else emptyMap()
        val built = DaypartProfile(
            bucket = bucket,
            eventsSize = evList.size,
            builtAtMs = now,
            confidence = (totalW / 14f).coerceIn(0f, 1f),
            topGenre = topG,
            genreShare = gShares,
            artistShare = aShares,
            avgBpm = if (bpmW > 0f) bpmSum / bpmW else 0f
        )
        cachedDaypart = built
        return built
    }

    private fun scoreDaypartFit(track: Track, trGenre: String, primaryArtLow: String, now: Long): Float {
        val prof = currentDaypartProfile(now)
        if (prof.confidence < 0.15f) return 0f
        var sc = 0f
        if (trGenre.isNotEmpty()) {
            val share = prof.genreShare[trGenre] ?: 0f
            if (share > 0f) {
                sc += (share * 24f).coerceAtMost(10f)
            } else if (prof.topGenre.isNotEmpty()) {
                sc += GenreStore.genreCompatibility(trGenre, prof.topGenre) * 4.5f
            }
        }
        if (primaryArtLow.isNotEmpty() && primaryArtLow != "unknown") {
            val aShare = prof.artistShare[primaryArtLow] ?: 0f
            if (aShare > 0f) sc += (aShare * 22f).coerceAtMost(6.5f)
        }
        if (prof.avgBpm > 0f && track.bpm > 45f) {
            val diff = abs(track.bpm - prof.avgBpm) / prof.avgBpm
            sc += ((1f - (diff / 0.30f).coerceIn(0f, 1f)) - 0.38f) * 7f
        }
        return (sc * prof.confidence).coerceIn(-7f, 15f)
    }

    private fun scoreSessionSteering(track: Track, trGenre: String, primaryArtLow: String, now: Long): Float {
        if (sessionSignals.isEmpty()) return 0f
        var posW = 0f
        var posEnergySum = 0f
        var posBpmSum = 0f
        var posBpmW = 0f
        var posGenreBoost = 0f
        var posArtBoost = 0f
        var negPen = 0f

        for (sig in sessionSignals) {
            val age = now - sig.tsMs
            if (age !in 0L..2_400_000L) continue
            val decay = 1f - (age.toFloat() / 2_400_000f)
            if (sig.polarity > 0f) {
                val w = sig.polarity * decay
                posW += w
                posEnergySum += sig.energy * w
                if (sig.bpm > 45f) { posBpmSum += sig.bpm * w; posBpmW += w }
                if (trGenre.isNotEmpty() && sig.genre.isNotEmpty()) {
                    val compat = GenreStore.genreCompatibility(trGenre, sig.genre)
                    val gVal = compat * 9f * decay * (sig.polarity / 1.4f).coerceAtMost(1.2f)
                    if (gVal > posGenreBoost) posGenreBoost = gVal
                }
                if (primaryArtLow.isNotEmpty() && primaryArtLow == sig.artistLow) {
                    posArtBoost = maxOf(posArtBoost, 5f * decay)
                }
            } else {
                val mag = (-sig.polarity) * decay
                if (trGenre.isNotEmpty() && sig.genre.isNotEmpty()) {
                    val compat = GenreStore.genreCompatibility(trGenre, sig.genre)
                    if (compat >= 0.55f && abs(track.energy - sig.energy) <= 0.18f) {
                        val p = 15f * compat * mag
                        if (p > negPen) negPen = p
                    }
                }
            }
        }

        var total = posGenreBoost.coerceIn(-4f, 11f) + posArtBoost - negPen.coerceAtMost(24f)
        if (posW > 0.35f) {
            val targetE = posEnergySum / posW
            val eClose = 1f - abs(track.energy - targetE).coerceIn(0f, 1f)
            total += (eClose - 0.45f) * 10f * (posW / 2.2f).coerceAtMost(1f)
            if (posBpmW > 0.35f && track.bpm > 45f) {
                val targetBpm = posBpmSum / posBpmW
                val bDiff = abs(track.bpm - targetBpm) / targetBpm
                total += ((1f - (bDiff / 0.24f).coerceIn(0f, 1f)) - 0.40f) * 8f * (posBpmW / 2.2f).coerceAtMost(1f)
            }
        }
        return total.coerceIn(-24f, 18f)
    }

    fun scoreTrackRotation(
        track: Track,
        poolSize: Int,
        mode: DjDiscoveryMode,
        recentArtists: List<String>,
        ignoreTopPenalty: Boolean = false,
        allowDrift: Boolean = false
    ): Float {
        var delta = 0f
        val now = System.currentTimeMillis()
        val st = _stats.value[track.id]
        val plays = st?.playCount ?: 0
        val completed = st?.completedCount ?: 0
        val manualPicks = st?.manualPickCount ?: 0
        val skips = st?.skipCount ?: 0
        val lastPlayed = st?.lastPlayedMs ?: 0L
        val lastSkipped = st?.lastSkippedMs ?: 0L

        // 1. 72-hour smooth anti-repeat decay (softened in FAVORITES)
        val recWindowMs = 72L * 3_600_000L
        val recMul = if (mode == DjDiscoveryMode.FAVORITES) 0.45f else 1.0f
        if (lastPlayed > 0L) {
            val ageMs = (now - lastPlayed).coerceAtLeast(0L)
            if (ageMs < recWindowMs) {
                val recFrac = 1f - (ageMs.toFloat() / recWindowMs.toFloat())
                delta -= 54f * recFrac * sqrt(recFrac) * recMul
            }
        }
        if (lastSkipped > 0L) {
            val ageMs = (now - lastSkipped).coerceAtLeast(0L)
            if (ageMs < recWindowMs) {
                val skipFrac = 1f - (ageMs.toFloat() / recWindowMs.toFloat())
                delta -= 68f * skipFrac
            }
        }

        val trGenre = GenreStore.genreFor(track)
        val primaryArtLow = splitTrackArtists(track.artist).firstOrNull()?.lowercase(Locale.ROOT).orEmpty()
        if (primaryArtLow.isNotEmpty() && primaryArtLow != "unknown") {
            val artSkipTs = sessionSkippedArtists[primaryArtLow] ?: 0L
            if (artSkipTs > 0L && now - artSkipTs < 1_200_000L) {
                delta -= 36f * (1f - (now - artSkipTs).toFloat() / 1_200_000f)
            }
        }
        if (sessionSkippedGenres.isNotEmpty() && trGenre.isNotEmpty()) {
            val gEntry = sessionSkippedGenres[trGenre]
            if (gEntry != null) {
                val age = now - gEntry.first
                if (age in 0L..900_000L) {
                    val decay = 1f - (age.toFloat() / 900_000f)
                    val basePen = 20f + (gEntry.second - 1).coerceAtMost(3) * 14f
                    delta -= basePen * decay
                }
            }
        }

        // 2. Artist spacing
        if (primaryArtLow.isNotEmpty() && primaryArtLow != "unknown" && poolSize > 6 && recentArtists.isNotEmpty()) {
            val rIdx = recentArtists.indexOfFirst { it.equals(primaryArtLow, ignoreCase = true) }
            if (rIdx >= 0) {
                delta -= when (rIdx) {
                    0 -> 58f
                    1 -> 42f
                    2 -> 28f
                    3 -> 16f
                    else -> 10f
                }
            }
        }

        // 3. Real engagement affinity (completion ratio, manual picks, chronic skips)
        val totalEng = plays + skips
        if (totalEng >= 3) {
            val compRate = (completed + 1f) / (totalEng + 2f)
            if (compRate >= 0.62f) {
                delta += ((compRate - 0.55f) * 20f).coerceAtMost(9f)
            } else if (skips >= 2 && compRate < 0.34f) {
                delta -= ((0.38f - compRate) * 42f).coerceAtMost(18f)
            }
        }
        if (manualPicks > 0 && mode != DjDiscoveryMode.FRESH) {
            delta += minOf(8f, ln(1.0 + manualPicks).toFloat() * 3.8f)
        }

        // 4. Time-of-day Daylist profile & live session steering
        delta += scoreDaypartFit(track, trGenre, primaryArtLow, now)
        delta += scoreSessionSteering(track, trGenre, primaryArtLow, now)

        // 5. Discovery & library breadth
        if (!ignoreTopPenalty) {
            val topRank = top100RankMap()[track.id] ?: -1
            val sevenDaysMs = 7L * 86_400_000L
            val fourteenDaysMs = 14L * 86_400_000L
            val isUnplayed = plays == 0 && lastPlayed == 0L
            val isForgotten = lastPlayed in 1L..(now - sevenDaysMs)
            val isDeepForgotten = lastPlayed in 1L..(now - fourteenDaysMs)
            when (mode) {
                DjDiscoveryMode.BALANCED -> {
                    if (topRank >= 0) delta -= 12f + (1f - topRank / 100f) * 16f
                    if (plays > 0) delta -= ln(1.0 + plays).toFloat() * 4.2f
                    if (isUnplayed) delta += if (allowDrift) 28f else 18f
                    else if (isDeepForgotten) delta += if (allowDrift) 24f else 16f
                    else if (isForgotten) delta += 12f
                    if (track.id in FavoritesStore.ids.value && (lastPlayed == 0L || now - lastPlayed > 24L * 3_600_000L)) {
                        delta += 6f
                    }
                }
                DjDiscoveryMode.FRESH -> {
                    if (topRank >= 0) delta -= 28f + (1f - topRank / 100f) * 28f
                    if (plays > 0) delta -= ln(1.0 + plays).toFloat() * 8.0f
                    if (isUnplayed) delta += if (allowDrift) 44f else 34f
                    else if (isForgotten) delta += if (allowDrift) 34f else 25f
                }
                DjDiscoveryMode.FAVORITES -> {
                    if (track.id in FavoritesStore.ids.value) delta += 22f
                    if (plays >= 2) delta += minOf(18f, ln(plays.toDouble()).toFloat() * 6f)
                    if (completed >= 2) delta += minOf(8f, ln(completed.toDouble()).toFloat() * 3f)
                }
            }
        }
        return delta
    }

    fun weightedPick(scored: List<Pair<Track, Float>>, topK: Int = 20, temperature: Float = 13.5f): Track? {
        if (scored.isEmpty()) return null
        val slice = if (scored.size <= topK) scored else scored.sortedByDescending { it.second }.take(topK)
        if (slice.size == 1) return slice[0].first
        val maxScore = slice.maxOf { it.second }
        val temp = temperature.coerceAtLeast(3f)
        var totalW = 0.0
        val weights = DoubleArray(slice.size) { i ->
            val z = ((slice[i].second - maxScore) / temp).coerceIn(-18f, 0f).toDouble()
            val w = exp(z)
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
                    val jo = JSONObject().put("c", st.playCount).put("t", st.lastPlayedMs).put("s", st.lastSkippedMs)
                    if (st.completedCount > 0) jo.put("cc", st.completedCount)
                    if (st.manualPickCount > 0) jo.put("mp", st.manualPickCount)
                    if (st.skipCount > 0) jo.put("sc", st.skipCount)
                    root.put(id.toString(), jo)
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
            map[id] = TrackPlayStat(o.optInt("c", 0), o.optLong("t", 0L), o.optLong("s", 0L), o.optInt("cc", 0), o.optInt("mp", 0), o.optInt("sc", 0))
        }
        map
    }.getOrDefault(emptyMap())
}
