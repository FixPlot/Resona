package com.aidj.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

private data class RadioCandidate(
    val artist: String,
    val title: String,
    val album: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L,
    val ytVideoId: String = ""
)

object RadioEngine {
    private val _uiState = MutableStateFlow(RadioUiState())
    val uiState = _uiState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetchMutex = Mutex()
    private val likeFlushMutex = Mutex()

    private var appCtx: Context? = null
    private var fetchJob: Job? = null

    private val servedKeys = ConcurrentHashMap.newKeySet<String>()
    private val candidateQueue = ArrayDeque<RadioCandidate>()
    private var lastSeedKey = ""
    @Volatile private var lastFailReason = ""

    private val httpClient by lazy { AppHttp.shared }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx != null) return
        appCtx = app
        RadioStore.init(app)
        scope.launch {
            RadioStore.awaitLoaded()
            servedKeys.addAll(RadioStore.recentlyServedKeys(withinDays = 21))
            cleanTempFiles(app)
            refreshStats(app)
            if (RadioStore.pendingLikes.value.isNotEmpty()) flushPendingLikes()
        }
    }

    fun cacheDir(ctx: Context): File = File(ctx.cacheDir, "radio_cache").apply { mkdirs() }
    fun artFileFor(ctx: Context, trackId: Long): File = File(cacheDir(ctx), "art_" + abs(trackId) + ".jpg")
    fun lrcFileFor(ctx: Context, trackId: Long): File = File(cacheDir(ctx), "lrc_" + abs(trackId) + ".lrc")

    fun readRadioLrc(ctx: Context, trackId: Long): String? {
        val f = lrcFileFor(ctx, trackId)
        return runCatching { if (f.exists() && f.length() in 5..500_000) f.readText(Charsets.UTF_8) else null }.getOrNull()
    }

    fun stableRadioId(artist: String, title: String): Long {
        val k = RadioStore.normKey(artist, title)
        var h = -3750763034362895579L
        for (c in k) { h = h xor c.code.toLong(); h *= 1099511628211L }
        return -(abs(h % 900_000_000L) + 100_000L)
    }

    fun clearCandidates() {
        synchronized(candidateQueue) { candidateQueue.clear() }
        lastSeedKey = ""
    }

    fun ensurePrefetch(ctx: Context, seed: Track?, allTracks: List<Track>, moodPrompt: String, playNow: Boolean) {
        val app = ctx.applicationContext
        appCtx = app
        if (fetchJob?.isActive == true && !playNow) return
        if (playNow) fetchJob?.cancel()

        fetchJob = scope.launch {
            fetchMutex.withLock {
                RadioStore.awaitLoaded()
                if (!playNow && RadioStore.config.value.mode == RadioMode.OFF) return@withLock
                val en = AppStrings.current().isEn
                _uiState.update {
                    it.copy(
                        isFetching = true,
                        lastError = null,
                        statusNote = if (en) "Tuning wave..." else "Подбираю волну..."
                    )
                }
                try {
                    val knownKeys = buildKnownKeys(allTracks)
                    val seedKey = (seed?.artist.orEmpty() + "::" + seed?.title.orEmpty() + "::" + moodPrompt.trim()).lowercase(Locale.ROOT)
                    if (seedKey != lastSeedKey && synchronized(candidateQueue) { candidateQueue.size } < 3) {
                        lastSeedKey = seedKey
                        val fresh = fetchCandidates(seed, allTracks, moodPrompt, knownKeys)
                        synchronized(candidateQueue) {
                            fresh.forEach { c ->
                                val k = RadioStore.normKey(c.artist, c.title)
                                if (k.isNotEmpty() && k !in knownKeys) candidateQueue.addLast(c)
                            }
                        }
                    }
                    if (synchronized(candidateQueue) { candidateQueue.isEmpty() }) {
                        val fresh = fetchCandidates(seed, allTracks, moodPrompt, knownKeys)
                        synchronized(candidateQueue) { fresh.forEach { candidateQueue.addLast(it) } }
                    }

                    lastFailReason = ""
                    val qSize = synchronized(candidateQueue) { candidateQueue.size }
                    if (qSize == 0) lastFailReason = "no candidates (check internet/VPN)"
                    var builtTrack: Track? = null
                    var attempts = 0
                    while (attempts < 5 && builtTrack == null) {
                        ensureActive()
                        val cand = synchronized(candidateQueue) {
                            if (candidateQueue.isEmpty()) null else candidateQueue.removeFirst()
                        } ?: break
                        val k = RadioStore.normKey(cand.artist, cand.title)
                        if (k.isEmpty() || k in knownKeys || !servedKeys.add(k)) continue
                        attempts++
                        _uiState.update {
                            it.copy(statusNote = (if (en) "Loading: " else "Загружаю: ") + cand.artist + " — " + cand.title)
                        }
                        builtTrack = materializeRadioTrack(app, cand)
                    }

                    if (builtTrack != null) {
                        RadioStore.markServed(builtTrack.artist, builtTrack.title)
                        trimCache(app, protectedIds = setOf(builtTrack.id))
                        refreshStats(app)
                        _uiState.update {
                            it.copy(isFetching = false, statusNote = builtTrack.artist + " — " + builtTrack.title, lastError = null)
                        }
                        DjEngine.injectRadioTrack(builtTrack, playNow = playNow)
                    } else {
                        val baseMsg = if (en) "Couldn't load radio track" else "Не удалось загрузить радио-трек"
                        val detail = lastFailReason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""
                        _uiState.update { it.copy(isFetching = false, statusNote = "", lastError = baseMsg + detail) }
                    }
                } catch (e: CancellationException) {
                    _uiState.update { it.copy(isFetching = false) }
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(isFetching = false, statusNote = "", lastError = e.message?.take(120) ?: "Radio error") }
                }
            }
        }
    }

    fun likeTrack(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        val cfg = RadioStore.config.value
        RadioStore.markLiked(track.artist, track.title)
        LastFmStore.loveTrack(track)
        val hasServer = cfg.serverUrl.trim().isNotBlank() && cfg.serverKey.trim().isNotBlank()
        if (hasServer) RadioStore.enqueueLike(PendingRadioLike(RadioStore.normKey(track.artist, track.title), track.artist, track.title, track.album, track.durationMs, cfg.likeToSpotify, System.currentTimeMillis()))
        _uiState.update { it.copy(likedKeys = RadioStore.likedKeys.value, pendingLikesCount = RadioStore.pendingLikes.value.size, lastLikedTitle = track.artist + " — " + track.title) }
        val en = AppStrings.current().isEn
        val msg = when {
            !hasServer -> if (en) "Liked · wave tuned" else "Лайк · волна подстроена"
            cfg.likeToSpotify -> if (en) "Queued for FLAC + Spotify" else "В очередь на FLAC + Spotify"
            else -> if (en) "Queued for FLAC download" else "В очередь на скачивание FLAC"
        }
        AppToast.show(msg)
        if (hasServer) flushPendingLikes()
    }

    fun dislikeTrack(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        RadioStore.addDisliked(track.artist, track.title)
        val badArt = splitTrackArtists(track.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (badArt.isNotEmpty()) {
            synchronized(candidateQueue) {
                candidateQueue.removeAll { splitTrackArtists(it.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT) == badArt }
            }
        }
        scope.launch { deleteCachedFilesFor(app, track.id); refreshStats(app) }
        DjEngine.onRadioTrackDisliked(track.id)
    }

    fun clearCache(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            val activeIds = DjEngine.state.value.queue.filter { it.isRadio }.map { it.id }.toSet()
            cacheDir(app).listFiles()?.forEach { f ->
                if (activeIds.none { id -> f.name.contains(abs(id).toString()) }) runCatching { f.delete() }
            }
            refreshStats(app)
        }
    }

    fun clearDislikes() {
        RadioStore.clearDislikes()
        _uiState.update { it.copy(dislikedCount = 0) }
    }

    fun flushPendingLikes() {
        scope.launch {
            likeFlushMutex.withLock {
                val cfg = RadioStore.config.value
                val base = cfg.serverUrl.trim().trimEnd('/')
                val key = cfg.serverKey.trim()
                if (base.isBlank() || key.isBlank()) {
                    _uiState.update { it.copy(pendingLikesCount = RadioStore.pendingLikes.value.size) }
                    return@withLock
                }
                for (item in RadioStore.pendingLikes.value.toList()) {
                    val ok = runCatching {
                        val j = JSONObject()
                            .put("artist", item.artist).put("title", item.title)
                            .put("album", item.album).put("duration_ms", item.durationMs)
                            .put("add_to_spotify", item.addToSpotify)
                        val req = Request.Builder()
                            .url(base + "/api/radio/like")
                            .header("X-Radio-Key", key)
                            .post(j.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                            .build()
                        httpClient.newCall(req).execute().use { it.isSuccessful }
                    }.getOrDefault(false)
                    if (ok) {
                        RadioStore.removePendingLike(item.id)
                        _uiState.update { it.copy(pendingLikesCount = RadioStore.pendingLikes.value.size) }
                    } else break
                }
            }
        }
    }

    private fun buildKnownKeys(allTracks: List<Track>): Set<String> {
        val set = HashSet<String>(allTracks.size * 2 + 128)
        for (t in allTracks) {
            set.add(RadioStore.normKey(t.artist, t.title))
            val primary = t.artist.substringBefore(',').substringBefore(" feat").trim()
            if (primary.isNotEmpty()) set.add(RadioStore.normKey(primary, t.title))
        }
        set.addAll(servedKeys)
        set.addAll(RadioStore.recentlyServedKeys(withinDays = 21))
        set.addAll(RadioStore.likedKeys.value)
        return set
    }

    private fun pickDiverseSeeds(seed: Track?, allTracks: List<Track>): List<Pair<String, String>> {
        val seeds = ArrayList<Pair<String, String>>(4)
        val usedArts = HashSet<String>()
        fun addSeed(artist: String, title: String) {
            val a = artist.substringBefore(',').substringBefore(" feat").trim()
            val t = title.trim()
            if (a.isEmpty() || a.equals("Unknown", true) || t.isEmpty()) return
            if (usedArts.add(a.lowercase(Locale.ROOT))) seeds.add(a to t)
        }

        if (seed != null) addSeed(seed.artist, seed.title)
        RadioStore.recentLikedFeedback(6).shuffled().take(1).forEach { addSeed(it.artist, it.title) }

        val recentEvs = LocalStatsStore.events.value.take(120).filter { it.listenedMs >= 30_000L }
        recentEvs.shuffled().take(8).forEach { ev ->
            if (seeds.size < 3) addSeed(ev.artist, ev.title)
        }

        val favs = FavoritesStore.ids.value
        if (seeds.size < 3 && favs.isNotEmpty()) {
            allTracks.filter { it.id in favs }.shuffled().take(4).forEach { tr ->
                if (seeds.size < 3) addSeed(tr.artist, tr.title)
            }
        }
        if (seeds.size < 2 && allTracks.isNotEmpty()) {
            allTracks.shuffled().take(3).forEach { tr -> if (seeds.size < 3) addSeed(tr.artist, tr.title) }
        }
        return seeds
    }

    private fun fetchCandidates(seed: Track?, allTracks: List<Track>, moodPrompt: String, knownKeys: Set<String>): List<RadioCandidate> {
        val raw = ArrayList<RadioCandidate>(48)
        val seeds = pickDiverseSeeds(seed, allTracks)
        val aiCfg = AiDjStore.config.value

        // 1. Optional AI prompt curation (uses LocalStatsStore + Radio feedback, no Last.fm)
        if (aiCfg.effectiveDjKey.isNotBlank() && (moodPrompt.isNotBlank() || Math.random() < 0.65)) {
            raw.addAll(fetchGeminiCandidates(aiCfg, seed, allTracks, moodPrompt))
        }

        // 2. YouTube Music Automix Wave (free collaborative filtering, returns exact videoIds!)
        for ((sArt, sTitle) in seeds.take(2)) {
            val wave = fetchYtMusicWave(sArt, sTitle)
            raw.addAll(wave)
            if (raw.size >= 24) break
        }

        // 3. Deezer Artist Radio (40-track mix) + randomized Related Artists
        if (raw.size < 16) {
            for ((sArt, _) in seeds.take(2)) {
                raw.addAll(fetchDeezerWave(sArt))
                if (raw.size >= 30) break
            }
        }

        val recentArtists = RadioStore.recentlyServedArtists(withinHours = 18)
        val blockedArtists = RadioStore.heavilyDislikedArtists()

        fun filterPass(skipRecentArtists: Boolean): List<RadioCandidate> {
            val out = ArrayList<RadioCandidate>()
            val seen = HashSet<String>()
            val artCounts = HashMap<String, Int>()
            for (c in raw.shuffled()) {
                val a = c.artist.trim()
                val t = c.title.trim()
                if (a.isBlank() || t.isBlank()) continue
                val k = RadioStore.normKey(a, t)
                if (k.isEmpty() || k in knownKeys || RadioStore.isDisliked(a, t) || !seen.add(k)) continue
                val artLow = splitTrackArtists(a).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                if (artLow in blockedArtists) continue
                if (skipRecentArtists && artLow in recentArtists) continue
                val cnt = artCounts[artLow] ?: 0
                if (cnt >= 2) continue
                artCounts[artLow] = cnt + 1
                out.add(c.copy(artist = a, title = t))
            }
            return out
        }

        val strict = filterPass(skipRecentArtists = true)
        return (if (strict.size >= 4) strict else filterPass(skipRecentArtists = false)).take(20)
    }

    private fun fetchYtMusicWave(seedArtist: String, seedTitle: String): List<RadioCandidate> = runCatching {
        val searchPayload = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20260601.01.00").put("hl", "en").put("gl", "US")))
            .put("query", "$seedArtist - $seedTitle")
            .put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA==")
        val sReq = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
            .header("User-Agent", RadioAudioResolver.BROWSER_UA)
            .header("Origin", "https://music.youtube.com")
            .post(searchPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val sTxt = httpClient.newCall(sReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val seedVid = Regex("\"videoId\"\\s*:\\s*\"([a-zA-Z0-9_-]{11})\"").find(sTxt)?.groupValues?.get(1) ?: return@runCatching emptyList()

        val nextPayload = JSONObject()
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20260601.01.00").put("hl", "en").put("gl", "US")))
            .put("videoId", seedVid)
            .put("playlistId", "RDAMVM$seedVid")
            .put("isAudioOnly", true)
        val nReq = Request.Builder()
            .url("https://music.youtube.com/youtubei/v1/next?prettyPrint=false")
            .header("User-Agent", RadioAudioResolver.BROWSER_UA)
            .header("Origin", "https://music.youtube.com")
            .post(nextPayload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val nTxt = httpClient.newCall(nReq).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (nTxt.isEmpty()) return@runCatching emptyList()

        val out = ArrayList<RadioCandidate>(24)
        collectYtPanelRenderers(JSONObject(nTxt), seedVid, out)
        out
    }.getOrDefault(emptyList())

    private fun collectYtPanelRenderers(node: Any?, skipVid: String, out: MutableList<RadioCandidate>) {
        if (out.size >= 25 || node == null) return
        when (node) {
            is JSONObject -> {
                val r = node.optJSONObject("playlistPanelVideoRenderer")
                if (r != null) {
                    val vid = r.optString("videoId", "").trim()
                    if (vid.length == 11 && vid != skipVid) {
                        val title = extractYtRunsText(r.optJSONObject("title")).trim()
                        val artist = extractYtArtist(r.optJSONObject("longBylineText") ?: r.optJSONObject("shortBylineText")).trim()
                        val durMs = parseDurationTextMs(extractYtRunsText(r.optJSONObject("lengthText")))
                        val thumb = r.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                            ?.let { arr -> if (arr.length() > 0) arr.optJSONObject(arr.length() - 1)?.optString("url").orEmpty() else "" }
                            .orEmpty()
                        if (artist.isNotEmpty() && title.isNotEmpty() && (durMs == 0L || durMs in 60_000L..540_000L)) {
                            out.add(RadioCandidate(artist, title, artworkUrl = thumb, durationMs = durMs, ytVideoId = vid))
                        }
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    collectYtPanelRenderers(node.opt(keys.next()), skipVid, out)
                    if (out.size >= 25) return
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    collectYtPanelRenderers(node.opt(i), skipVid, out)
                    if (out.size >= 25) return
                }
            }
        }
    }

    private fun extractYtRunsText(obj: JSONObject?): String {
        if (obj == null) return ""
        val simple = obj.optString("simpleText", "")
        if (simple.isNotEmpty()) return simple
        val runs = obj.optJSONArray("runs") ?: return ""
        return buildString {
            for (i in 0 until runs.length()) runs.optJSONObject(i)?.optString("text")?.let { append(it) }
        }
    }

    private fun extractYtArtist(byline: JSONObject?): String {
        val runs = byline?.optJSONArray("runs") ?: return ""
        val parts = ArrayList<String>(2)
        for (i in 0 until runs.length()) {
            val txt = runs.optJSONObject(i)?.optString("text").orEmpty().trim()
            if (txt.isEmpty()) continue
            if (txt == "•" || txt == "·") break
            if (txt == "&" || txt == "," || txt.equals("feat.", true)) continue
            parts.add(txt)
            if (parts.size >= 2) break
        }
        return parts.joinToString(", ").removeSuffix(" - Topic").trim()
    }

    private fun parseDurationTextMs(txt: String): Long {
        val p = txt.trim().split(':').mapNotNull { it.toLongOrNull() }
        return when (p.size) {
            2 -> (p[0] * 60L + p[1]) * 1000L
            3 -> (p[0] * 3600L + p[1] * 60L + p[2]) * 1000L
            else -> 0L
        }
    }

    private fun fetchDeezerWave(seedArtist: String): List<RadioCandidate> = runCatching {
        val sBody = httpGetText("https://api.deezer.com/search/artist?q=" + enc(seedArtist) + "&limit=1") ?: return@runCatching emptyList()
        val artId = JSONObject(sBody).optJSONArray("data")?.optJSONObject(0)?.optLong("id", 0L) ?: 0L
        if (artId <= 0L) return@runCatching emptyList()
        val out = ArrayList<RadioCandidate>(32)

        // 1. Official Deezer Artist Radio (40 diverse tracks matching artist's vibe)
        httpGetText("https://api.deezer.com/artist/$artId/radio?limit=40")?.let { rBody ->
            val arr = JSONObject(rBody).optJSONArray("data")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optString("title").trim()
                    val a = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
                    val alb = o.optJSONObject("album")?.optString("title")?.trim().orEmpty()
                    val cov = o.optJSONObject("album")?.optString("cover_big")?.trim().orEmpty()
                    val dur = o.optLong("duration", 0L) * 1000L
                    if (a.isNotEmpty() && t.isNotEmpty()) out.add(RadioCandidate(a, t, alb, cov, dur))
                }
            }
        }

        // 2. Random subset of related artists (not always the same first 3!)
        if (out.size < 12) {
            val relBody = httpGetText("https://api.deezer.com/artist/$artId/related?limit=20")
            val relArr = relBody?.let { JSONObject(it).optJSONArray("data") }
            if (relArr != null) {
                val relIds = (0 until relArr.length()).mapNotNull { relArr.optJSONObject(it)?.optLong("id", 0L)?.takeIf { id -> id > 0L } }.shuffled()
                for (rid in relIds.take(4)) {
                    val topBody = httpGetText("https://api.deezer.com/artist/$rid/top?limit=8") ?: continue
                    val tArr = JSONObject(topBody).optJSONArray("data") ?: continue
                    for (j in 0 until tArr.length()) {
                        val o = tArr.optJSONObject(j) ?: continue
                        val t = o.optString("title").trim()
                        val a = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
                        val alb = o.optJSONObject("album")?.optString("title")?.trim().orEmpty()
                        val cov = o.optJSONObject("album")?.optString("cover_big")?.trim().orEmpty()
                        val dur = o.optLong("duration", 0L) * 1000L
                        if (a.isNotEmpty() && t.isNotEmpty()) out.add(RadioCandidate(a, t, alb, cov, dur))
                    }
                }
            }
        }
        out
    }.getOrDefault(emptyList())

    private fun fetchGeminiCandidates(cfg: AiDjConfig, seed: Track?, allTracks: List<Track>, moodPrompt: String): List<RadioCandidate> = runCatching {
        val evs = LocalStatsStore.events.value.take(400)
        val topArtCounts = HashMap<String, Int>()
        val topGenreCounts = HashMap<String, Int>()
        for (ev in evs) {
            val a = splitTrackArtists(ev.artist).firstOrNull()?.trim().orEmpty()
            if (a.isNotEmpty() && !a.equals("Unknown", true)) topArtCounts[a] = (topArtCounts[a] ?: 0) + 1
            val g = GenreStore.normalizeGenre(ev.genre)
            if (g.isNotEmpty()) topGenreCounts[g] = (topGenreCounts[g] ?: 0) + 1
        }
        val topArtists = topArtCounts.entries.sortedByDescending { it.value }.take(12).joinToString(", ") { it.key }
        val topGenres = topGenreCounts.entries.sortedByDescending { it.value }.take(5).joinToString(", ") { it.key }
        val likedRadio = RadioStore.recentLikedFeedback(6).joinToString("; ") { "${it.artist} - ${it.title}" }
        val dislikedRadio = RadioStore.recentDislikedFeedback(6).joinToString("; ") { "${it.artist} - ${it.title}" }
        val recentRadioArts = RadioStore.recentlyServedArtists(18).take(12).joinToString(", ")
        val sampleLib = allTracks.shuffled().take(12).joinToString("; ") { it.artist + " - " + it.title }
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val daypart = when (hr) { in 5..11 -> "morning"; in 12..17 -> "afternoon"; in 18..21 -> "evening"; else -> "late night" }

        val prompt = buildString {
            appendLine("Recommend 14 real, studio-recorded music tracks NOT in the listener's library for an endless DJ radio wave.")
            appendLine("Time of day: $daypart. Avoid repeating artists and avoid mainstream clichés unless they truly fit.")
            if (moodPrompt.isNotBlank()) appendLine("Target vibe/request: $moodPrompt")
            if (seed != null) {
                append("Current seed track: ${seed.artist} - ${seed.title}")
                if (seed.bpm > 0f) append(" (${seed.bpm.toInt()} BPM)")
                val sg = GenreStore.genreFor(seed)
                if (sg.isNotEmpty()) append(" [$sg]")
                appendLine()
            }
            if (topArtists.isNotBlank()) appendLine("Listener's most played artists: $topArtists")
            if (topGenres.isNotBlank()) appendLine("Listener's core genres: $topGenres")
            if (likedRadio.isNotBlank()) appendLine("Radio tracks they LIKED (steer toward this): $likedRadio")
            if (dislikedRadio.isNotBlank()) appendLine("Radio tracks they DISLIKED (avoid similar): $dislikedRadio")
            if (recentRadioArts.isNotBlank()) appendLine("Recently played on radio (do NOT repeat these artists): $recentRadioArts")
            if (sampleLib.isNotBlank()) appendLine("Sample of tracks already in library (do NOT repeat): $sampleLib")
            appendLine("""Return ONLY a raw JSON array (no markdown): [{"artist":"Exact Artist","title":"Exact Track Title"}]""")
        }
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.98).put("maxOutputTokens", 620))
        val url = cfg.effectiveBaseUrl + "/v1beta/models/" + cfg.effectiveTextModelId + ":generateContent"
        val req = Request.Builder().url(url)
            .header("x-goog-api-key", cfg.effectiveDjKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val txt = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        if (txt.isEmpty()) return@runCatching emptyList()
        val rawText = JSONObject(txt).optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
            ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }
            .orEmpty().trim()
        val sIdx = rawText.indexOf('['); val eIdx = rawText.lastIndexOf(']')
        if (sIdx < 0 || eIdx <= sIdx) return@runCatching emptyList()
        val arr = JSONArray(rawText.substring(sIdx, eIdx + 1))
        val res = ArrayList<RadioCandidate>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val a = o.optString("artist").trim(); val t = o.optString("title").trim()
            if (a.isNotEmpty() && t.isNotEmpty()) res.add(RadioCandidate(a, t))
        }
        res
    }.getOrDefault(emptyList())

    private fun enrichWithItunes(cand: RadioCandidate): RadioCandidate = runCatching {
        val body = httpGetText("https://itunes.apple.com/search?term=" + enc(cand.artist + " " + cand.title) + "&media=music&entity=song&limit=4")
            ?: return@runCatching cand
        val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching cand
        val wantT = RadioStore.normKey("", cand.title)
        var best: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val nt = RadioStore.normKey("", o.optString("trackName"))
            if (nt.contains(wantT) || wantT.contains(nt)) { best = o; break }
        }
        val o = best ?: arr.optJSONObject(0) ?: return@runCatching cand
        val artUrl = o.optString("artworkUrl100").replace("100x100bb", "600x600bb")
        cand.copy(
            artist = o.optString("artistName").ifBlank { cand.artist },
            title = o.optString("trackName").ifBlank { cand.title },
            album = o.optString("collectionName").ifBlank { cand.album },
            artworkUrl = artUrl.ifBlank { cand.artworkUrl },
            durationMs = o.optLong("trackTimeMillis", cand.durationMs).takeIf { it > 30_000L } ?: cand.durationMs
        )
    }.getOrDefault(cand)

    private suspend fun materializeRadioTrack(ctx: Context, rawCand: RadioCandidate): Track? {
        val cand = enrichWithItunes(rawCand)
        val tid = stableRadioId(cand.artist, cand.title)
        val dir = cacheDir(ctx)
        val dl = downloadAudio(ctx, dir, abs(tid), cand) ?: return null
        val audioFile = dl.first
        val ytVideoId = dl.second.ifBlank { cand.ytVideoId }

        val artUrl = cand.artworkUrl.ifBlank {
            if (ytVideoId.length == 11) "https://i.ytimg.com/vi/$ytVideoId/hqdefault.jpg" else ""
        }
        if (artUrl.isNotBlank()) {
            val artF = artFileFor(ctx, tid)
            if (!artF.exists() || artF.length() < 512L) downloadBytesToFile(artUrl, artF, 4_000_000L)
        }
        fetchAndSaveRadioLrc(ctx, tid, cand.artist, cand.title)

        val baseTrack = Track(
            id = tid, uri = Uri.fromFile(audioFile), title = cand.title, artist = cand.artist,
            durationMs = cand.durationMs.takeIf { it > 15_000L } ?: 180_000L,
            fileName = audioFile.name, folderPath = "Radio", album = cand.album,
            isRadio = true, artworkUrl = artUrl
        )
        val meta = TrackAnalyzer.analyzeSingle(ctx, baseTrack)
        val analyzed = if (meta != null) TrackRepository.applyMeta(baseTrack, meta) else baseTrack
        val realDur = probeDurationMs(audioFile)
        return if (realDur > 20_000L) analyzed.copy(durationMs = realDur) else analyzed
    }

    private fun probeDurationMs(f: File): Long {
        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { runCatching { mmr.release() } }
    }

    private suspend fun downloadAudio(ctx: Context, dir: File, absId: Long, cand: RadioCandidate): Pair<File, String>? {
        val existing = listOf("m4a", "webm", "mp3", "ogg").map { File(dir, "radio_${absId}.$it") }
            .firstOrNull { it.exists() && it.length() > 120_000L }
        if (existing != null) return existing to cand.ytVideoId

        val query = RadioTrackQuery(cand.artist, cand.title, cand.album, cand.durationMs, cand.ytVideoId)
        val resolved = RadioAudioResolver.resolve(ctx, query)
        if (resolved == null) {
            lastFailReason = RadioAudioResolver.lastFailureSummary
            return null
        }

        val pluginFile = resolved.localFile
        if (pluginFile != null && pluginFile.exists() && pluginFile.length() > 120_000L) {
            val ext = pluginFile.extension.lowercase(Locale.US).ifBlank { "m4a" }
            val target = File(dir, "radio_${absId}.$ext")
            if (pluginFile.absolutePath != target.absolutePath) {
                runCatching { pluginFile.copyTo(target, overwrite = true) }
            }
            if (target.exists() && target.length() > 120_000L) return target to resolved.videoId
        }

        val ext = when {
            resolved.mime.contains("mp4") || resolved.mime.contains("m4a") -> "m4a"
            resolved.mime.contains("webm") -> "webm"
            resolved.mime.contains("ogg") || resolved.mime.contains("opus") -> "ogg"
            else -> "mp3"
        }
        val outFile = File(dir, "radio_${absId}.$ext")
        return if (downloadStreamToFile(resolved.url, resolved.ua, outFile)) {
            outFile to resolved.videoId
        } else {
            null
        }
    }

    private suspend fun downloadStreamToFile(url: String, ua: String, outFile: File): Boolean {
        val tmp = File(outFile.parentFile, outFile.name + ".tmp")
        var cancelHook: DisposableHandle? = null
        return try {
            val req = Request.Builder().url(url).header("User-Agent", ua).header("Accept", "*/*").build()
            val call = httpClient.newCall(req)
            cancelHook = currentCoroutineContext()[Job]?.invokeOnCompletion {
                if (it is CancellationException) call.cancel()
            }
            call.execute().use { resp ->
                if (!resp.isSuccessful) { lastFailReason = "dl=HTTP ${resp.code}"; return false }
                val body = resp.body ?: return false
                val expectedLen = body.contentLength()
                if (expectedLen > 28_000_000L) { lastFailReason = "dl=too_large"; return false }
                var total = 0L; var tooLarge = false; val buf = ByteArray(32768)
                body.byteStream().use { ins ->
                    FileOutputStream(tmp).use { fos ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = ins.read(buf); if (n <= 0) break
                            total += n
                            if (total > 28_000_000L) { tooLarge = true; break }
                            fos.write(buf, 0, n)
                        }
                    }
                }
                if (tooLarge || total < 120_000L || (expectedLen > 0L && total < expectedLen)) {
                    lastFailReason = if (expectedLen > 0L && total < expectedLen) "dl=truncated" else "dl=incomplete"
                    runCatching { tmp.delete() }
                    return false
                }
            }
            if (!tmp.renameTo(outFile)) { tmp.copyTo(outFile, overwrite = true); tmp.delete() }
            outFile.setLastModified(System.currentTimeMillis())
            true
        } catch (e: CancellationException) {
            runCatching { tmp.delete() }
            throw e
        } catch (_: Exception) { runCatching { tmp.delete() }; false }
        finally { cancelHook?.dispose() }
    }

    private fun downloadBytesToFile(url: String, outFile: File, maxBytes: Long): Boolean = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Resona/6.2").build()
        httpClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching false
            val bytes = r.body?.bytes() ?: return@runCatching false
            if (bytes.size in 512..maxBytes.toInt()) { outFile.writeBytes(bytes); true } else false
        }
    }.getOrDefault(false)

    private fun fetchAndSaveRadioLrc(ctx: Context, trackId: Long, artist: String, title: String) {
        val out = lrcFileFor(ctx, trackId)
        if (out.exists() && out.length() > 20L) return
        runCatching {
            val primary = artist.substringBefore(',').trim()
            val body = httpGetText("https://lrclib.net/api/get?artist_name=" + enc(primary) + "&track_name=" + enc(title))
                ?: httpGetText("https://lrclib.net/api/search?q=" + enc(title + " " + primary)) ?: return@runCatching
            val lrc = if (body.trimStart().startsWith("[")) {
                val arr = JSONArray(body); var found = ""
                val wantArt = RadioStore.normKey(primary, "")
                val wantTit = RadioStore.normKey("", title)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optBoolean("instrumental", false)) continue
                    val gotArt = RadioStore.normKey(o.optString("artistName"), "")
                    val gotTit = RadioStore.normKey("", o.optString("trackName"))
                    val artOk = wantArt.isNotEmpty() && gotArt.isNotEmpty() && (gotArt == wantArt || (minOf(gotArt.length, wantArt.length) >= 4 && (gotArt.contains(wantArt) || wantArt.contains(gotArt))))
                    val titOk = wantTit.isNotEmpty() && gotTit.isNotEmpty() && (gotTit == wantTit || (minOf(gotTit.length, wantTit.length) >= 5 && (gotTit.startsWith(wantTit) || wantTit.startsWith(gotTit))))
                    if (!artOk || !titOk) continue
                    val sy = o.optString("syncedLyrics").trim()
                    if (sy.contains("[")) { found = sy; break }
                    if (found.isEmpty()) found = o.optString("plainLyrics").trim()
                }
                found
            } else {
                val o = JSONObject(body)
                o.optString("syncedLyrics").trim().ifEmpty { o.optString("plainLyrics").trim() }
            }
            if (lrc.length > 20) out.writeText(lrc, Charsets.UTF_8)
        }
    }

    private fun httpGetText(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Resona/6.2").build()
        httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun cleanTempFiles(ctx: Context) {
        runCatching { cacheDir(ctx).listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() } }
    }

    private fun deleteCachedFilesFor(ctx: Context, trackId: Long) {
        val token = abs(trackId).toString()
        runCatching { cacheDir(ctx).listFiles()?.forEach { f -> if (f.name.contains(token)) f.delete() } }
    }

    private fun trimCache(ctx: Context, protectedIds: Set<Long>) {
        val limitBytes = RadioStore.config.value.cacheLimitMb.toLong() * 1024L * 1024L
        val keepTokens = (protectedIds + DjEngine.state.value.queue.filter { it.isRadio }.map { it.id })
            .map { abs(it).toString() }.toSet()
        val files = cacheDir(ctx).listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }
            ?.sortedByDescending { it.lastModified() } ?: return
        var acc = 0L
        for (f in files) {
            val sz = f.length()
            if (keepTokens.any { f.name.contains(it) } || acc + sz <= limitBytes) acc += sz
            else runCatching { f.delete() }
        }
    }

    private fun refreshStats(ctx: Context) {
        val files = cacheDir(ctx).listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: emptyArray()
        _uiState.update {
            it.copy(
                likedKeys = RadioStore.likedKeys.value,
                dislikedCount = RadioStore.dislikedCount(),
                pendingLikesCount = RadioStore.pendingLikes.value.size,
                cacheUsedMb = (files.sumOf { f -> f.length() } / (1024L * 1024L)).toInt(),
                cacheFileCount = files.count { f -> f.name.startsWith("radio_") }
            )
        }
    }
}
