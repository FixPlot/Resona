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
    val preferredGenres: List<String> = emptyList(),
    val preferredAlbums: List<String> = emptyList(),
    val keywords: List<String> = emptyList(),
    val pinnedTrackIds: List<Long> = emptyList(),
    val preferLastFmTop: Boolean = false,
    val listFilter: String = "",
    val speech: String = "",
    val mixDirective: AiMixDirective? = null,
    val excludedGenres: List<String> = emptyList(),
    val valenceMin: Float? = null,
    val valenceMax: Float? = null,
    val preferredMoods: List<String> = emptyList(),
    val excludedMoods: List<String> = emptyList()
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

    private fun detectPromptGenres(prompt: String, availableGenres: Set<String>): Set<String> {
        val low = prompt.lowercase(Locale.ROOT).trim()
        if (low.isEmpty() || availableGenres.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        for (g in availableGenres) {
            val gl = g.lowercase(Locale.ROOT)
            val ru = GenreStore.displayGenre(g, isEn = false).lowercase(Locale.ROOT)
            if (low.contains(gl) || (ru.length >= 3 && low.contains(ru))) {
                out.add(g)
            }
        }
        val words = low.split(Regex("""[^\p{L}\p{N}&+-]+""")).filter { it.length >= 2 }
        for (i in words.indices) {
            val w1 = GenreStore.normalizeGenre(words[i])
            if (w1 in availableGenres) out.add(w1)
            if (i + 1 < words.size) {
                val w2 = GenreStore.normalizeGenre("${words[i]} ${words[i + 1]}")
                if (w2 in availableGenres) out.add(w2)
            }
        }
        return out
    }

    fun buildLibraryPromptContext(
        allTracks: List<Track>,
        prompt: String,
        avoidArtists: Set<String> = emptySet(),
        discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED
    ): String {
        val sb = StringBuilder()
        val lfm = LastFmStore.state.value.profile
        val lfmTop = lfm?.topArtistsOverall?.take(25)?.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) } ?: emptySet()
        val genreMap = GenreStore.artistGenres.value
        val moodMap = TrackMoodStore.trackMoods.value
        val promptLow = prompt.lowercase(Locale.ROOT).trim()
        val promptMood = TrackMoodStore.detectPromptMood(promptLow)
        val promptTokens = promptLow.split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }.distinct()

        // 1. Genres summary
        val byGenre = LinkedHashMap<String, Int>()
        for (t in allTracks) {
            val g = GenreStore.genreFor(t, genreMap)
            if (g.isNotEmpty()) byGenre[g] = (byGenre[g] ?: 0) + 1
        }
        val promptGenres = detectPromptGenres(promptLow, byGenre.keys)
        if (byGenre.isNotEmpty()) {
            val topGenres = byGenre.entries.sortedWith(
                Comparator { a, b ->
                    val aHit = if (a.key in promptGenres) 1 else 0
                    val bHit = if (b.key in promptGenres) 1 else 0
                    if (bHit != aHit) bHit - aHit else b.value - a.value
                }
            ).take(26)
            sb.append("Library genres (use exact names in 'genres' / 'excludeGenres'): ")
            sb.appendLine(topGenres.joinToString(", ") { "${it.key}(${it.value})" })
        }

        if (moodMap.isNotEmpty()) {
            val byMood = LinkedHashMap<String, Int>()
            for (tr in allTracks) {
                TrackMoodStore.moodFor(tr, moodMap)?.tags?.forEach { m -> byMood[m] = (byMood[m] ?: 0) + 1 }
            }
            if (byMood.isNotEmpty()) {
                val topMoods = byMood.entries.sortedByDescending { it.value }.take(24)
                sb.append("Library emotional moods (use exact names in 'moods' / 'excludeMoods'): ")
                sb.appendLine(topMoods.joinToString(", ") { "${it.key}(${it.value})" })
            }
        }

        // 2. Artists (prioritize prompt-matched artists, prompt-matched genres, and closely related genres)
        val artBuckets = LinkedHashMap<String, MutableList<Track>>()
        val artCanonical = HashMap<String, String>()
        for (t in allTracks) {
            for (a in splitTrackArtists(t.artist)) {
                if (a.equals("Unknown", true)) continue
                val k = a.lowercase(Locale.ROOT)
                artCanonical.putIfAbsent(k, a)
                artBuckets.getOrPut(k) { ArrayList() }.add(t)
            }
        }
        val artPrimaryGenre = HashMap<String, String>(artBuckets.size)
        val artRelevance = HashMap<String, Int>(artBuckets.size)
        for ((k, list) in artBuckets) {
            val g = genreMap[k]?.takeIf { it.isNotEmpty() }
                ?: list.firstNotNullOfOrNull { GenreStore.genreFor(it, genreMap).takeIf { s -> s.isNotEmpty() } }.orEmpty()
            artPrimaryGenre[k] = g

            var rel = 0
            if (promptLow.isNotEmpty()) {
                if (k.length >= 2 && promptLow.contains(k)) rel += 100
                if (promptGenres.isNotEmpty()) {
                    val hasExactTrackGenre = g in promptGenres || list.any { GenreStore.genreFor(it, genreMap) in promptGenres }
                    if (hasExactTrackGenre) {
                        rel += 60
                    } else if (g.isNotEmpty()) {
                        val maxCompat = promptGenres.maxOfOrNull { pg -> GenreStore.genreCompatibility(g, pg) } ?: 0f
                        if (maxCompat >= 0.45f) rel += 25
                    }
                }
                if (promptTokens.isNotEmpty()) {
                    val hitTracks = list.count { t ->
                        val hay = "${t.title} ${t.album} ${t.folderPath}".lowercase(Locale.ROOT)
                        promptTokens.any { hay.contains(it) }
                    }
                    if (hitTracks > 0) rel += minOf(40, 15 + hitTracks * 5)
                }
                if (promptMood.isActive && moodMap.isNotEmpty()) {
                    var moodHits = 0
                    for (tr in list) {
                        val tm = TrackMoodStore.moodFor(tr, moodMap) ?: continue
                        val tagOk = promptMood.preferredMoods.isNotEmpty() && tm.tags.any { it in promptMood.preferredMoods }
                        val valOk = (promptMood.valenceMin == null || tm.valence >= promptMood.valenceMin) &&
                            (promptMood.valenceMax == null || tm.valence <= promptMood.valenceMax)
                        if (tagOk || (promptMood.preferredMoods.isEmpty() && valOk)) moodHits++
                    }
                    if (moodHits > 0) rel += minOf(55, 22 + moodHits * 6)
                }
            }
            artRelevance[k] = rel
        }

        val stMap = PlaybackStatsStore.stats.value
        val rotSeed = (System.currentTimeMillis() / 180_000L).toInt()
        val freshBuckets = artBuckets.entries.filter {
            it.key !in avoidArtists || (artRelevance[it.key] ?: 0) >= 50
        }.ifEmpty { artBuckets.entries.toList() }

        val sortedBuckets = freshBuckets.sortedWith(Comparator { a, b ->
            val aRel = artRelevance[a.key] ?: 0
            val bRel = artRelevance[b.key] ?: 0
            if (bRel != aRel) return@Comparator bRel - aRel
            if (discoveryMode == DjDiscoveryMode.FRESH) {
                val aUnplayed = a.value.count { (stMap[it.id]?.playCount ?: 0) == 0 }
                val bUnplayed = b.value.count { (stMap[it.id]?.playCount ?: 0) == 0 }
                if (bUnplayed != aUnplayed) return@Comparator bUnplayed - aUnplayed
            }
            val aTop = if (a.key in lfmTop) 1 else 0
            val bTop = if (b.key in lfmTop) 1 else 0
            if (bTop != aTop) bTop - aTop else b.value.size - a.value.size
        })

        val relevantEntries = sortedBuckets.filter { (artRelevance[it.key] ?: 0) > 0 }
        val topArtists = if (relevantEntries.isNotEmpty()) {
            val prioritySlice = relevantEntries.take(90)
            val usedKeys = prioritySlice.mapTo(HashSet(prioritySlice.size)) { it.key }
            val rest = sortedBuckets.filter { it.key !in usedKeys }
            val fillerNeed = (135 - prioritySlice.size).coerceAtLeast(0)
            val filler = rest.take(minOf(20, fillerNeed)) +
                rest.drop(20).shuffled(kotlin.random.Random(rotSeed)).take((fillerNeed - 20).coerceAtLeast(0))
            (prioritySlice + filler).take(135)
        } else {
            val head = sortedBuckets.take(45)
            val tail = sortedBuckets.drop(45).shuffled(kotlin.random.Random(rotSeed)).take(85)
            (head + tail).take(130)
        }

        if (topArtists.isNotEmpty()) {
            sb.append("Library artists (use exact names in 'artists'): ")
            sb.appendLine(topArtists.joinToString("; ") { (k, list) ->
                val name = artCanonical[k] ?: k
                val bpms = list.mapNotNull { it.bpm.takeIf { b -> b > 0f } }
                val avgBpm = if (bpms.isNotEmpty()) bpms.average().toInt() else 0
                val avgE = (list.map { it.energy }.average() * 100).toInt()
                val g = artPrimaryGenre[k].orEmpty()
                val vals = if (moodMap.isNotEmpty()) list.mapNotNull { TrackMoodStore.moodFor(it, moodMap)?.valence } else emptyList()
                val avgV = if (vals.isNotEmpty()) (vals.average() * 100).toInt() else -1
                buildString {
                    append(name).append('(').append(list.size).append('t')
                    if (avgBpm > 0) append(',').append(avgBpm).append("bpm,e").append(avgE)
                    if (avgV >= 0) append(",v").append(avgV)
                    if (g.isNotEmpty()) append(',').append(g)
                    append(')')
                }
            })
        }

        // 3. Albums summary (multi-track albums + any album matching prompt)
        val albBuckets = LinkedHashMap<String, MutableList<Track>>()
        val albCanonical = HashMap<String, String>()
        for (t in allTracks) {
            val rawAlb = t.album.trim()
            if (rawAlb.isEmpty()) continue
            val k = rawAlb.lowercase(Locale.ROOT)
            albCanonical.putIfAbsent(k, rawAlb)
            albBuckets.getOrPut(k) { ArrayList() }.add(t)
        }
        val topAlbums = albBuckets.entries
            .filter { (k, l) -> l.size >= 2 || (promptLow.isNotEmpty() && promptLow.contains(k)) }
            .sortedWith(Comparator { a, b ->
                val aHit = if (promptLow.isNotEmpty() && promptLow.contains(a.key)) 2 else if (promptGenres.isNotEmpty() && a.value.any { GenreStore.genreFor(it, genreMap) in promptGenres }) 1 else 0
                val bHit = if (promptLow.isNotEmpty() && promptLow.contains(b.key)) 2 else if (promptGenres.isNotEmpty() && b.value.any { GenreStore.genreFor(it, genreMap) in promptGenres }) 1 else 0
                if (bHit != aHit) bHit - aHit else b.value.size - a.value.size
            })
            .take(40)
        if (topAlbums.isNotEmpty()) {
            sb.append("Library albums (use exact names in 'albums'): ")
            sb.appendLine(topAlbums.joinToString("; ") { (k, list) ->
                val albName = albCanonical[k] ?: k
                val leadArt = splitTrackArtists(list.first().artist).firstOrNull().orEmpty()
                if (leadArt.isNotEmpty() && !leadArt.equals("Unknown", true)) "$albName — $leadArt(${list.size}t)" else "$albName(${list.size}t)"
            })
        }

        // 4. User playlists
        val playlists = PlaylistStore.playlists.value.filter { it.tracks.isNotEmpty() }.take(12)
        if (playlists.isNotEmpty()) {
            sb.append("User playlists: ")
            sb.appendLine(playlists.joinToString(", ") { "${it.name}(${it.tracks.size}t)" })
        }

        // 5. Direct query, genre & emotional mood matches
        if (promptTokens.isNotEmpty() || promptGenres.isNotEmpty() || (promptMood.isActive && moodMap.isNotEmpty())) {
            val hits = allTracks.mapNotNull { t ->
                val g = GenreStore.genreFor(t, genreMap)
                val tm = TrackMoodStore.moodFor(t, moodMap)
                val hay = "${t.artist} ${t.title} ${t.album} ${t.folderPath} $g".lowercase(Locale.ROOT)
                var m = promptTokens.count { hay.contains(it) } * 2
                if (g in promptGenres) m += 3
                if (promptMood.isActive && tm != null) {
                    val exclHit = promptMood.excludedMoods.any { it in tm.tags }
                    if (!exclHit) {
                        val tagHits = promptMood.preferredMoods.count { it in tm.tags }
                        if (tagHits > 0) m += 3 + tagHits * 2
                        val vMinOk = promptMood.valenceMin == null || tm.valence >= promptMood.valenceMin
                        val vMaxOk = promptMood.valenceMax == null || tm.valence <= promptMood.valenceMax
                        if ((promptMood.valenceMin != null || promptMood.valenceMax != null) && vMinOk && vMaxOk) m += 3
                    }
                }
                if (m > 0) m to t else null
            }.sortedWith(
                compareByDescending<Pair<Int, Track>> { it.first }
                    .thenBy { tr ->
                        if (promptMood.valenceMax != null) (TrackMoodStore.moodFor(tr.second, moodMap)?.valence ?: 0.5f)
                        else if (promptMood.valenceMin != null) -(TrackMoodStore.moodFor(tr.second, moodMap)?.valence ?: 0.5f)
                        else -tr.second.energy
                    }
            ).take(30).map { it.second }
            if (hits.isNotEmpty()) {
                sb.appendLine("Direct matches in library (you can put IDs in 'pickIds'):")
                hits.forEach { t ->
                    val b = if (t.bpm > 0f) ", ${t.bpm.toInt()}bpm" else ""
                    val g = GenreStore.genreFor(t, genreMap).takeIf { it.isNotEmpty() }?.let { ", $it" }.orEmpty()
                    val tm = TrackMoodStore.moodFor(t, moodMap)
                    val mv = tm?.let { ", v${(it.valence * 100).toInt()} [${it.tags.joinToString(",")}]" }.orEmpty()
                    val alb = t.album.trim().takeIf { it.isNotEmpty() }?.let { " [$it]" }.orEmpty()
                    sb.appendLine("[id=${t.id}] ${t.artist} — ${t.title}$alb (e${(t.energy * 100).toInt()}$b$g$mv)")
                }
            }
        }
        return sb.toString().trim()
    }

    fun parseMixDirectiveFields(o: JSONObject, sourceTrackId: Long = -1L, targetTrackId: Long = -1L): AiMixDirective? {
        val style = o.optString("mixStyle", "").trim().uppercase(Locale.ROOT).let {
            runCatching { AiMixStyle.valueOf(it) }.getOrNull()
        }
        val exit = o.optString("exitPoint", "").trim().uppercase(Locale.ROOT).let {
            runCatching { MixExitPoint.valueOf(it) }.getOrNull()
        }
        val entry = o.optString("entryPoint", "").trim().uppercase(Locale.ROOT).let {
            runCatching { MixEntryPoint.valueOf(it) }.getOrNull()
        }
        val bars = if (o.has("bars") && !o.isNull("bars")) o.optInt("bars", -1).takeIf { it in 2..16 } else null
        val speech = o.optString("speech", "").replace(Regex("""[*_`#"]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim()
        if (style == null && exit == null && entry == null && bars == null) return null
        return AiMixDirective(sourceTrackId, targetTrackId, style, exit, entry, bars, speech)
    }

    fun parseMixDirectiveJson(rawText: String, sourceTrackId: Long, targetTrackId: Long): AiMixDirective? {
        val cleaned = rawText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val sIdx = cleaned.indexOf('{'); val eIdx = cleaned.lastIndexOf('}')
        if (sIdx < 0 || eIdx <= sIdx) return null
        return runCatching {
            parseMixDirectiveFields(JSONObject(cleaned.substring(sIdx, eIdx + 1)), sourceTrackId, targetTrackId)
        }.getOrNull()
    }

    fun parseGeminiJson(rawText: String, originalPrompt: String, allTracks: List<Track>): DjMoodPlan? {
        val cleaned = rawText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val sIdx = cleaned.indexOf('{'); val eIdx = cleaned.lastIndexOf('}')
        if (sIdx < 0 || eIdx <= sIdx) return null
        return runCatching {
            val o = JSONObject(cleaned.substring(sIdx, eIdx + 1))
            val validIds = allTracks.mapTo(HashSet()) { it.id }
            fun strList(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.optString(it).trim() }.filter { it.isNotEmpty() }.distinct() } ?: emptyList()
            fun genreList(k: String) = strList(k).map { g -> GenreStore.normalizeGenre(g).ifEmpty { g } }.distinct()
            var bMin = if (!o.isNull("bpmMin")) o.optDouble("bpmMin", 0.0).toFloat().takeIf { it in 50f..230f } else null
            var bMax = if (!o.isNull("bpmMax")) o.optDouble("bpmMax", 0.0).toFloat().takeIf { it in 50f..230f } else null
            if (bMin != null && bMax != null && bMin > bMax) { val t = bMin; bMin = bMax; bMax = t }
            var eMin = if (!o.isNull("energyMin")) o.optDouble("energyMin", -1.0).toFloat().takeIf { it in 0f..1f } else null
            var eMax = if (!o.isNull("energyMax")) o.optDouble("energyMax", -1.0).toFloat().takeIf { it in 0f..1f } else null
            if (eMin != null && eMax != null && eMin > eMax) { val t = eMin; eMin = eMax; eMax = t }
            val pickIds = ArrayList<Long>()
            o.optJSONArray("pickIds")?.let { a -> for (i in 0 until a.length()) { val id = a.optLong(i, -1L); if (id in validIds && id !in pickIds) pickIds.add(id) } }
            fun moodList(k: String) = strList(k).map { TrackMoodStore.normalizeMood(it) }.filter { it.isNotEmpty() }.distinct()
            var vMin = if (!o.isNull("valenceMin")) o.optDouble("valenceMin", -1.0).let { if (it > 1.0 && it <= 100.0) it / 100.0 else it }.toFloat().takeIf { it in 0f..1f } else null
            var vMax = if (!o.isNull("valenceMax")) o.optDouble("valenceMax", -1.0).let { if (it > 1.0 && it <= 100.0) it / 100.0 else it }.toFloat().takeIf { it in 0f..1f } else null
            if (vMin != null && vMax != null && vMin > vMax) { val tmp = vMin; vMin = vMax; vMax = tmp }
            val prefMoods = moodList("moods")
            val exclMoods = moodList("excludeMoods").filter { it !in prefMoods }
            val prefGenres = genreList("genres")
            val exclGenres = genreList("excludeGenres").filter { eg -> prefGenres.none { it.equals(eg, true) } }
            DjMoodPlan(
                prompt = originalPrompt.trim(),
                label = o.optString("label", "").trim().take(28).ifEmpty { deriveShortLabel(originalPrompt) },
                bpmMin = bMin, bpmMax = bMax, energyMin = eMin, energyMax = eMax,
                preferredArtists = strList("artists"),
                excludedArtists = strList("excludeArtists"),
                preferredGenres = prefGenres,
                preferredAlbums = strList("albums"),
                keywords = strList("keywords"),
                pinnedTrackIds = pickIds,
                preferLastFmTop = o.optBoolean("preferLastFmTop", false),
                listFilter = o.optString("listFilter", "").trim().lowercase(Locale.ROOT).takeIf { it in setOf("recent", "top", "unplayed", "forgotten", "new", "favorites") } ?: "",
                speech = o.optString("speech", "").replace(Regex("""[*_`#"]"""), "").replace("\n", " ").replace(Regex("""\s+"""), " ").trim(),
                mixDirective = parseMixDirectiveFields(o),
                excludedGenres = exclGenres,
                valenceMin = vMin,
                valenceMax = vMax,
                preferredMoods = prefMoods,
                excludedMoods = exclMoods
            )
        }.getOrNull()
    }

    fun parseLocalFallback(prompt: String, allTracks: List<Track>): DjMoodPlan {
        val low = prompt.lowercase(Locale.ROOT).trim()
        val genreMap = GenreStore.artistGenres.value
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
        val moodHint = TrackMoodStore.detectPromptMood(low)
        when {
            listOf("днб", "dnb", "drum and bass", "драм", "liquid", "нейро").any { low.contains(it) } -> { bMin = bMin ?: 158f; bMax = bMax ?: 188f; eMin = eMin ?: 0.58f }
            listOf("чилл", "спокой", "ноч", "тих", "медлен", "сон", "chill", "calm", "night", "sleep", "slow", "ambient", "lofi").any { low.contains(it) } -> { eMax = eMax ?: 0.58f; bMax = bMax ?: 132f }
            listOf("драйв", "бодр", "быстр", "кач", "энерг", "рейв", "спорт", "мощн", "гонк", "racing", "hype", "fast", "drive", "gym", "hard", "energy", "banger").any { low.contains(it) } -> { eMin = eMin ?: 0.64f; bMin = bMin ?: 122f }
            listOf("фокус", "учеб", "работ", "код", "фон", "focus", "study", "work", "coding", "flow").any { low.contains(it) } -> { eMin = eMin ?: 0.25f; eMax = eMax ?: 0.74f }
        }
        val preferLfm = listOf("listenbrainz", "листен", "last.fm", "ласт", "топ", "хит", "top", "best").any { low.contains(it) }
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
        val allArtists = allTracks.flatMap { splitTrackArtists(it.artist) }.distinctBy { it.lowercase(Locale.ROOT) }
        val artists = allArtists.filter { a -> val al = a.lowercase(Locale.ROOT); al.length >= 2 && (low.contains(al) || tokens.any { it.length >= 4 && al.contains(it) }) }.take(12)
        val allGenres = allTracks.mapNotNull { GenreStore.genreFor(it, genreMap).takeIf { g -> g.isNotEmpty() } }.toSet()
        val genres = detectPromptGenres(low, allGenres).take(6)
        val albums = allTracks.map { it.album.trim() }.filter { it.length >= 3 }.distinctBy { it.lowercase(Locale.ROOT) }
            .filter { alb -> val al = alb.lowercase(Locale.ROOT); low.contains(al) }.take(6)
        val pinned = if (tokens.isNotEmpty()) allTracks.mapNotNull { t -> val h = tokens.count { "${t.artist} ${t.title} ${t.album}".lowercase(Locale.ROOT).contains(it) }; if (h > 0) h to t.id else null }.sortedByDescending { it.first }.take(6).map { it.second } else emptyList()
        return DjMoodPlan(
            prompt = prompt.trim(), label = deriveShortLabel(prompt),
            bpmMin = bMin, bpmMax = bMax, energyMin = eMin, energyMax = eMax,
            preferredArtists = artists, excludedArtists = emptyList(),
            preferredGenres = genres, preferredAlbums = albums,
            keywords = tokens.take(6), pinnedTrackIds = pinned,
            preferLastFmTop = preferLfm, listFilter = listFilter,
            valenceMin = moodHint.valenceMin, valenceMax = moodHint.valenceMax,
            preferredMoods = moodHint.preferredMoods, excludedMoods = moodHint.excludedMoods
        )
    }

    private fun deriveShortLabel(prompt: String): String {
        val c = prompt.trim().replace(Regex("""\s+"""), " ")
        return (if (c.length <= 22) c else c.split(' ').take(3).joinToString(" ").take(24)).replaceFirstChar { it.uppercase() }
    }

    fun scoreTrack(
        t: Track,
        plan: DjMoodPlan,
        lfmArtists: Set<String>,
        lfmTracks: Set<String>,
        genreMap: Map<String, String> = GenreStore.artistGenres.value,
        moodMap: Map<String, TrackMood> = TrackMoodStore.trackMoods.value
    ): Float {
        var score = 0f
        val artLow = t.artist.lowercase(Locale.ROOT)
        val splitArts = splitTrackArtists(t.artist).map { it.lowercase(Locale.ROOT) }
        val titLow = t.title.lowercase(Locale.ROOT)
        val albLow = t.album.trim().lowercase(Locale.ROOT)
        val trGenreCanon = GenreStore.genreFor(t, genreMap)
        val trGenre = trGenreCanon.lowercase(Locale.ROOT)
        val hay = "$artLow $titLow $albLow ${t.folderPath.lowercase(Locale.ROOT)} $trGenre"

        if (plan.excludedArtists.any { ex -> val el = ex.lowercase(Locale.ROOT); artLow.contains(el) || splitArts.any { it == el } }) return -500f
        if (plan.excludedGenres.isNotEmpty() && trGenreCanon.isNotEmpty()) {
            val isExcludedGenre = plan.excludedGenres.any { eg ->
                val normEg = GenreStore.normalizeGenre(eg).ifEmpty { eg }
                trGenreCanon.equals(normEg, true) || trGenre == eg.lowercase(Locale.ROOT)
            }
            if (isExcludedGenre) return -500f
        }

        val pinIdx = plan.pinnedTrackIds.indexOf(t.id)
        val isPinned = pinIdx >= 0
        if (isPinned) score += (165f - pinIdx * 10f).coerceAtLeast(105f)

        var matchedArtist = false
        if (plan.preferredArtists.isNotEmpty()) {
            val aIdx = plan.preferredArtists.indexOfFirst { pa ->
                val pl = pa.lowercase(Locale.ROOT)
                artLow == pl || splitArts.any { it == pl || it.contains(pl) || pl.contains(it) }
            }
            if (aIdx >= 0) {
                matchedArtist = true
                score += if (aIdx == 0) 98f else (82f - aIdx * 1.5f).coerceAtLeast(54f)
            }
        }

        var matchedAlbum = false
        if (plan.preferredAlbums.isNotEmpty() && albLow.isNotEmpty()) {
            if (plan.preferredAlbums.any { pa -> val pl = pa.lowercase(Locale.ROOT); albLow == pl || albLow.contains(pl) || pl.contains(albLow) }) {
                matchedAlbum = true
                score += 92f
            }
        }

        if (plan.preferredGenres.isNotEmpty()) {
            if (trGenreCanon.isNotEmpty()) {
                var bestCompat = -1f
                for (pg in plan.preferredGenres) {
                    val normPg = GenreStore.normalizeGenre(pg).ifEmpty { pg }
                    val c = if (trGenreCanon.equals(normPg, true) || trGenre.contains(pg.lowercase(Locale.ROOT)) || pg.lowercase(Locale.ROOT).contains(trGenre)) {
                        1f
                    } else {
                        GenreStore.genreCompatibility(trGenreCanon, normPg)
                    }
                    if (c > bestCompat) bestCompat = c
                }
                score += when {
                    bestCompat >= 0.99f -> 115f
                    bestCompat >= 0.50f -> 45f * bestCompat
                    bestCompat >= 0.15f -> if (matchedArtist || matchedAlbum || isPinned) 0f else -18f
                    else -> if (matchedArtist || matchedAlbum || isPinned) -15f else -95f
                }
            } else if (!matchedArtist && !matchedAlbum && !isPinned) {
                score -= 30f
            }
        }

        if (plan.keywords.isNotEmpty()) {
            score += (plan.keywords.count { it.length >= 3 && hay.contains(it.lowercase(Locale.ROOT)) } * 26f).coerceAtMost(64f)
        }

        val strictBpm = plan.preferredGenres.isNotEmpty() || plan.preferredArtists.isNotEmpty() || plan.preferredAlbums.isNotEmpty()
        if ((plan.bpmMin != null || plan.bpmMax != null) && t.bpm > 0f) {
            val lo = plan.bpmMin ?: 40f; val hi = plan.bpmMax ?: 240f
            val d1 = if (t.bpm < lo) lo - t.bpm else if (t.bpm > hi) t.bpm - hi else 0f
            val directBpmScore = if (d1 <= 0.1f) 42f else (42f - d1 * 1.4f).coerceAtLeast(-35f)
            if (strictBpm) {
                score += directBpmScore
            } else {
                var hdBest = Float.MAX_VALUE
                for (c in floatArrayOf(t.bpm * 2f, t.bpm * 0.5f)) {
                    val d = if (c < lo) lo - c else if (c > hi) c - hi else 0f
                    if (d < hdBest) hdBest = d
                }
                val hdScore = if (hdBest <= 0.1f) 18f else (18f - hdBest * 1.2f).coerceAtLeast(-35f)
                score += maxOf(directBpmScore, hdScore)
            }
        }

        if (plan.energyMin != null || plan.energyMax != null) {
            val lo = plan.energyMin ?: 0f; val hi = plan.energyMax ?: 1f
            val d = if (t.energy < lo) lo - t.energy else if (t.energy > hi) t.energy - hi else 0f
            score += if (d <= 0.001f) 30f else (30f - d * 130f).coerceAtLeast(-30f)
        }

        // Emotional valence & lyrics-aware mood tags
        val hasMoodFilter = plan.preferredMoods.isNotEmpty() || plan.excludedMoods.isNotEmpty() || plan.valenceMin != null || plan.valenceMax != null
        if (hasMoodFilter) {
            val tm = TrackMoodStore.moodFor(t, moodMap)
            if (tm != null) {
                val exactMoodHits = plan.preferredMoods.count { it in tm.tags }
                val exclMoodHit = plan.excludedMoods.any { it in tm.tags }
                if (exclMoodHit && exactMoodHits == 0 && !isPinned) return -500f

                if (plan.preferredMoods.isNotEmpty()) {
                    if (exactMoodHits > 0) {
                        score += (92f + (exactMoodHits - 1) * 24f).coerceAtMost(134f)
                    } else {
                        var bestSim = 0f
                        for (pm in plan.preferredMoods) {
                            for (cm in tm.tags) {
                                val sim = TrackMoodStore.moodTagCompatibility(pm, cm)
                                if (sim > bestSim) bestSim = sim
                            }
                        }
                        score += when {
                            bestSim >= 0.60f -> bestSim * 52f
                            bestSim >= 0.35f -> bestSim * 22f
                            else -> if (matchedArtist || matchedAlbum || isPinned) -12f else -42f
                        }
                    }
                }
                if (plan.valenceMin != null || plan.valenceMax != null) {
                    val vLo = plan.valenceMin ?: 0f
                    val vHi = plan.valenceMax ?: 1f
                    val vd = if (tm.valence < vLo) vLo - tm.valence else if (tm.valence > vHi) tm.valence - vHi else 0f
                    score += if (vd <= 0.001f) 68f else (68f - vd * 250f).coerceAtLeast(-110f)
                }
            } else if (moodMap.isNotEmpty() && !isPinned && !matchedArtist && !matchedAlbum) {
                score -= 18f
            }
        }
        if (plan.preferLastFmTop) {
            if (artLow in lfmArtists || splitArts.any { it in lfmArtists }) score += 48f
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
        val genreMap = GenreStore.artistGenres.value
        val moodMap = TrackMoodStore.trackMoods.value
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

        val scored = basePool.filter { it.id != excludeTrackId }
            .map { it to scoreTrack(it, plan, lfmArt, lfmTrk, genreMap, moodMap) }
            .filter { it.second > -200f }
            .sortedByDescending { it.second }
        if (scored.isEmpty()) return basePool

        val hasFocusedSelector = plan.listFilter.isNotEmpty() ||
            plan.preferredAlbums.isNotEmpty() ||
            plan.preferredGenres.isNotEmpty() ||
            plan.preferredArtists.isNotEmpty() ||
            plan.pinnedTrackIds.isNotEmpty() ||
            plan.preferredMoods.isNotEmpty() ||
            plan.valenceMin != null ||
            plan.valenceMax != null

        val best = scored.first().second
        val cut = when {
            plan.preferredGenres.isNotEmpty() && best >= 90f -> (best * 0.45f).coerceAtLeast(55f)
            hasFocusedSelector && best >= 85f -> (best * 0.48f).coerceAtLeast(42f)
            best >= 90f -> (best * 0.42f).coerceAtLeast(25f)
            best >= 40f -> (best * 0.50f).coerceAtLeast(15f)
            else -> best - 12f
        }
        val strong = scored.filter { it.second >= cut && (best <= 0f || it.second > 0f) }.map { it.first }
        if (strong.isNotEmpty()) {
            val minKeep = if (hasFocusedSelector) 1 else minOf(12, scored.size)
            if (strong.size >= minKeep) return strong
        }
        val positive = scored.filter { it.second > 0f }.map { it.first }
        if (positive.isNotEmpty()) {
            return if (hasFocusedSelector) positive.take(minOf(24, positive.size)) else positive.take(minOf(12, positive.size))
        }
        return scored.take(minOf(12, scored.size)).map { it.first }
    }

    fun pickOpeningTrack(
        allTracks: List<Track>,
        plan: DjMoodPlan,
        currentTrackId: Long?,
        extraExcludedIds: Set<Long> = emptySet(),
        recentArtists: List<String> = emptyList(),
        discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED
    ): Track? {
        if (allTracks.isEmpty()) return null
        val cooldownIds = PlaybackStatsStore.getRecentCooldownIds(allTracks, 0.65f) + extraExcludedIds + setOfNotNull(currentTrackId)
        val ignoreTop = plan.preferLastFmTop || plan.listFilter == "top" || plan.listFilter == "favorites"
        val ranked = filterAndRankPool(allTracks, plan, currentTrackId)
        val nonCurAll = if (currentTrackId != null && allTracks.size > 1) allTracks.filter { it.id != currentTrackId } else allTracks
        val basePool = ranked.filter { it.id !in cooldownIds }
            .ifEmpty { ranked }
            .ifEmpty { nonCurAll.filter { it.id !in cooldownIds } }
            .ifEmpty { nonCurAll }
        if (basePool.isEmpty()) return allTracks.first()

        (plan.pinnedTrackIds.firstOrNull { id -> id !in cooldownIds && basePool.any { it.id == id } }
            ?: plan.pinnedTrackIds.firstOrNull { id -> id != currentTrackId && ranked.any { it.id == id } })
            ?.let { pid -> return ranked.first { it.id == pid } }

        val lead = plan.preferredArtists.firstOrNull()?.lowercase(Locale.ROOT)
        val leadPool = if (!lead.isNullOrEmpty()) {
            basePool.filter { t ->
                val al = t.artist.lowercase(Locale.ROOT)
                al == lead || splitTrackArtists(t.artist).any { it.equals(lead, true) } || al.contains(lead)
            }
        } else emptyList()
        val candidates = leadPool.ifEmpty { basePool }
        val lfm = LastFmStore.state.value.profile
        val lfmArt = buildSet { lfm?.topArtistsOverall?.forEach { add(it.name.lowercase(Locale.ROOT)) }; lfm?.topArtistsMonth?.forEach { add(it.name.lowercase(Locale.ROOT)) } }
        val lfmTrk = buildSet {
            lfm?.topTracksOverall?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
            lfm?.topTracksMonth?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
            lfm?.lovedTracks?.forEach { add("${it.artist.lowercase(Locale.ROOT)}::${it.title.lowercase(Locale.ROOT)}") }
        }
        val genreMap = GenreStore.artistGenres.value
        val moodMap = TrackMoodStore.trackMoods.value
        val scored = candidates.map { t ->
            val base = scoreTrack(t, plan, lfmArt, lfmTrk, genreMap, moodMap)
            val rot = PlaybackStatsStore.scoreTrackRotation(t, allTracks.size, discoveryMode, recentArtists, ignoreTop)
            t to (base + rot + (Math.random() * 14.0).toFloat())
        }.sortedByDescending { it.second }
        return PlaybackStatsStore.weightedPick(scored, topK = 8) ?: candidates.random()
    }
}
