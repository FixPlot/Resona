package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class LocalStatsRange(val ru: String, val en: String) {
    TODAY("Сегодня", "Today"),
    WEEK("Неделя", "Week"),
    MONTH("Месяц", "Month"),
    YEAR("Год", "Year"),
    ALL_TIME("Всё время", "All time")
}

@Immutable
data class ListenEvent(
    val tsMs: Long,
    val trackId: Long,
    val listenedMs: Long,
    val title: String,
    val artist: String,
    val album: String = "",
    val genre: String = "",
    val bpm: Float = 0f,
    val key: String = "",
    val fileName: String = ""
)

@Immutable
data class LocalArtistStat(val name: String, val plays: Int, val listenedMs: Long)

@Immutable
data class LocalAlbumStat(val artist: String, val album: String, val plays: Int, val listenedMs: Long)

@Immutable
data class LocalTrackStat(
    val trackId: Long,
    val title: String,
    val artist: String,
    val album: String,
    val plays: Int,
    val listenedMs: Long,
    val fileName: String
)

@Immutable
data class LocalActivityBucket(val label: String, val count: Int, val listenedMs: Long)

@Immutable
data class BpmZoneStat(val label: String, val count: Int)

@Immutable
data class MonthlyRecap(
    val monthLabel: String,
    val plays: Int,
    val listenedMs: Long,
    val activeDays: Int,
    val topArtist: String,
    val topTrackTitle: String,
    val topTrackArtist: String,
    val topGenre: String,
    val favBpmRange: String,
    val topKey: String,
    val chronotypeRu: String,
    val chronotypeEn: String
)

@Immutable
data class LocalStatsSnapshot(
    val range: LocalStatsRange,
    val events: List<ListenEvent>,
    val totalPlays: Int,
    val totalListenedMs: Long,
    val uniqueTracks: Int,
    val uniqueArtists: Int,
    val uniqueAlbums: Int,
    val topArtists: List<LocalArtistStat>,
    val topAlbums: List<LocalAlbumStat>,
    val topTracks: List<LocalTrackStat>,
    val activity: List<LocalActivityBucket>,
    val genres: List<Pair<String, Int>>,
    val avgBpm: Float,
    val favBpmRange: String,
    val bpmZones: List<BpmZoneStat>,
    val hourlyCounts: List<Int>,
    val peakHour: Int,
    val chronotypeRu: String,
    val chronotypeEn: String,
    val topKeys: List<Pair<String, Int>>
)

object LocalStatsStore {
    private const val FILE_NAME = "listening_history.jsonl"
    private const val MAX_EVENTS = 50_000

    private val _events = MutableStateFlow<List<ListenEvent>>(emptyList())
    val events = _events.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var appCtx: Context? = null
    private var rewriteJob: Job? = null

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            val loaded = loadAll(app)
            if (loaded.isNotEmpty()) {
                synchronized(lock) {
                    val cur = _events.value
                    _events.value = if (cur.isEmpty()) loaded else mergeSortedDesc(cur, loaded)
                }
            }
        }
    }

    fun recordPlay(track: Track, listenedMs: Long): Long {
        if (track.isRadio) return 0L
        val now = System.currentTimeMillis()
        val genre = GenreStore.genreFor(track)
        val clampedDur = listenedMs.coerceIn(5_000L, track.durationMs.coerceAtLeast(30_000L))
        val ev = ListenEvent(
            tsMs = now,
            trackId = track.id,
            listenedMs = clampedDur,
            title = track.title.trim(),
            artist = track.artist.trim(),
            album = track.album.trim(),
            genre = genre,
            bpm = track.bpm.takeIf { it > 0f } ?: 0f,
            key = track.key.trim(),
            fileName = track.fileName
        )
        synchronized(lock) {
            val next = ArrayList<ListenEvent>(_events.value.size + 1)
            next.add(ev)
            next.addAll(_events.value)
            if (next.size > MAX_EVENTS) next.subList(MAX_EVENTS, next.size).clear()
            _events.value = next
        }
        val app = appCtx
        if (app != null) {
            scope.launch {
                synchronized(lock) {
                    runCatching {
                        File(app.filesDir, FILE_NAME).appendText(eventToJson(ev).toString() + "\n", Charsets.UTF_8)
                    }
                }
            }
        }
        return now
    }

    fun updateEventDuration(eventTsMs: Long, trackId: Long, listenedMs: Long) {
        if (eventTsMs <= 0L || listenedMs <= 0L) return
        var changed = false
        synchronized(lock) {
            val cur = _events.value
            val idx = cur.indexOfFirst { it.tsMs == eventTsMs && it.trackId == trackId }
            if (idx >= 0) {
                val old = cur[idx]
                val nextDur = maxOf(old.listenedMs, listenedMs.coerceAtMost(90L * 60_000L))
                if (nextDur - old.listenedMs >= 3_000L) {
                    val copy = cur.toMutableList()
                    copy[idx] = old.copy(listenedMs = nextDur)
                    _events.value = copy
                    changed = true
                }
            }
        }
        if (changed) scheduleRewrite()
    }

    fun clearHistory(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        synchronized(lock) { _events.value = emptyList() }
        rewriteJob?.cancel()
        scope.launch {
            synchronized(lock) { runCatching { File(app.filesDir, FILE_NAME).delete() } }
        }
    }

    fun exportBackupJson(limit: Int = 20_000): JSONArray {
        val snap = _events.value.take(limit)
        return JSONArray().apply {
            snap.forEach { put(eventToJson(it)) }
        }
    }

    fun importBackupJson(
        ctx: Context,
        arr: JSONArray,
        replace: Boolean,
        resolveTrackId: (JSONObject) -> Long?
    ): Int {
        val app = ctx.applicationContext
        appCtx = app
        val incoming = ArrayList<ListenEvent>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ev = jsonToEvent(o) ?: continue
            val lookupObj = JSONObject()
                .put("file", ev.fileName)
                .put("artist", ev.artist)
                .put("title", ev.title)
            val resolvedId = resolveTrackId(lookupObj) ?: ev.trackId
            incoming.add(ev.copy(trackId = resolvedId))
        }
        if (incoming.isEmpty() && !replace) return 0
        synchronized(lock) {
            _events.value = if (replace) {
                incoming.sortedByDescending { it.tsMs }.take(MAX_EVENTS)
            } else {
                mergeSortedDesc(_events.value, incoming)
            }
        }
        scheduleRewrite(immediate = true)
        return incoming.size
    }

    fun computeSnapshot(
        allEvents: List<ListenEvent>,
        range: LocalStatsRange,
        allTracks: List<Track>,
        genreMap: Map<String, String>,
        isEn: Boolean
    ): LocalStatsSnapshot {
        val nowMs = System.currentTimeMillis()
        val cutoffMs = when (range) {
            LocalStatsRange.TODAY -> startOfDayMs(nowMs)
            LocalStatsRange.WEEK -> startOfDayMs(nowMs) - 6L * 86_400_000L
            LocalStatsRange.MONTH -> startOfDayMs(nowMs) - 29L * 86_400_000L
            LocalStatsRange.YEAR -> startOfDayMs(nowMs) - 364L * 86_400_000L
            LocalStatsRange.ALL_TIME -> 0L
        }
        val filtered = if (cutoffMs > 0L) allEvents.filter { it.tsMs >= cutoffMs } else allEvents
        val byId = allTracks.associateBy { it.id }

        var totalMs = 0L
        val artMap = LinkedHashMap<String, Triple<String, Int, Long>>()
        val albMap = LinkedHashMap<String, LocalAlbumStat>()
        val trkMap = LinkedHashMap<String, LocalTrackStat>()
        val genreCounts = LinkedHashMap<String, Int>()
        val keyCounts = LinkedHashMap<String, Int>()
        val hourly = IntArray(24)
        val bpmBuckets = IntArray(6) // <95, 95-115, 115-135, 135-155, 155-180, 180+
        var bpmSum = 0.0
        var bpmCnt = 0
        val cal = Calendar.getInstance()

        for (ev in filtered) {
            totalMs += ev.listenedMs
            val tr = byId[ev.trackId]
            val artist = ev.artist.ifBlank { tr?.artist ?: "Unknown" }
            val title = ev.title.ifBlank { tr?.title ?: "" }
            val album = ev.album.ifBlank { tr?.album ?: "" }
            val primaryArt = splitTrackArtists(artist).firstOrNull()?.trim().orEmpty().ifEmpty { artist }
            val ak = primaryArt.lowercase(Locale.ROOT)
            if (ak.isNotBlank() && ak != "unknown") {
                val p = artMap[ak]
                artMap[ak] = if (p == null) Triple(primaryArt, 1, ev.listenedMs)
                else Triple(p.first, p.second + 1, p.third + ev.listenedMs)
            }
            if (album.isNotBlank()) {
                val blk = "$ak::${album.lowercase(Locale.ROOT)}"
                val prev = albMap[blk]
                albMap[blk] = if (prev == null) LocalAlbumStat(primaryArt, album, 1, ev.listenedMs)
                else prev.copy(plays = prev.plays + 1, listenedMs = prev.listenedMs + ev.listenedMs)
            }
            val tk = "$ak::${title.lowercase(Locale.ROOT)}"
            val prevT = trkMap[tk]
            trkMap[tk] = if (prevT == null) LocalTrackStat(ev.trackId, title, artist, album, 1, ev.listenedMs, ev.fileName)
            else prevT.copy(plays = prevT.plays + 1, listenedMs = prevT.listenedMs + ev.listenedMs)

            val g = GenreStore.normalizeGenre(ev.genre).ifEmpty {
                tr?.let { GenreStore.genreFor(it, genreMap) }.orEmpty()
            }.ifEmpty {
                GenreStore.normalizeGenre(genreMap[ak])
            }
            if (g.isNotEmpty()) genreCounts[g] = (genreCounts[g] ?: 0) + 1

            val effBpm = if (ev.bpm > 0f) ev.bpm else (tr?.bpm ?: 0f)
            if (effBpm in 45f..230f) {
                bpmSum += effBpm
                bpmCnt++
                val bi = when {
                    effBpm < 95f -> 0
                    effBpm < 115f -> 1
                    effBpm < 135f -> 2
                    effBpm < 155f -> 3
                    effBpm < 180f -> 4
                    else -> 5
                }
                bpmBuckets[bi]++
            }
            val effKey = ev.key.ifBlank { tr?.key ?: "" }.uppercase(Locale.ROOT)
            if (effKey.length in 2..3 && (effKey.endsWith('A') || effKey.endsWith('B'))) {
                keyCounts[effKey] = (keyCounts[effKey] ?: 0) + 1
            }

            cal.timeInMillis = ev.tsMs
            val hr = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            hourly[hr]++
        }

        val bpmLabels = arrayOf("<95", "95–115", "115–135", "135–155", "155–180", "180+")
        val bpmZones = bpmLabels.indices.map { BpmZoneStat(bpmLabels[it], bpmBuckets[it]) }
        val maxBpmIdx = bpmBuckets.indices.maxByOrNull { bpmBuckets[it] } ?: 0
        val favBpmRange = if (bpmCnt > 0 && bpmBuckets[maxBpmIdx] > 0) "${bpmLabels[maxBpmIdx]} BPM" else "—"

        val peakHour = hourly.indices.maxByOrNull { hourly[it] } ?: 0
        val (chronoRu, chronoEn) = classifyChronotype(hourly, filtered.size)

        val topArtists = artMap.values.sortedWith(compareByDescending<Triple<String, Int, Long>> { it.second }.thenByDescending { it.third })
            .take(25).map { LocalArtistStat(it.first, it.second, it.third) }
        val topAlbums = albMap.values.sortedWith(compareByDescending<LocalAlbumStat> { it.plays }.thenByDescending { it.listenedMs }).take(25)
        val topTracks = trkMap.values.sortedWith(compareByDescending<LocalTrackStat> { it.plays }.thenByDescending { it.listenedMs }).take(25)
        val topGenres = genreCounts.entries.sortedByDescending { it.value }.take(18).map { it.key to it.value }
        val topKeys = keyCounts.entries.sortedByDescending { it.value }.take(6).map { it.key to it.value }
        val activity = buildActivityBuckets(filtered, range, nowMs, isEn)

        return LocalStatsSnapshot(
            range = range,
            events = filtered,
            totalPlays = filtered.size,
            totalListenedMs = totalMs,
            uniqueTracks = trkMap.size,
            uniqueArtists = artMap.size,
            uniqueAlbums = albMap.size,
            topArtists = topArtists,
            topAlbums = topAlbums,
            topTracks = topTracks,
            activity = activity,
            genres = topGenres,
            avgBpm = if (bpmCnt > 0) (bpmSum / bpmCnt).toFloat() else 0f,
            favBpmRange = favBpmRange,
            bpmZones = bpmZones,
            hourlyCounts = hourly.toList(),
            peakHour = peakHour,
            chronotypeRu = chronoRu,
            chronotypeEn = chronoEn,
            topKeys = topKeys
        )
    }

    fun computeMonthlyRecap(
        allEvents: List<ListenEvent>,
        allTracks: List<Track>,
        genreMap: Map<String, String>,
        isEn: Boolean
    ): MonthlyRecap? {
        if (allEvents.isEmpty()) return null
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        var monthStart = cal.timeInMillis
        var monthEnd = (cal.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis

        var slice = allEvents.filter { it.tsMs in monthStart until monthEnd }
        if (slice.size < 3) {
            val prevCal = (cal.clone() as Calendar).apply { add(Calendar.MONTH, -1) }
            val prevStart = prevCal.timeInMillis
            val prevSlice = allEvents.filter { it.tsMs in prevStart until monthStart }
            if (prevSlice.size > slice.size) {
                monthStart = prevStart
                monthEnd = cal.timeInMillis
                slice = prevSlice
            }
        }
        if (slice.isEmpty()) return null

        val loc = if (isEn) Locale.US else Locale("ru")
        val monthName = SimpleDateFormat("LLLL yyyy", loc).format(Date(monthStart)).replaceFirstChar { it.uppercase(loc) }
        val snap = computeSnapshot(slice, LocalStatsRange.ALL_TIME, allTracks, genreMap, isEn)
        val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.US)
        val activeDays = slice.mapTo(HashSet()) { dayFmt.format(Date(it.tsMs)) }.size

        return MonthlyRecap(
            monthLabel = monthName,
            plays = snap.totalPlays,
            listenedMs = snap.totalListenedMs,
            activeDays = activeDays,
            topArtist = snap.topArtists.firstOrNull()?.name ?: "—",
            topTrackTitle = snap.topTracks.firstOrNull()?.title ?: "—",
            topTrackArtist = snap.topTracks.firstOrNull()?.artist ?: "",
            topGenre = snap.genres.firstOrNull()?.first?.let { GenreStore.displayGenre(it, isEn) } ?: "—",
            favBpmRange = snap.favBpmRange,
            topKey = snap.topKeys.firstOrNull()?.first ?: "—",
            chronotypeRu = snap.chronotypeRu,
            chronotypeEn = snap.chronotypeEn
        )
    }

    private fun classifyChronotype(hourly: IntArray, total: Int): Pair<String, String> {
        if (total == 0) return "—" to "—"
        val night = (22..23).sumOf { hourly[it] } + (0..4).sumOf { hourly[it] }
        val morning = (5..11).sumOf { hourly[it] }
        val day = (12..17).sumOf { hourly[it] }
        val evening = (18..21).sumOf { hourly[it] }
        val maxVal = maxOf(night, morning, day, evening)
        return when (maxVal) {
            night -> "Сова" to "Night Owl"
            morning -> "Жаворонок" to "Early Bird"
            evening -> "Вечерний вайб" to "Evening Listener"
            else -> "Дневной ритм" to "Daytime Listener"
        }
    }

    private fun buildActivityBuckets(
        events: List<ListenEvent>,
        range: LocalStatsRange,
        nowMs: Long,
        isEn: Boolean
    ): List<LocalActivityBucket> {
        val loc = if (isEn) Locale.US else Locale("ru")
        val cal = Calendar.getInstance()
        return when (range) {
            LocalStatsRange.TODAY -> {
                val startDay = startOfDayMs(nowMs)
                (0 until 6).map { blk ->
                    val s = startDay + blk * 4L * 3_600_000L
                    val e = s + 4L * 3_600_000L
                    var c = 0; var ms = 0L
                    for (ev in events) if (ev.tsMs in s until e) { c++; ms += ev.listenedMs }
                    LocalActivityBucket("%02dч".format(blk * 4).let { if (isEn) "%02dh".format(blk * 4) else it }, c, ms)
                }
            }
            LocalStatsRange.WEEK -> {
                val startToday = startOfDayMs(nowMs)
                val fmt = SimpleDateFormat("EEE", loc)
                (6 downTo 0).map { d ->
                    val s = startToday - d * 86_400_000L
                    val e = s + 86_400_000L
                    var c = 0; var ms = 0L
                    for (ev in events) if (ev.tsMs in s until e) { c++; ms += ev.listenedMs }
                    LocalActivityBucket(fmt.format(Date(s)).replaceFirstChar { it.uppercase(loc) }.take(3), c, ms)
                }
            }
            LocalStatsRange.MONTH -> {
                val startToday = startOfDayMs(nowMs)
                val fmt = SimpleDateFormat("d.MM", loc)
                (9 downTo 0).map { grp ->
                    val s = startToday - (grp * 3 + 2) * 86_400_000L
                    val e = s + 3L * 86_400_000L
                    var c = 0; var ms = 0L
                    for (ev in events) if (ev.tsMs in s until e) { c++; ms += ev.listenedMs }
                    LocalActivityBucket(fmt.format(Date(s)), c, ms)
                }
            }
            LocalStatsRange.YEAR -> {
                val fmt = SimpleDateFormat("MMM", loc)
                cal.timeInMillis = nowMs
                cal.set(Calendar.DAY_OF_MONTH, 1); cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
                (11 downTo 0).map { m ->
                    val c0 = (cal.clone() as Calendar).apply { add(Calendar.MONTH, -m) }
                    val c1 = (c0.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
                    val s = c0.timeInMillis; val e = c1.timeInMillis
                    var c = 0; var ms = 0L
                    for (ev in events) if (ev.tsMs in s until e) { c++; ms += ev.listenedMs }
                    LocalActivityBucket(fmt.format(Date(s)).replaceFirstChar { it.uppercase(loc) }.take(3), c, ms)
                }
            }
            LocalStatsRange.ALL_TIME -> {
                if (events.isEmpty()) return emptyList()
                val oldest = events.minOf { it.tsMs }
                val spanDays = ((nowMs - oldest) / 86_400_000L).coerceAtLeast(1L)
                if (spanDays <= 10L) {
                    buildActivityBuckets(events, LocalStatsRange.WEEK, nowMs, isEn)
                } else if (spanDays <= 60L) {
                    buildActivityBuckets(events, LocalStatsRange.MONTH, nowMs, isEn)
                } else {
                    buildActivityBuckets(events, LocalStatsRange.YEAR, nowMs, isEn)
                }
            }
        }
    }

    private fun startOfDayMs(ms: Long): Long = Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun mergeSortedDesc(a: List<ListenEvent>, b: List<ListenEvent>): List<ListenEvent> {
        val seen = HashSet<String>(a.size + b.size)
        val out = ArrayList<ListenEvent>(a.size + b.size)
        for (ev in (a + b).sortedByDescending { it.tsMs }) {
            val k = "${ev.tsMs / 1000L}::${ev.artist.lowercase(Locale.ROOT)}::${ev.title.lowercase(Locale.ROOT)}"
            if (seen.add(k)) {
                out.add(ev)
                if (out.size >= MAX_EVENTS) break
            }
        }
        return out
    }

    private fun scheduleRewrite(immediate: Boolean = false) {
        val app = appCtx ?: return
        rewriteJob?.cancel()
        rewriteJob = scope.launch {
            if (!immediate) delay(1500L)
            val snap = synchronized(lock) { _events.value }
            synchronized(lock) {
                runCatching {
                    val f = File(app.filesDir, FILE_NAME)
                    val tmp = File(app.filesDir, "$FILE_NAME.tmp")
                    tmp.bufferedWriter(Charsets.UTF_8).use { w ->
                        for (i in snap.lastIndex downTo 0) {
                            w.write(eventToJson(snap[i]).toString())
                            w.newLine()
                        }
                    }
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }
            }
        }
    }

    private fun loadAll(ctx: Context): List<ListenEvent> = runCatching {
        val f = File(ctx.filesDir, FILE_NAME)
        if (!f.exists() || f.length() < 4L) return emptyList()
        val list = ArrayList<ListenEvent>(256)
        f.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { raw ->
                val line = raw.trim()
                if (line.startsWith("{")) {
                    runCatching { JSONObject(line) }.getOrNull()?.let { jsonToEvent(it) }?.let { list.add(it) }
                }
            }
        }
        list.sortByDescending { it.tsMs }
        if (list.size > MAX_EVENTS) list.subList(MAX_EVENTS, list.size).clear()
        list
    }.getOrDefault(emptyList())

    private fun eventToJson(e: ListenEvent): JSONObject = JSONObject()
        .put("ts", e.tsMs)
        .put("id", e.trackId)
        .put("d", e.listenedMs)
        .put("t", e.title)
        .put("a", e.artist)
        .apply {
            if (e.album.isNotEmpty()) put("al", e.album)
            if (e.genre.isNotEmpty()) put("g", e.genre)
            if (e.bpm > 0f) put("b", (e.bpm * 10f).roundToInt() / 10.0)
            if (e.key.isNotEmpty()) put("k", e.key)
            if (e.fileName.isNotEmpty()) put("fn", e.fileName)
        }

    private fun jsonToEvent(o: JSONObject): ListenEvent? {
        val ts = o.optLong("ts", 0L)
        val title = o.optString("t", "").trim()
        if (ts <= 0L || title.isEmpty()) return null
        return ListenEvent(
            tsMs = ts,
            trackId = o.optLong("id", 0L),
            listenedMs = o.optLong("d", 0L).coerceAtLeast(0L),
            title = title,
            artist = o.optString("a", "Unknown").trim(),
            album = o.optString("al", "").trim(),
            genre = o.optString("g", "").trim(),
            bpm = o.optDouble("b", 0.0).toFloat().coerceAtLeast(0f),
            key = o.optString("k", "").trim(),
            fileName = o.optString("fn", "").trim()
        )
    }
}
