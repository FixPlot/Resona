package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

enum class DaylistSlot(
    val startHour: Int,
    val endHour: Int,
    val nextHourLabel: String,
    val ruLabel: String,
    val enLabel: String,
    val gradStart: Color,
    val gradMid: Color,
    val gradEnd: Color,
    val defaultValence: Float,
    val defaultEnergy: Float
) {
    EARLY_MORNING(5, 8, "09:00", "Раннее утро", "Early Morning", Color(0xFF432344), Color(0xFFB5525C), Color(0xFFE8985E), 0.56f, 0.44f),
    MORNING(9, 11, "12:00", "Утро", "Morning", Color(0xFF1A4B5C), Color(0xFF2D7D8C), Color(0xFFE09F5A), 0.66f, 0.58f),
    AFTERNOON(12, 16, "17:00", "День", "Afternoon", Color(0xFF1F3A68), Color(0xFF3A6EA5), Color(0xFF6BA3BE), 0.62f, 0.66f),
    EVENING(17, 20, "21:00", "Вечер", "Evening", Color(0xFF3E1F47), Color(0xFF8B3A62), Color(0xFFD46A4C), 0.50f, 0.60f),
    NIGHT(21, 24, "01:00", "Ночь", "Night", Color(0xFF161B38), Color(0xFF312E6B), Color(0xFF5B3768), 0.44f, 0.56f),
    LATE_NIGHT(0, 4, "05:00", "Глубокая ночь", "Late Night", Color(0xFF0C1222), Color(0xFF1C294A), Color(0xFF3B2654), 0.38f, 0.48f);

    fun containsHour(h: Int): Boolean =
        if (this == NIGHT) h in 21..23 || h == 0
        else if (this == LATE_NIGHT) h in 1..4
        else h in startHour..endHour

    companion object {
        fun forHour(h: Int): DaylistSlot = when (h) {
            in 5..8 -> EARLY_MORNING
            in 9..11 -> MORNING
            in 12..16 -> AFTERNOON
            in 17..20 -> EVENING
            in 21..23, 0 -> NIGHT
            else -> LATE_NIGHT
        }
    }
}

@Immutable
data class DaylistSnapshot(
    val slot: DaylistSlot,
    val title: String,
    val badge: String,
    val subtitle: String,
    val tags: List<String>,
    val tracks: List<Track>,
    val covers: List<Track>,
    val avgBpm: Int,
    val nextUpdateLabel: String
)

object DaylistEngine {
    private const val CACHE_FILE = "daylist_cache_v1.json"
    private val fileLock = Any()

    @Volatile private var lastMemKey: String = ""
    @Volatile private var lastMemSnap: DaylistSnapshot? = null

    fun peekCached(): DaylistSnapshot? = lastMemSnap

    fun clearMemoryCache() {
        lastMemKey = ""
        lastMemSnap = null
    }

    private val MOOD_ADJ_RU = mapOf(
        "sad" to "Грустный", "heartbreak" to "Надрывный", "lonely" to "Одинокий",
        "melancholic" to "Меланхоличный", "bittersweet" to "Щемящий", "nostalgic" to "Ностальгический",
        "dark" to "Мрачный", "anxious" to "Тревожный", "angry" to "Жёсткий",
        "rebellious" to "Бунтарский", "chaotic" to "Безумный", "chill" to "Уютный",
        "dreamy" to "Мечтательный", "focus" to "Собранный", "romantic" to "Романтичный",
        "confident" to "Дерзкий", "playful" to "Ироничный", "uplifting" to "Светлый",
        "happy" to "Солнечный", "hype" to "Драйвовый", "epic" to "Эпичный"
    )

    private val MOOD_ADJ_EN = mapOf(
        "sad" to "sad", "heartbreak" to "heartbreak", "lonely" to "lonely",
        "melancholic" to "melancholic", "bittersweet" to "bittersweet", "nostalgic" to "nostalgic",
        "dark" to "dark", "anxious" to "anxious", "angry" to "gritty",
        "rebellious" to "rebellious", "chaotic" to "chaotic", "chill" to "chill",
        "dreamy" to "dreamy", "focus" to "focused", "romantic" to "romantic",
        "confident" to "confident", "playful" to "playful", "uplifting" to "uplifting",
        "happy" to "sunny", "hype" to "high-energy", "epic" to "cinematic"
    )

    private fun dayOfWeekLabel(dow: Int, en: Boolean): String = if (en) when (dow) {
        Calendar.MONDAY -> "monday"; Calendar.TUESDAY -> "tuesday"; Calendar.WEDNESDAY -> "wednesday"
        Calendar.THURSDAY -> "thursday"; Calendar.FRIDAY -> "friday"; Calendar.SATURDAY -> "saturday"; else -> "sunday"
    } else when (dow) {
        Calendar.MONDAY -> "понедельника"; Calendar.TUESDAY -> "вторника"; Calendar.WEDNESDAY -> "среды"
        Calendar.THURSDAY -> "четверга"; Calendar.FRIDAY -> "пятницы"; Calendar.SATURDAY -> "субботы"; else -> "воскресенья"
    }

    fun getOrBuild(
        ctx: Context,
        allTracks: List<Track>,
        events: List<ListenEvent>,
        stats: Map<Long, TrackPlayStat>,
        genreMap: Map<String, String>,
        moodMap: Map<String, TrackMood>,
        favIds: Set<Long>,
        en: Boolean
    ): DaylistSnapshot {
        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val dayKey = cal.get(Calendar.YEAR) * 400 + cal.get(Calendar.DAY_OF_YEAR)
        val dow = cal.get(Calendar.DAY_OF_WEEK)
        val slot = DaylistSlot.forHour(hour)

        val memKey = "$dayKey|${slot.ordinal}|$en|${allTracks.isNotEmpty()}"
        lastMemSnap?.let { if (lastMemKey == memKey) return it }

        val slotText = if (en) slot.enLabel else slot.ruLabel
        val nextTxt = if (en) "Next at " + slot.nextHourLabel else "Обновится в " + slot.nextHourLabel
        if (allTracks.isEmpty()) {
            return DaylistSnapshot(slot, "Daylist", slotText, nextTxt, emptyList(), emptyList(), emptyList(), 0, nextTxt)
        }

        val app = ctx.applicationContext
        val byId = HashMap<Long, Track>(allTracks.size)
        for (t in allTracks) byId[t.id] = t

        val savedIds = loadDiskIds(app, dayKey, slot.ordinal)
        val restored = if (savedIds != null) savedIds.mapNotNull { byId[it] } else emptyList()
        val minKeep = minOf(6, allTracks.size)

        val ordered = if (restored.size >= minKeep) {
            restored
        } else {
            val fresh = runCatching {
                selectTracksForSlot(allTracks, byId, events, stats, genreMap, moodMap, favIds, dayKey, slot)
            }.getOrElse { allTracks.take(30) }
            if (fresh.isNotEmpty()) saveDiskIds(app, dayKey, slot.ordinal, fresh.map { it.id })
            fresh
        }

        val snap = composeSnapshot(ordered, slot, dow, genreMap, moodMap, en)
        lastMemKey = memKey
        lastMemSnap = snap
        return snap
    }

    private fun loadDiskIds(app: Context, dayKey: Int, slotOrd: Int): List<Long>? = synchronized(fileLock) {
        runCatching {
            val f = File(app.filesDir, CACHE_FILE)
            if (!f.exists() || f.length() < 8L) return@runCatching null
            val o = JSONObject(f.readText(Charsets.UTF_8))
            if (o.optInt("dayKey", -1) != dayKey || o.optInt("slot", -1) != slotOrd) return@runCatching null
            val arr = o.optJSONArray("ids") ?: return@runCatching null
            val ids = ArrayList<Long>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optLong(i, -1L)
                if (id >= 0L) ids.add(id)
            }
            ids.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun saveDiskIds(app: Context, dayKey: Int, slotOrd: Int, ids: List<Long>) {
        synchronized(fileLock) {
            runCatching {
                val arr = JSONArray().apply { ids.forEach { put(it) } }
                val root = JSONObject()
                    .put("dayKey", dayKey)
                    .put("slot", slotOrd)
                    .put("ids", arr)
                val f = File(app.filesDir, CACHE_FILE)
                val tmp = File(app.filesDir, "$CACHE_FILE.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }

    private fun selectTracksForSlot(
        allTracks: List<Track>,
        byId: Map<Long, Track>,
        events: List<ListenEvent>,
        stats: Map<Long, TrackPlayStat>,
        genreMap: Map<String, String>,
        moodMap: Map<String, TrackMood>,
        favIds: Set<Long>,
        dayKey: Int,
        slot: DaylistSlot
    ): List<Track> {
        val now = System.currentTimeMillis()
        val rng = Random(dayKey.toLong() * 131L + slot.ordinal * 37L)

        val artW = HashMap<String, Float>()
        val genreW = HashMap<String, Float>()
        val moodW = HashMap<String, Float>()
        val trackHistW = HashMap<Long, Float>()
        var bpmAcc = 0f; var bpmCnt = 0f
        var energyAcc = 0f; var energyCnt = 0f
        var valAcc = 0f; var valCnt = 0f
        val evCal = Calendar.getInstance()

        for (ev in events.take(2200)) {
            if (ev.listenedMs < 25_000L) continue
            evCal.timeInMillis = ev.tsMs
            val evHr = evCal.get(Calendar.HOUR_OF_DAY)
            val slotMatch = when {
                slot.containsHour(evHr) -> 1.0f
                slot.containsHour((evHr + 1) % 24) || slot.containsHour((evHr + 23) % 24) -> 0.42f
                else -> 0.10f
            }
            val ageDays = ((now - ev.tsMs).coerceAtLeast(0L) / 86_400_000f)
            val w = slotMatch * (1f / (1f + ageDays / 40f)) * (ev.listenedMs / 150_000f).coerceIn(0.6f, 1.3f)
            val tr = byId[ev.trackId]
            if (tr != null) trackHistW[tr.id] = (trackHistW[tr.id] ?: 0f) + w
            val pArt = splitTrackArtists(ev.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (pArt.isNotEmpty() && pArt != "unknown") artW[pArt] = (artW[pArt] ?: 0f) + w
            val g = tr?.let { GenreStore.genreFor(it, genreMap) }?.ifEmpty { GenreStore.normalizeGenre(ev.genre) }
                ?: GenreStore.normalizeGenre(ev.genre)
            if (g.isNotEmpty()) genreW[g] = (genreW[g] ?: 0f) + w
            if (tr != null) {
                if (tr.bpm > 45f) { bpmAcc += tr.bpm * w; bpmCnt += w }
                energyAcc += tr.energy * w; energyCnt += w
                TrackMoodStore.moodFor(tr, moodMap)?.let { tm ->
                    valAcc += tm.valence * w; valCnt += w
                    tm.tags.forEach { tag -> moodW[tag] = (moodW[tag] ?: 0f) + w }
                }
            }
        }

        val sortedGenres = genreW.entries.sortedByDescending { it.value }.map { it.key }
        val sortedMoods = moodW.entries.sortedByDescending { it.value }.map { it.key }
        val focusGenre = sortedGenres.firstOrNull().orEmpty()
        val focusMoods = if (sortedMoods.isNotEmpty()) {
            val primary = sortedMoods.first()
            val second = sortedMoods.firstOrNull { it != primary && TrackMoodStore.moodTagCompatibility(primary, it) >= 0.45f }
            listOfNotNull(primary, second)
        } else emptyList()

        val targetBpm = if (bpmCnt > 0.5f) bpmAcc / bpmCnt else 0f
        val targetEnergy = if (energyCnt > 0.5f) (energyAcc / energyCnt).coerceIn(0.15f, 0.92f) else slot.defaultEnergy
        val targetValence = if (valCnt > 0.5f) (valAcc / valCnt).coerceIn(0.12f, 0.88f) else slot.defaultValence

        val seedScored = ArrayList<Pair<Track, Float>>(allTracks.size)
        for (tr in allTracks) {
            val hw = trackHistW[tr.id] ?: 0f
            val gHit = if (focusGenre.isNotEmpty() && GenreStore.genreFor(tr, genreMap).equals(focusGenre, true)) 2.5f else 0f
            val mHit = TrackMoodStore.moodFor(tr, moodMap)?.let { tm ->
                if (focusMoods.any { it in tm.tags }) 2.2f else 0f
            } ?: 0f
            val sc = hw + gHit + mHit + rng.nextFloat() * 1.4f
            seedScored.add(tr to (if (sc.isFinite()) sc else 0f))
        }
        seedScored.sortByDescending { it.second }
        val leadSeed = seedScored.first().first
        val anchors = seedScored.drop(1).take(4).map { it.first }
        val graphQ = TasteGraph.prepareQuery(leadSeed, anchors, allTracks)

        val maxArtW = artW.values.maxOrNull()?.coerceAtLeast(0.5f) ?: 1f
        val twelveHrsAgo = now - 12L * 3_600_000L
        val sevenDaysAgo = now - 7L * 86_400_000L

        val scored = ArrayList<Pair<Track, Float>>(allTracks.size)
        for (tr in allTracks) {
            var s = rng.nextFloat() * 14f
            val pArt = splitTrackArtists(tr.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val trGenre = GenreStore.genreFor(tr, genreMap)
            val tm = TrackMoodStore.moodFor(tr, moodMap)
            val st = stats[tr.id]

            if (pArt.isNotEmpty()) {
                val aw = artW[pArt] ?: 0f
                if (aw > 0f) s += ((aw / maxArtW) * 18f).coerceAtMost(18f)
            }
            if (focusGenre.isNotEmpty() && trGenre.isNotEmpty()) {
                s += GenreStore.genreCompatibility(focusGenre, trGenre) * 24f
            }
            if (tm != null) {
                val vDiff = abs(tm.valence - targetValence)
                s += (1f - vDiff.coerceIn(0f, 1f)) * 18f
                if (focusMoods.isNotEmpty()) {
                    var bestM = 0f
                    for (fm in focusMoods) {
                        for (cm in tm.tags) {
                            val sim = TrackMoodStore.moodTagCompatibility(fm, cm)
                            if (sim > bestM) bestM = sim
                        }
                    }
                    s += bestM * 22f
                }
            }
            s += (1f - abs(tr.energy - targetEnergy).coerceIn(0f, 1f)) * 12f
            if (targetBpm > 50f && tr.bpm > 45f) {
                val bDiff = abs(tr.bpm - targetBpm) / targetBpm
                if (bDiff <= 0.22f) s += (1f - bDiff / 0.22f) * 10f
            }
            val gScore = TasteGraph.scoreCandidate(graphQ, tr, allowDrift = false) * 0.9f
            if (gScore.isFinite()) s += gScore
            if (tr.id in favIds) s += 7f
            val lp = st?.lastPlayedMs ?: 0L
            when {
                lp > twelveHrsAgo -> s -= 16f
                lp in 1L..sevenDaysAgo -> s += 8f
                lp == 0L -> s += 5f
            }
            scored.add(tr to (if (s.isFinite()) s else 0f))
        }
        scored.sortByDescending { it.second }

        val targetCount = minOf(30, allTracks.size)
        val picked = ArrayList<Track>(targetCount)
        val artCounts = HashMap<String, Int>()
        for ((tr, _) in scored) {
            if (picked.size >= targetCount) break
            val pArt = splitTrackArtists(tr.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val cnt = artCounts[pArt] ?: 0
            if (pArt.isNotEmpty() && cnt >= 2 && scored.size > targetCount * 2) continue
            picked.add(tr)
            if (pArt.isNotEmpty()) artCounts[pArt] = cnt + 1
        }
        if (picked.size < targetCount) {
            val used = picked.mapTo(HashSet()) { it.id }
            for ((tr, _) in scored) {
                if (picked.size >= targetCount) break
                if (used.add(tr.id)) picked.add(tr)
            }
        }

        val ordered = ArrayList<Track>(picked.size)
        if (picked.isNotEmpty()) {
            val rem = picked.toMutableList()
            var cur = rem.removeAt(0)
            ordered.add(cur)
            while (rem.isNotEmpty()) {
                val curM = TrackMoodStore.moodFor(cur, moodMap)
                val curArt = splitTrackArtists(cur.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                var bestIdx = 0
                var bestCost = Float.MAX_VALUE
                for (i in rem.indices) {
                    val cand = rem[i]
                    val cArt = splitTrackArtists(cand.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                    var cost = abs(cand.energy - cur.energy) * 2.0f
                    if (cur.bpm > 45f && cand.bpm > 45f) cost += (abs(cand.bpm - cur.bpm) / 140f).coerceAtMost(1.2f)
                    val cM = TrackMoodStore.moodFor(cand, moodMap)
                    if (curM != null && cM != null) cost += abs(cM.valence - curM.valence) * 2.4f
                    if (cArt.isNotEmpty() && cArt == curArt) cost += 3.5f
                    if (cost < bestCost) { bestCost = cost; bestIdx = i }
                }
                cur = rem.removeAt(bestIdx)
                ordered.add(cur)
            }
        }
        return ordered
    }

    private fun composeSnapshot(
        ordered: List<Track>,
        slot: DaylistSlot,
        dow: Int,
        genreMap: Map<String, String>,
        moodMap: Map<String, TrackMood>,
        en: Boolean
    ): DaylistSnapshot {
        val nextTxt = if (en) "Next at " + slot.nextHourLabel else "Обновится в " + slot.nextHourLabel
        val selMoodCounts = LinkedHashMap<String, Int>()
        val selGenreCounts = LinkedHashMap<String, Int>()
        for (tr in ordered) {
            TrackMoodStore.moodFor(tr, moodMap)?.tags?.forEach { selMoodCounts[it] = (selMoodCounts[it] ?: 0) + 1 }
            val g = GenreStore.genreFor(tr, genreMap)
            if (g.isNotEmpty()) selGenreCounts[g] = (selGenreCounts[g] ?: 0) + 1
        }
        val topMoods = selMoodCounts.entries.sortedByDescending { it.value }.take(2).map { it.key }
        val topGenre = selGenreCounts.entries.sortedByDescending { it.value }.firstOrNull()?.key.orEmpty()

        val dowName = dayOfWeekLabel(dow, en)
        val title = buildDynamicTitle(topMoods, topGenre, slot, dowName, en)
        val badge = if (en) (dowName + " " + slot.enLabel.lowercase(Locale.ROOT)).replaceFirstChar { it.uppercase() }
        else slot.ruLabel + " " + dowName

        val displayTags = ArrayList<String>(3)
        topMoods.forEach { displayTags.add(TrackMoodStore.displayMood(it, en)) }
        if (topGenre.isNotEmpty() && displayTags.size < 3) displayTags.add(GenreStore.displayGenre(topGenre, en))

        val bpms = ordered.mapNotNull { it.bpm.takeIf { b -> b > 45f } }
        val avgBpm = if (bpms.isNotEmpty()) bpms.average().roundToInt() else 0

        val covers = ArrayList<Track>(4)
        val covArts = HashSet<String>()
        for (tr in ordered) {
            val a = splitTrackArtists(tr.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (a.isEmpty() || covArts.add(a)) covers.add(tr)
            if (covers.size >= 4) break
        }
        if (covers.size < 4) {
            val usedCov = covers.mapTo(HashSet()) { it.id }
            for (tr in ordered) {
                if (usedCov.add(tr.id)) covers.add(tr)
                if (covers.size >= 4) break
            }
        }

        val sub = buildString {
            append(ordered.size).append(if (en) " tracks" else " треков")
            if (avgBpm > 0) append(" · ~").append(avgBpm).append(" BPM")
            append(" · ").append(nextTxt)
        }
        return DaylistSnapshot(slot, title, badge, sub, displayTags, ordered, covers, avgBpm, nextTxt)
    }

    private fun buildDynamicTitle(
        topMoods: List<String>,
        topGenre: String,
        slot: DaylistSlot,
        dowName: String,
        en: Boolean
    ): String {
        val m1 = topMoods.getOrNull(0)
        val m2 = topMoods.getOrNull(1)
        val gDisp = if (topGenre.isNotEmpty()) GenreStore.displayGenre(topGenre, en) else ""
        return if (en) {
            val a1 = m1?.let { MOOD_ADJ_EN[it] }.orEmpty()
            val a2 = m2?.let { MOOD_ADJ_EN[it] }.orEmpty()
            val core = when {
                a1.isNotEmpty() && gDisp.isNotEmpty() -> a1 + " " + gDisp.lowercase(Locale.ROOT)
                a1.isNotEmpty() && a2.isNotEmpty() -> a1 + " & " + a2
                gDisp.isNotEmpty() -> gDisp.lowercase(Locale.ROOT)
                else -> "personal mix"
            }
            (core + " · " + dowName + " " + slot.enLabel.lowercase(Locale.ROOT)).replaceFirstChar { it.uppercase() }
        } else {
            val a1 = m1?.let { MOOD_ADJ_RU[it] }.orEmpty()
            val m2Disp = m2?.let { TrackMoodStore.displayMood(it, false).lowercase(Locale.ROOT) }.orEmpty()
            when {
                a1.isNotEmpty() && gDisp.isNotEmpty() -> a1 + " " + gDisp
                a1.isNotEmpty() && m2Disp.isNotEmpty() -> a1 + " вайб и " + m2Disp
                gDisp.isNotEmpty() -> gDisp + " · " + slot.ruLabel.lowercase(Locale.ROOT)
                else -> slot.ruLabel + " · твой микс"
            }
        }
    }
}
