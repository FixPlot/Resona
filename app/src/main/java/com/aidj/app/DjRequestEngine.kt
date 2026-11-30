package com.aidj.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class DjMoodPlan(
    val prompt: String,
    val label: String,
    val bpmMin: Float? = null,
    val bpmMax: Float? = null,
    val energyMin: Float? = null,
    val energyMax: Float? = null,
    val preferredArtists: List<String> = emptyList(),
    val excludedArtists: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val pinnedTrackIds: List<Long> = emptyList(),
    val preferLastFmTop: Boolean = false,
    val listFilter: String = "",
    val speech: String = ""
)

object DjRequestEngine {
    private const val PREF_NAME = "ai_dj_voice"
    private const val KEY_HISTORY = "dj_req_history"

    fun loadHistory(ctx: Context): List<String> {
        val raw = ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { arr.optString(it).trim() }.filter { it.isNotEmpty() }.take(6)
        }.getOrDefault(emptyList())
    }

    fun saveHistory(ctx: Context, prompt: String) {
        val clean = prompt.trim(); if (clean.length < 2) return
        val next = (listOf(clean) + loadHistory(ctx).filterNot { it.equals(clean, true) }).take(6)
        val arr = JSONArray().apply { next.forEach { put(it) } }
        ctx.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun buildLibraryPromptContext(allTracks: List<Track>, prompt: String): String {
        val sb = StringBuilder()
        val lfm = LastFmStore.state.value.profile
        val lfmTop = lfm?.topArtistsOverall?.take(25)?.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) } ?: emptySet()
        val byArt = allTracks.groupBy { it.artist.trim() }
            .filterKeys { it.isNotEmpty() && !it.equals("Unknown", true) }
            .entries.sortedWith(Comparator { a, b ->
                val aTop = if (a.key.lowercase(Locale.ROOT) in lfmTop) 1 else 0
                val bTop = if (b.key.lowercase(Locale.ROOT) in lfmTop) 1 else 0
                if (bTop != aTop) bTop - aTop else b.value.size - a.value.size
            }).take(140)
        if (byArt.isNotEmpty()) {
            sb.append("Library artists (use exact names in 'artists'): ")
            sb.appendLine(byArt.joinToString("; ") { (art, list) ->
                val bpms = list.mapNotNull { it.bpm.takeIf { b -> b > 0f } }
                val avgBpm = if (bpms.isNotEmpty()) bpms.average().toInt() else 0
                val avgE = (list.map { it.energy }.average() * 100).toInt()
                if (avgBpm > 0) "$art(${list.size}t,${avgBpm}bpm,e$avgE)" else "$art(${list.size}t)"
            })
        }
        val tokens = prompt.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }.distinct()
        if (tokens.isNotEmpty()) {
            val hits = allTracks.mapNotNull { t ->
                val hay = "${t.artist} ${t.title} ${t.album} ${t.folderPath}".lowercase(Locale.ROOT)
                val m = tokens.count { hay.contains(it) }
                if (m > 0) m to t else null
            }.sortedByDescending { it.first }.take(25).map { it.second }
            if (hits.isNotEmpty()) {
                sb.appendLine("Direct matches in library (you can put IDs in 'pickIds'):")
                hits.forEach { t ->
                    val b = if (t.bpm > 0f) ", ${t.bpm.toInt()}bpm" else ""
                    sb.appendLine("[id=${t.id}] ${t.artist} — ${t.title} (e${(t.energy * 100).toInt()}$b)")
                }
            }
        }
        return sb.toString().trim()
    }

    fun parseGeminiJson(rawText: String, originalPrompt: String, allTracks: List<Track>): DjMoodPlan? {
        val cleaned = rawText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val sIdx = cleaned.indexOf('{'); val eIdx = cleaned.lastIndexOf('}')
        if (sIdx < 0 || eIdx <= sIdx) return null
        return runCatching {
            val o = JSONObject(cleaned.substring(sIdx, eIdx + 1))
            val validIds = allTracks.mapTo(HashSet()) { it.id }
            fun strList(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.optString(it).trim() }.filter { it.isNotEmpty() }.distinct() } ?: emptyList()
            var bMin = if (!o.isNull("bpmMin")) o.optDouble("bpmMin", 0.0).toFloat().takeIf { it in 50f..230f } else null
            var bMax = if (!o.isNull("bpmMax")) o.optDouble("bpmMax", 0.0).toFloat().takeIf { it in 50f..230f } else null
            if (bMin != null && bMax != null && bMin > bMax) { val t = bMin; bMin = bMax; bMax = t }
            var eMin = if (!o.isNull("energyMin")) o.optDouble("energyMin", -1.0).toFloat().takeIf { it in 0f..1f } else null
            var eMax = if (!o.isNull("energyMax")) o.optDouble("energyMax", -1.0).toFloat().takeIf { it in 0f..1f } else null
            if (eMin != null && eMax != null && eMin > eMax) { val t = eMin; eMin = eMax; eMax = t }
            val pickIds = ArrayList<Long>()
            o.optJSONArray("pickIds")?.let { a -> for (i in 0 until a.length()) { val id = a.optLong(i, -1L); if (id in validIds && id !in pickIds) pickIds.add(id) } }
            DjMoodPlan(
                prompt = originalPrompt.trim(),
                label = o.optString("label", "").trim().take(28).ifEmpty { deriveShortLabel(originalPrompt) },
                bpmMin = bMin, bpmMax = bMax, energyMin = eMin, energyMax = eMax,
                preferredArtists = strList("artists"), excludedArtists = strList("excludeArtists"),
                keywords = strList("keywords"), pinnedTrackIds = pickIds,
                preferLastFmTop = o.optBoolean("preferLastFmTop", false),
                listFilter = o.optString("listFilter", "").trim().lowercase(Locale.ROOT).takeIf { it in setOf("recent", "top", "unplayed", "forgotten", "new", "favorites") } ?: "",
                speech = o.optString("speech", "").replace(Regex("""[*_`#"]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
            )
        }.getOrNull()
    }

    fun parseLocalFallback(prompt: String, allTracks: List<Track>): DjMoodPlan {
        val low = prompt.lowercase(Locale.ROOT).trim()
        var bMin: Float? = null; var bMax: Float? = null; var eMin: Float? = null; var eMax: Float? = null
        val rngM = Regex("""(\d{2,3})\s*[-–..]+\s*(\d{2,3})""").find(low)
        val plusM = Regex("""(\d{2,3})\s*\+""").find(low)
        val oneM = Regex("""(\d{2,3})\s*(?:bpm|бпм|уд)""").find(low)
        when {
            rngM != null -> {
                val a = rngM.groupValues[1].toFloatOrNull()?.coerceIn(60f, 220f)
                val b = rngM.groupValues[2].toFloatOrNull()?.coerceIn(60f, 220f)
                if (a != null && b != null) { bMin = minOf(a, b); bMax = maxOf(a, b) }
            }
            plusM != null -> bMin = plusM.groupValues[1].toFloatOrNull()?.coerceIn(60f, 210f)
            oneM != null -> oneM.groupValues[1].toFloatOrNull()?.coerceIn(60f, 220f)?.let { bMin = (it - 12f).coerceAtLeast(60f); bMax = (it + 12f).coerceAtMost(220f) }
        }
        when {
            listOf("днб", "dnb", "drum and bass", "драм", "liquid", "нейро").any { low.contains(it) } -> { bMin = bMin ?: 158f; bMax = bMax ?: 188f; eMin = eMin ?: 0.58f }
            listOf("чилл", "спокой", "ноч", "тих", "медлен", "сон", "груст", "chill", "calm", "night", "sleep", "slow", "sad", "ambient", "lofi").any { low.contains(it) } -> { eMax = eMax ?: 0.58f; bMax = bMax ?: 132f }
            listOf("драйв", "бодр", "быстр", "кач", "энерг", "рейв", "спорт", "мощн", "hype", "fast", "drive", "gym", "hard", "energy", "banger").any { low.contains(it) } -> { eMin = eMin ?: 0.65f; bMin = bMin ?: 130f }
            listOf("фокус", "учеб", "работ", "код", "фон", "focus", "study", "work", "coding", "flow").any { low.contains(it) } -> { eMin = eMin ?: 0.25f; eMax = eMax ?: 0.74f }
        }
        val preferLfm = listOf("last.fm", "ласт", "топ", "хит", "top", "best").any { low.contains(it) }
        val listFilter = when {
            listOf("не слушал", "непрослуш", "не играл", "ни разу", "unplayed", "not played", "never played").any { low.contains(it) } -> "unplayed"
            listOf("забыт", "давно не", "пылит", "forgotten", "dusty").any { low.contains(it) } -> "forgotten"
            listOf("недавн", "последн", "недавно слушал", "recent").any { low.contains(it) } -> "recent"
            listOf("новые трек", "новинк", "свежедобав", "new tracks", "recently added", "freshly added").any { low.contains(it) } -> "new"
            listOf("избран", "сердечк", "favorites", "favourites", "liked").any { low.contains(it) } -> "favorites"
            listOf("топ 100", "локальный топ", "чаще всего", "most played", "top 100").any { low.contains(it) } -> "top"
            else -> ""
        }
        val tokens = low.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }
        val artists = allTracks.map { it.artist }.distinct().filter { a -> val al = a.lowercase(Locale.ROOT); al.length >= 2 && (low.contains(al) || tokens.any { it.length >= 4 && al.contains(it) }) }.take(12)
        val pinned = if (tokens.isNotEmpty()) allTracks.mapNotNull { t -> val h = tokens.count { "${t.artist} ${t.title}".lowercase(Locale.ROOT).contains(it) }; if (h > 0) h to t.id else null }.sortedByDescending { it.first }.take(6).map { it.second } else emptyList()
        return DjMoodPlan(prompt.trim(), deriveShortLabel(prompt), bMin, bMax, eMin, eMax, artists, emptyList(), tokens.take(6), pinned, preferLfm, listFilter)
    }

    private fun deriveShortLabel(prompt: String): String {
        val c = prompt.trim().replace(Regex("""\s+"""), " ")
        return (if (c.length <= 22) c else c.split(' ').take(3).joinToString(" ").take(24)).replaceFirstChar { it.uppercase() }
    }

    fun scoreTrack(t: Track, plan: DjMoodPlan, lfmArtists: Set<String>, lfmTracks: Set<String>): Float {
        var score = 0f
        val artLow = t.artist.lowercase(Locale.ROOT); val titLow = t.title.lowercase(Locale.ROOT)
        val hay = "$artLow $titLow ${t.album.lowercase(Locale.ROOT)} ${t.folderPath.lowercase(Locale.ROOT)}"
        val pinIdx = plan.pinnedTrackIds.indexOf(t.id)
        if (pinIdx >= 0) score += (160f - pinIdx * 10f).coerceAtLeast(100f)
        if (plan.excludedArtists.any { artLow.contains(it.lowercase(Locale.ROOT)) }) return -500f
        if (plan.preferredArtists.isNotEmpty()) {
            val aIdx = plan.preferredArtists.indexOfFirst { pa -> val pl = pa.lowercase(Locale.ROOT); artLow == pl || artLow.contains(pl) || pl.contains(artLow) }
            if (aIdx >= 0) score += if (aIdx == 0) 95f else (78f - aIdx * 1.5f).coerceAtLeast(52f)
        }
        if (plan.keywords.isNotEmpty()) score += (plan.keywords.count { it.length >= 3 && hay.contains(it.lowercase(Locale.ROOT)) } * 28f).coerceAtMost(70f)
        if ((plan.bpmMin != null || plan.bpmMax != null) && t.bpm > 0f) {
            val lo = plan.bpmMin ?: 40f; val hi = plan.bpmMax ?: 240f
            var bestD = Float.MAX_VALUE
            for (c in floatArrayOf(t.bpm, t.bpm * 2f, t.bpm * 0.5f)) { val d = if (c < lo) lo - c else if (c > hi) c - hi else 0f; if (d < bestD) bestD = d }
            score += if (bestD <= 0.1f) 42f else (42f - bestD * 1.4f).coerceAtLeast(-35f)
        }
        if (plan.energyMin != null || plan.energyMax != null) {
            val lo = plan.energyMin ?: 0f; val hi = plan.energyMax ?: 1f
            val d = if (t.energy < lo) lo - t.energy else if (t.energy > hi) t.energy - hi else 0f
            score += if (d <= 0.001f) 32f else (32f - d * 130f).coerceAtLeast(-30f)
        }
        if (plan.preferLastFmTop) {
            if (artLow in lfmArtists) score += 48f
            if ("$artLow::$titLow" in lfmTracks) score += 62f
        }
        return score
    }

    fun filterAndRankPool(allTracks: List<Track>, plan: DjMoodPlan, excludeTrackId: Long? = null): List<Track> {
        if (allTracks.isEmpty()) return emptyList()
        val lfm = LastFmStore.state.value.profile
        val lfmArt = buildSet { lfm?.topArtistsOverall?.forEach { add(it.name.lowercase(Locale.ROOT)) }; lfm?.topArtistsMonth?.forEach { add(it.name.lowercase(Locale.ROOT)) } }
        val lfmTrk = buildSet {
            lfm?.topTracksOverall?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
            lfm?.topTracksMonth?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
            lfm?.lovedTracks?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
        }
        val stMap = PlaybackStatsStore.stats.value
        val favIds = FavoritesStore.ids.value
        val nowMs = System.currentTimeMillis()
        val sevenDaysAgoMs = nowMs - 7L * 86400_000L
        val thirtyDaysAgoSec = (nowMs / 1000L) - 30L * 86400L

        val basePool = if (plan.listFilter.isNotEmpty()) {
            val filtered = when (plan.listFilter) {
                "unplayed" -> allTracks.filter { (stMap[it.id]?.playCount ?: 0) == 0 && (stMap[it.id]?.lastPlayedMs ?: 0L) == 0L }
                "forgotten" -> allTracks.filter { val lp = stMap[it.id]?.lastPlayedMs ?: 0L; lp in 1L..sevenDaysAgoMs }
                "recent" -> allTracks.filter { (stMap[it.id]?.lastPlayedMs ?: 0L) > 0L }.sortedByDescending { stMap[it.id]?.lastPlayedMs ?: 0L }.take(60)
                "top" -> allTracks.filter { (stMap[it.id]?.playCount ?: 0) > 0 }.sortedByDescending { stMap[it.id]?.playCount ?: 0 }.take(100)
                "favorites" -> allTracks.filter { it.id in favIds }
                "new" -> {
                    val last30 = allTracks.filter { it.dateAddedSec >= thirtyDaysAgoSec }.sortedByDescending { it.dateAddedSec }
                    if (last30.isNotEmpty() && last30.size < (allTracks.size * 0.6f).toInt().coerceAtLeast(30)) last30
                    else allTracks.sortedByDescending { it.dateAddedSec }.take(minOf(60, allTracks.size))
                }
                else -> emptyList()
            }
            filtered.ifEmpty { allTracks }
        } else allTracks

        val scored = basePool.filter { it.id != excludeTrackId }.map { it to scoreTrack(it, plan, lfmArt, lfmTrk) }.filter { it.second > -200f }.sortedByDescending { it.second }
        if (scored.isEmpty()) return basePool
        val best = scored.first().second
        val cut = when { best >= 90f -> (best * 0.42f).coerceAtLeast(25f); best >= 40f -> (best * 0.50f).coerceAtLeast(15f); else -> best - 12f }
        val strong = scored.filter { it.second >= cut }.map { it.first }
        val minKeep = if (plan.listFilter.isNotEmpty()) 1 else minOf(16, scored.size)
        return if (strong.size >= minKeep) strong else scored.take(minOf(16, scored.size)).map { it.first }
    }

    fun pickOpeningTrack(allTracks: List<Track>, plan: DjMoodPlan, currentTrackId: Long?): Track? {
        if (allTracks.isEmpty()) return null
        val ranked = filterAndRankPool(allTracks, plan, currentTrackId)
        if (ranked.isEmpty()) return allTracks.firstOrNull { it.id != currentTrackId } ?: allTracks.first()
        plan.pinnedTrackIds.firstOrNull { id -> id != currentTrackId && ranked.any { it.id == id } }?.let { pid -> return ranked.first { it.id == pid } }
        val lead = plan.preferredArtists.firstOrNull()?.lowercase(Locale.ROOT)
        if (!lead.isNullOrEmpty()) {
            val hits = ranked.filter { t -> val al = t.artist.lowercase(Locale.ROOT); al == lead || al.contains(lead) || lead.contains(al) }
            if (hits.isNotEmpty()) return hits.take(minOf(5, hits.size)).random()
        }
        return ranked.take(minOf(4, ranked.size)).random()
    }
}
