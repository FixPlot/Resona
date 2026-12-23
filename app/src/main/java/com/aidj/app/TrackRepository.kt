package com.aidj.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

enum class FolderMode { AUTO, ALL, CUSTOM }

@Immutable
data class AudioFolder(
    val path: String,
    val displayName: String,
    val trackCount: Int
)

@Immutable
data class Track(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val fileName: String,
    val bpm: Float = 0f,
    val key: String = "",
    val energy: Float = 0.5f,
    val lufs: Float = -14f,
    val cueInMs: Long = 0L,
    val cueOutMs: Long = 0L,
    val waveform: String = "",
    val folderPath: String = "",
    val album: String = "",
    val beatMs: Long = -1L,
    val introBass: Float = 0.5f,
    val outroBass: Float = 0.5f,
    val peak: Float = 0f,
    val wfVer: Int = 0,
    val midOutMs: Long = 0L,
    val earlyInMs: Long = 0L,
    val structVer: Int = 0,
    val isRadio: Boolean = false,
    val artworkUrl: String = "",
    val genre: String = "",
    val dateAddedSec: Long = 0L,
    val isRemoteJam: Boolean = false,
    val jamOwnerName: String = "",
    val jamLyricsUrl: String = "",
)

object TrackRepository {
    private const val PREF_FOLDERS = "ai_dj_folders"
    private val indexLock = Any()
    private var cachedIndexRoot: JSONObject? = null
    private val JUNK_SEGMENTS = setOf(
        "alarms", "notifications", "ringtones", "callrecordings", "call recordings",
        "sound_recorder", "voicerecorder", "voice recorder", "whatsapp voice notes", "dcim"
    )

    private fun isJunkAutoFolder(folder: String): Boolean {
        val low = folder.lowercase()
        if (low.startsWith("android/data") || low.startsWith("android/obb")) return true
        if (low.contains("miui/sound_recorder") || low.contains("recordings/call")) return true
        return low.split('/').any { it in JUNK_SEGMENTS }
    }

    fun getFolderMode(ctx: Context): FolderMode {
        val p = ctx.applicationContext.getSharedPreferences(PREF_FOLDERS, Context.MODE_PRIVATE)
        return runCatching { FolderMode.valueOf(p.getString("mode", "AUTO")!!) }.getOrDefault(FolderMode.AUTO)
    }

    fun getSelectedFolders(ctx: Context): Set<String> {
        val p = ctx.applicationContext.getSharedPreferences(PREF_FOLDERS, Context.MODE_PRIVATE)
        return p.getStringSet("selected", emptySet())
            ?.map { if (it == RuStrings.internalStorage || it == EnStrings.internalStorage) "" else it }
            ?.toSet() ?: emptySet()
    }

    fun setFolders(ctx: Context, mode: FolderMode, selected: Set<String>) {
        val p = ctx.applicationContext.getSharedPreferences(PREF_FOLDERS, Context.MODE_PRIVATE)
        p.edit()
            .putString("mode", mode.name)
            .putStringSet("selected", HashSet(selected))
            .apply()
    }

    fun folderSummary(ctx: Context): String {
        val str = AppStrings.current()
        return when (getFolderMode(ctx)) {
            FolderMode.AUTO -> str.autoSpotifyLabel
            FolderMode.ALL -> str.allFolders
            FolderMode.CUSTOM -> {
                val s = getSelectedFolders(ctx)
                when (s.size) {
                    0 -> str.allFolders
                    1 -> s.first().ifBlank { str.internalStorage }.substringAfterLast('/')
                    else -> "${str.selectedCountPrefix}${s.size}"
                }
            }
        }
    }

    fun importIndexFromUri(context: Context, uri: Uri): Int {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return 0
        val root = JSONObject(text)
        synchronized(indexLock) {
            cachedIndexRoot = root
            writeIndexAtomically(context, root)
        }
        return root.length()
    }

    fun mergeIndexEntries(context: Context, entries: Map<String, JSONObject>) {
        if (entries.isEmpty()) return
        synchronized(indexLock) {
            val root = loadRawIndexJson(context)
            entries.forEach { (k, v) -> root.put(k, v) }
            writeIndexAtomically(context, root)
        }
    }

    fun saveManualDjMeta(context: Context, track: Track, bpm: Float, key: String, cueInMs: Long, cueOutMs: Long, midOutMs: Long) {
        synchronized(indexLock) {
            val root = loadRawIndexJson(context)
            val k = indexKey(track)
            val obj = root.optJSONObject(k) ?: root.optJSONObject(track.fileName) ?: JSONObject()
            obj.put("bpm", if (bpm > 0f) ((bpm * 10.0).toInt()) / 10.0 else 0.0)
            obj.put("key", key)
            obj.put("cue_in", cueInMs.coerceAtLeast(0L) / 1000.0)
            obj.put("cue_out", cueOutMs.coerceAtLeast(0L) / 1000.0)
            obj.put("mid_out", midOutMs.coerceAtLeast(0L) / 1000.0)
            root.put(k, obj)
            writeIndexAtomically(context, root)
        }
    }

    fun indexKey(folderPath: String, fileName: String): String =
        if (folderPath.isNotBlank()) "$folderPath/$fileName" else fileName
    fun indexKey(t: Track): String = indexKey(t.folderPath, t.fileName)

    fun applyMeta(t: Track, meta: JSONObject): Track = t.copy(
        bpm = meta.optDouble("bpm", t.bpm.toDouble()).toFloat(),
        key = meta.optString("key", t.key),
        energy = meta.optDouble("energy", t.energy.toDouble()).toFloat(),
        lufs = meta.optDouble("lufs", t.lufs.toDouble()).toFloat(),
        cueInMs = ((meta.optDouble("cue_in", t.cueInMs / 1000.0)) * 1000.0).toLong(),
        cueOutMs = ((meta.optDouble("cue_out", t.cueOutMs / 1000.0)) * 1000.0).toLong(),
        waveform = meta.optString("peaks", t.waveform),
        beatMs = if (meta.has("beat_ms")) meta.optLong("beat_ms", 0L) else t.beatMs,
        introBass = meta.optDouble("intro_bass", t.introBass.toDouble()).toFloat(),
        outroBass = meta.optDouble("outro_bass", t.outroBass.toDouble()).toFloat(),
        peak = meta.optDouble("peak", t.peak.toDouble()).toFloat(),
        wfVer = meta.optInt("wf_v", t.wfVer),
        midOutMs = ((meta.optDouble("mid_out", t.midOutMs / 1000.0)) * 1000.0).toLong(),
        earlyInMs = ((meta.optDouble("early_in", t.earlyInMs / 1000.0)) * 1000.0).toLong(),
        structVer = meta.optInt("struct_v", t.structVer),
    )

    private fun writeIndexAtomically(context: Context, root: JSONObject) {
        val target = File(context.filesDir, "dj_index.json")
        val tmp = File(context.filesDir, "dj_index.json.tmp")
        val payload = root.toString()
        tmp.writeText(payload)
        if (!tmp.renameTo(target)) {
            target.writeText(payload)
            tmp.delete()
        }
    }

    private fun loadRawIndexJson(context: Context): JSONObject {
        cachedIndexRoot?.let { return it }
        val musicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        val candidates = listOf(
            File(context.filesDir, "dj_index.json"),
            File(musicDir, "dj_index.json"),
            File(musicDir, "SpotifyFLAC/dj_index.json")
        )
        for (f in candidates) {
            try {
                if (f.exists() && f.canRead() && f.length() > 2) {
                    return JSONObject(f.readText()).also { cachedIndexRoot = it }
                }
            } catch (_: Exception) {}
        }
        return JSONObject().also { cachedIndexRoot = it }
    }

    fun clearIndexCache() {
        synchronized(indexLock) {
            cachedIndexRoot = null
        }
    }

    fun scanTracks(context: Context): List<Track> {
        TrackMetaStore.ensureLoaded(context)
        val indexMap = loadIndex(context)
        val mode = getFolderMode(context)
        val selected = getSelectedFolders(context)
        return when {
            mode == FolderMode.ALL -> queryAudio(context, onlySpotifyFlac = false, allowedFolders = null, indexMap = indexMap)
            mode == FolderMode.CUSTOM && selected.isNotEmpty() -> {
                queryAudio(context, onlySpotifyFlac = false, allowedFolders = selected, indexMap = indexMap)
            }
            else -> {
                val spotify = queryAudio(context, onlySpotifyFlac = true, allowedFolders = null, indexMap = indexMap)
                if (spotify.isNotEmpty()) spotify
                else {
                    val clean = queryAudio(context, onlySpotifyFlac = false, allowedFolders = null, indexMap = indexMap, excludeJunk = true)
                    clean.ifEmpty { queryAudio(context, onlySpotifyFlac = false, allowedFolders = null, indexMap = indexMap) }
                }
            }
        }
    }

    private fun loadIndex(context: Context): Map<String, JSONObject> {
        val map = HashMap<String, JSONObject>()
        synchronized(indexLock) {
            val root = loadRawIndexJson(context)
            val keys = root.keys()
            while (keys.hasNext()) { val k = keys.next(); root.optJSONObject(k)?.let { map[k] = it } }
        }
        return map
    }

    private fun extractFolder(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return if (Build.VERSION.SDK_INT >= 29) {
            raw.trim().trim('/')
        } else {
            val parent = File(raw).parent ?: ""
            val root = Environment.getExternalStorageDirectory().absolutePath
            parent.removePrefix(root).trim('/')
        }
    }

    fun listAudioFolders(ctx: Context): List<AudioFolder> {
        val counts = HashMap<String, Int>()
        val pathCol = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(pathCol),
            "${MediaStore.Audio.Media.DURATION} > 15000",
            null,
            null
        )?.use { c ->
            val pI = c.getColumnIndex(pathCol)
            if (pI >= 0) {
                while (c.moveToNext()) {
                    val folder = extractFolder(c.getString(pI))
                    counts[folder] = (counts[folder] ?: 0) + 1
                }
            }
        }
        val rootLabel = AppStrings.current().internalStorage
        return counts.entries
            .map { (path, cnt) -> AudioFolder(path, if (path.isBlank()) rootLabel else path.substringAfterLast('/'), cnt) }
            .sortedWith(compareByDescending<AudioFolder> { it.trackCount }.thenBy { it.path.lowercase() })
    }

    private fun queryAudio(
        ctx: Context,
        onlySpotifyFlac: Boolean,
        allowedFolders: Set<String>?,
        indexMap: Map<String, JSONObject>,
        excludeJunk: Boolean = false
    ): List<Track> {
        val list = ArrayList<Track>()
        val pathCol = if (Build.VERSION.SDK_INT >= 29) MediaStore.Audio.Media.RELATIVE_PATH else @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA
        val proj = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.DATE_ADDED)
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.Audio.Media.GENRE)
            add(pathCol)
        }.toTypedArray()

        val sel = if (onlySpotifyFlac) "$pathCol LIKE ? AND ${MediaStore.Audio.Media.DURATION} > 15000"
        else "${MediaStore.Audio.Media.DURATION} > 15000"
        val args = if (onlySpotifyFlac) arrayOf("%SpotifyFLAC%") else null

        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null
        )?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val fnI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            val pathI = c.getColumnIndex(pathCol)
            val albI = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val addI = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val genI = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.GENRE) else -1
            while (c.moveToNext()) {
                val folder = if (pathI >= 0) extractFolder(c.getString(pathI)) else ""
                if (allowedFolders != null && folder !in allowedFolders) continue
                if (excludeJunk && isJunkAutoFolder(folder)) continue
                val id = c.getLong(idI)
                val fn = c.getString(fnI) ?: ""
                val dur = c.getLong(durI)
                val meta = indexMap[indexKey(folder, fn)] ?: indexMap[fn]
                val rawArt = c.getString(artI)
                val rawTit = c.getString(titI)
                val artist = if (rawArt.isNullOrBlank() || rawArt == "<unknown>") fn.substringBefore(" - ", "Unknown") else rawArt
                val title = if (rawTit.isNullOrBlank()) fn.substringBeforeLast(".") else rawTit
                list.add(
                    TrackMetaStore.applyOverride(
                    Track(
                        id = id,
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                        title = title, artist = artist, durationMs = dur, fileName = fn,
                        bpm = meta?.optDouble("bpm", 0.0)?.toFloat() ?: 0f,
                        key = meta?.optString("key", "") ?: "",
                        energy = meta?.optDouble("energy", 0.5)?.toFloat() ?: 0.5f,
                        lufs = meta?.optDouble("lufs", -14.0)?.toFloat() ?: -14f,
                        cueInMs = ((meta?.optDouble("cue_in", 0.0) ?: 0.0) * 1000).toLong(),
                        cueOutMs = ((meta?.optDouble("cue_out", 0.0) ?: 0.0) * 1000).toLong(),
                        waveform = meta?.optString("peaks", "") ?: "",
                        folderPath = folder,
                        album = if (albI >= 0) c.getString(albI)?.takeUnless { it.isBlank() || it == "<unknown>" } ?: "" else "",
                        beatMs = if (meta != null && meta.has("beat_ms")) meta.optLong("beat_ms", 0L) else -1L,
                        introBass = meta?.optDouble("intro_bass", 0.5)?.toFloat() ?: 0.5f,
                        outroBass = meta?.optDouble("outro_bass", 0.5)?.toFloat() ?: 0.5f,
                        peak = meta?.optDouble("peak", 0.0)?.toFloat() ?: 0f,
                        wfVer = meta?.optInt("wf_v", 0) ?: 0,
                        midOutMs = ((meta?.optDouble("mid_out", 0.0) ?: 0.0) * 1000.0).toLong(),
                        earlyInMs = ((meta?.optDouble("early_in", 0.0) ?: 0.0) * 1000.0).toLong(),
                        structVer = meta?.optInt("struct_v", 0) ?: 0,
                        genre = if (genI >= 0) c.getString(genI)?.takeUnless { it.isBlank() || it == "<unknown>" } ?: "" else "",
                        dateAddedSec = if (addI >= 0) c.getLong(addI) else 0L,
                    )
                    )
                )
            }
        }
        return list
    }

    private fun parseCamelotPacked(k: String): Int {
        val len = k.length
        if (len !in 2..3) return -1
        val last = k[len - 1]
        val mode = when (last) { 'A', 'a' -> 0; 'B', 'b' -> 1; else -> return -1 }
        var num = 0
        for (i in 0 until len - 1) {
            val d = k[i] - '0'
            if (d !in 0..9) return -1
            num = num * 10 + d
        }
        return if (num in 1..12) (num shl 1) or mode else -1
    }

    private fun camelotScore(k1: String, k2: String): Float {
        val c1 = parseCamelotPacked(k1); if (c1 < 0) return 0f
        val c2 = parseCamelotPacked(k2); if (c2 < 0) return 0f
        val n1 = c1 ushr 1; val m1 = c1 and 1
        val n2 = c2 ushr 1; val m2 = c2 and 1
        val step = (n2 - n1 + 12) % 12
        return when {
            n1 == n2 && m1 == m2 -> 24f
            (step == 1 || step == 11) && m1 == m2 -> 20f
            n1 == n2 && m1 != m2 -> 17f
            step == 2 && m1 == m2 -> 9f
            else -> 0f
        }
    }

    // 1 = Cyrillic, 2 = Latin, 0 = neutral/mixed
    private fun detectScript(t: Track): Int {
        var cyr = 0
        var lat = 0
        fun scan(s: String) {
            for (ch in s) {
                when (ch) {
                    in 'Ѐ'..'ӿ' -> cyr++
                    in 'A'..'Z', in 'a'..'z' -> lat++
                }
            }
        }
        scan(t.title)
        scan(t.artist)
        val total = cyr + lat
        if (total < 3) return 0
        if (cyr * 3 >= total * 2) return 1
        if (lat * 3 >= total * 2) return 2
        return 0
    }

    fun pickNext(
        current: Track?,
        pool: List<Track>,
        recent: Set<Long>,
        vibeShift: Boolean,
        discoveryMode: DjDiscoveryMode = DjDiscoveryMode.BALANCED,
        recentArtists: List<String> = emptyList(),
        ignoreTopPenalty: Boolean = false,
        vibeAnchor: List<Track> = emptyList(),
        allowDrift: Boolean = false
    ): Track? {
        if (pool.isEmpty()) return null
        val noCur = if (current != null && pool.size > 1) pool.filter { it.id != current.id } else pool
        val fresh = noCur.filter { it.id !in recent }.ifEmpty { noCur }
        val genreCache = GenreStore.artistGenres.value
        val curGenre = current?.let { GenreStore.genreFor(it, genreCache) }.orEmpty()
        val temp = when (discoveryMode) {
            DjDiscoveryMode.FRESH -> 19f
            DjDiscoveryMode.FAVORITES -> 9.5f
            DjDiscoveryMode.BALANCED -> 13.5f
        }

        if (current == null || vibeShift) {
            val diff = if (current != null) fresh.filter {
                val pArt = splitTrackArtists(it.artist).firstOrNull().orEmpty()
                val gOk = curGenre.isEmpty() || GenreStore.genreCompatibility(curGenre, GenreStore.genreFor(it, genreCache)) < 0.45f
                !it.artist.equals(current.artist, true) &&
                    recentArtists.take(4).none { ra -> ra.equals(pArt, true) } &&
                    (gOk || current.bpm <= 0f || it.bpm <= 0f || abs(it.bpm - current.bpm) > 14f)
            } else fresh
            val base = diff.ifEmpty { fresh }
            val scored = base.map { t ->
                t to (PlaybackStatsStore.scoreTrackRotation(t, pool.size, discoveryMode, recentArtists, ignoreTopPenalty, allowDrift = true) + (Math.random() * 16.0).toFloat())
            }
            return PlaybackStatsStore.weightedPick(scored, topK = 16, temperature = temp + 3f) ?: base.random()
        }

        // Rolling vibe anchor profile from recent tracks
        val anchorList = vibeAnchor.ifEmpty { listOf(current) }
        val anchorGenre = run {
            val counts = HashMap<String, Int>()
            for (tr in anchorList) {
                val g = GenreStore.genreFor(tr, genreCache)
                if (g.isNotEmpty()) counts[g] = (counts[g] ?: 0) + 1
            }
            counts.maxByOrNull { it.value }?.key ?: curGenre
        }
        var ancE = 0f; for (tr in anchorList) ancE += tr.energy; val anchorEnergy = ancE / anchorList.size
        val curScript = detectScript(current)

        val graphQuery = TasteGraph.prepareQuery(current, anchorList, pool)
        val moodCache = TrackMoodStore.trackMoods.value
        val curMood = TrackMoodStore.moodFor(current, moodCache)
        val anchorValence = if (moodCache.isNotEmpty()) {
            val vs = anchorList.mapNotNull { TrackMoodStore.moodFor(it, moodCache)?.valence }
            if (vs.isNotEmpty()) vs.average().toFloat() else curMood?.valence
        } else null
        val topK = 20
        val topT = arrayOfNulls<Track>(topK)
        val topS = FloatArray(topK) { Float.NEGATIVE_INFINITY }
        var found = 0
        val jitterMax = if (discoveryMode == DjDiscoveryMode.FRESH) 16.0 else if (allowDrift) 14.0 else 11.0
        val genreW = if (allowDrift) 20f else 33f
        val anchorW = if (allowDrift) 8f else 15f
        val bpmW = if (allowDrift) 26f else 38f

        for (t in fresh) {
            if (t.id == current.id) continue
            var score = (Math.random() * jitterMax).toFloat()

            val graphScore = TasteGraph.scoreCandidate(graphQuery, t, allowDrift)
            val candGenre = GenreStore.genreFor(t, genreCache)
            val genreCompat = GenreStore.genreCompatibility(curGenre, candGenre)
            val anchorCompat = if (anchorGenre.isNotEmpty() && anchorGenre != curGenre) {
                GenreStore.genreCompatibility(anchorGenre, candGenre)
            } else genreCompat

            // 1. Genre & rolling anchor coherence (personal TasteGraph bridges soften artificial genre walls)
            val bridgeRelax = if (graphScore >= 9f) 0.25f else if (graphScore >= 5f) 0.55f else 1f
            score += (if (genreCompat < 0f) genreCompat * bridgeRelax else genreCompat) * genreW
            score += (if (anchorCompat < 0f) anchorCompat * bridgeRelax else anchorCompat) * anchorW
            score += graphScore

            // 2. Energy flow (current + anchor + whiplash guard)
            val eDiff = abs(t.energy - current.energy)
            score += (1f - eDiff.coerceIn(0f, 1f)) * 16f
            score += (1f - abs(t.energy - anchorEnergy).coerceIn(0f, 1f)) * 8f
            if (eDiff > 0.34f) {
                score -= ((eDiff - 0.34f) / 0.34f).coerceAtMost(1.5f) * 14f
            }

            // 3. BPM matching: smooth DJ flow without trapping small libraries in one BPM island
            if (current.bpm > 0f && t.bpm > 0f) {
                val ratio = t.bpm / current.bpm
                val d1 = abs(ratio - 1f)
                val directScore = (1f - (d1 / 0.16f).coerceIn(0f, 1f)) * bpmW
                val allowHalfDouble = (curGenre.isEmpty() || candGenre.isEmpty() || genreCompat >= 0.25f) && eDiff <= 0.24f
                val hdScore = if (allowHalfDouble) {
                    val dHd = minOf(abs(ratio - 0.5f), abs(ratio - 2f))
                    (1f - (dHd / 0.08f).coerceIn(0f, 1f)) * 20f
                } else 0f
                val bpmBonus = maxOf(directScore, hdScore)
                score += bpmBonus
                if (bpmBonus < 1f && d1 > 0.30f && !allowDrift) score -= 8f
            } else {
                score += 14f
            }

            // 4. Harmonic Camelot key
            score += camelotScore(current.key, t.key) * 0.75f

            // 5. Outro -> Intro bass handoff
            score += (1f - abs(current.outroBass - t.introBass).coerceIn(0f, 1f)) * 8f

            // 6. Soft script/language affinity
            if (curScript != 0 && !allowDrift) {
                val candScript = detectScript(t)
                if (candScript == curScript) score += 5f
                else if (candScript != 0) score -= 3f
            }

            // 6.5 Emotional valence & lyrics-mood coherence (guards against sad -> happy whiplash)
            if (curMood != null) {
                val candMood = TrackMoodStore.moodFor(t, moodCache)
                if (candMood != null) {
                    val vDiff = abs(candMood.valence - curMood.valence)
                    score += (1f - vDiff.coerceIn(0f, 1f)) * (if (allowDrift) 7f else 13f)
                    if (anchorValence != null) {
                        score += (1f - abs(candMood.valence - anchorValence).coerceIn(0f, 1f)) * (if (allowDrift) 3f else 6f)
                    }
                    if (!allowDrift && vDiff > 0.48f) {
                        score -= ((vDiff - 0.48f) / 0.52f).coerceAtMost(1f) * 18f
                    }
                    var bestTagSim = 0f
                    for (m1 in curMood.tags) {
                        for (m2 in candMood.tags) {
                            val sim = TrackMoodStore.moodTagCompatibility(m1, m2)
                            if (sim > bestTagSim) bestTagSim = sim
                        }
                    }
                    if (bestTagSim > 0f) score += bestTagSim * (if (allowDrift) 4f else 8f)
                }
            }

            // 7. Taste, daypart profile, session steering, anti-repeat & discovery
            score += PlaybackStatsStore.scoreTrackRotation(t, pool.size, discoveryMode, recentArtists, ignoreTopPenalty, allowDrift)

            var minIdx = 0
            for (i in 1 until topK) if (topS[i] < topS[minIdx]) minIdx = i
            if (score > topS[minIdx]) {
                if (topT[minIdx] == null) found++
                topS[minIdx] = score; topT[minIdx] = t
            }
        }
        if (found > 0) {
            val cands = ArrayList<Pair<Track, Float>>(found)
            for (i in 0 until topK) topT[i]?.let { cands.add(it to topS[i]) }
            return PlaybackStatsStore.weightedPick(cands, topK = topK, temperature = if (allowDrift) temp + 3.5f else temp)
        }
        return fresh.filter { !it.artist.equals(current.artist, true) }.ifEmpty { fresh }.random()
    }
}
