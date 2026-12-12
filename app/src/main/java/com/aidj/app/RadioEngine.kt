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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private data class RadioCandidate(
    val artist: String,
    val title: String,
    val album: String = "",
    val artworkUrl: String = "",
    val durationMs: Long = 0L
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

    private val BAD_YT_WORDS = listOf(
        "live", "concert", "karaoke", "cover", "sped up", "slowed",
        "nightcore", "1 hour", "10 hours", "full album", "reaction", "tutorial", "piano cover", "guitar cover"
    )

    private val PIPED_INSTANCES = listOf(
        "https://api.piped.private.coffee",
        "https://pipedapi.adminforge.de",
        "https://pipedapi.kavin.rocks"
    )
    private val INVIDIOUS_INSTANCES = listOf(
        "https://inv.nadeko.net",
        "https://invidious.nerdvpn.de",
        "https://yewtu.be"
    )
    @Volatile private var lastFailReason = ""

    private val httpClient by lazy { AppHttp.shared }

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx != null) return
        appCtx = app
        RadioStore.init(app)
        scope.launch {
            RadioStore.awaitLoaded()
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
                if (!playNow && RadioStore.config.value.mode == RadioMode.OFF) return@withLock
                val en = AppStrings.current().isEn
                _uiState.update {
                    it.copy(
                        isFetching = true,
                        lastError = null,
                        statusNote = if (en) "Finding similar track..." else "Подбираю похожий трек..."
                    )
                }
                try {
                    val knownKeys = buildKnownKeys(allTracks)
                    val seedKey = (seed?.artist.orEmpty() + "::" + seed?.title.orEmpty() + "::" + moodPrompt.trim()).lowercase(Locale.ROOT)
                    if (seedKey != lastSeedKey && synchronized(candidateQueue) { candidateQueue.size } < 2) {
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
                    if (qSize == 0) lastFailReason = "no candidates (check VPN/API)"
                    var builtTrack: Track? = null
                    var attempts = 0
                    while (attempts < 4 && builtTrack == null) {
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
                        trimCache(app, protectedIds = setOf(builtTrack.id))
                        refreshStats(app)
                        _uiState.update {
                            it.copy(isFetching = false, statusNote = builtTrack.artist + " — " + builtTrack.title, lastError = null)
                        }
                        DjEngine.injectRadioTrack(builtTrack, playNow = playNow)
                    } else {
                        val baseMsg = if (en) "Couldn't fetch radio audio" else "Не удалось загрузить радио-трек"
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
        val msg = when { !hasServer -> if (en) "Liked" else "Добавлено в избранное"; cfg.likeToSpotify -> if (en) "Queued for FLAC + Spotify" else "В очередь на FLAC + Spotify"; else -> if (en) "Queued for FLAC download" else "В очередь на скачивание FLAC" }
        AppToast.show(msg)
        if (hasServer) flushPendingLikes()
    }

    fun dislikeTrack(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        RadioStore.addDisliked(track.artist, track.title)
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
        val set = HashSet<String>(allTracks.size * 2 + 64)
        for (t in allTracks) {
            set.add(RadioStore.normKey(t.artist, t.title))
            val primary = t.artist.substringBefore(',').substringBefore(" feat").trim()
            if (primary.isNotEmpty()) set.add(RadioStore.normKey(primary, t.title))
        }
        set.addAll(servedKeys)
        set.addAll(RadioStore.likedKeys.value)
        return set
    }

    private fun fetchCandidates(seed: Track?, allTracks: List<Track>, moodPrompt: String, knownKeys: Set<String>): List<RadioCandidate> {
        val raw = ArrayList<RadioCandidate>(32)
        val aiCfg = AiDjStore.config.value
        if (aiCfg.effectiveDjKey.isNotBlank()) raw.addAll(fetchGeminiCandidates(aiCfg, seed, allTracks, moodPrompt))
        val lfmKey = LastFmStore.state.value.apiKey.trim()
        if (lfmKey.isNotBlank() && seed != null) raw.addAll(fetchLastFmCandidates(lfmKey, seed))
        if (raw.size < 4 && seed != null) raw.addAll(fetchDeezerCandidates(seed))

        val out = ArrayList<RadioCandidate>()
        val seen = HashSet<String>()
        for (c in raw.shuffled()) {
            val a = c.artist.trim(); val t = c.title.trim()
            if (a.isBlank() || t.isBlank()) continue
            val k = RadioStore.normKey(a, t)
            if (k.isEmpty() || k in knownKeys || RadioStore.isDisliked(a, t) || !seen.add(k)) continue
            out.add(c.copy(artist = a, title = t))
        }
        return out.take(18)
    }

    private fun fetchGeminiCandidates(cfg: AiDjConfig, seed: Track?, allTracks: List<Track>, moodPrompt: String): List<RadioCandidate> = runCatching {
        val topArtists = LastFmStore.state.value.profile?.topArtistsOverall?.take(12)?.joinToString(", ") { it.name }.orEmpty()
        val sampleLib = allTracks.shuffled().take(12).joinToString("; ") { it.artist + " - " + it.title }
        val prompt = buildString {
            appendLine("Recommend 12 real, studio-recorded music tracks NOT already in the user's library for an endless DJ radio stream.")
            if (moodPrompt.isNotBlank()) appendLine("Target vibe/request: " + moodPrompt)
            if (seed != null) {
                append("Current seed track: " + seed.artist + " - " + seed.title)
                if (seed.bpm > 0f) append(" (" + seed.bpm.toInt() + " BPM)")
                appendLine()
            }
            if (topArtists.isNotBlank()) appendLine("Listener's favorite artists: " + topArtists)
            if (sampleLib.isNotBlank()) appendLine("Sample of tracks already in library (do NOT repeat): " + sampleLib)
            appendLine("""Return ONLY a raw JSON array (no markdown): [{"artist":"Exact Artist","title":"Exact Track Title"}]""")
        }
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.95).put("maxOutputTokens", 520))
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

    private fun fetchLastFmCandidates(apiKey: String, seed: Track): List<RadioCandidate> {
        val res = ArrayList<RadioCandidate>()
        val primaryArtist = seed.artist.substringBefore(',').substringBefore(" feat").trim()
        runCatching {
            val url = "https://ws.audioscrobbler.com/2.0/?method=track.getsimilar&artist=" +
                enc(primaryArtist) + "&track=" + enc(seed.title) + "&api_key=" + enc(apiKey) + "&limit=22&format=json"
            val body = httpGetText(url) ?: return@runCatching
            val arr = JSONObject(body).optJSONObject("similartracks")?.optJSONArray("track") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("name").trim()
                val a = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
                if (a.isNotEmpty() && t.isNotEmpty()) res.add(RadioCandidate(a, t))
            }
        }
        if (res.size < 8) {
            runCatching {
                val url = "https://ws.audioscrobbler.com/2.0/?method=artist.getsimilar&artist=" +
                    enc(primaryArtist) + "&api_key=" + enc(apiKey) + "&limit=10&format=json"
                val body = httpGetText(url) ?: return@runCatching
                val arr = JSONObject(body).optJSONObject("similarartists")?.optJSONArray("artist") ?: return@runCatching
                val simArtists = List(arr.length()) { arr.optJSONObject(it)?.optString("name")?.trim().orEmpty() }
                    .filter { it.isNotEmpty() }.shuffled().take(3)
                for (art in simArtists) {
                    val tUrl = "https://ws.audioscrobbler.com/2.0/?method=artist.gettoptracks&artist=" +
                        enc(art) + "&api_key=" + enc(apiKey) + "&limit=6&format=json"
                    val tBody = httpGetText(tUrl) ?: continue
                    val tArr = JSONObject(tBody).optJSONObject("toptracks")?.optJSONArray("track") ?: continue
                    for (j in 0 until tArr.length()) {
                        val tn = tArr.optJSONObject(j)?.optString("name")?.trim().orEmpty()
                        if (tn.isNotEmpty()) res.add(RadioCandidate(art, tn))
                    }
                }
            }
        }
        return res
    }

    private fun fetchDeezerCandidates(seed: Track): List<RadioCandidate> = runCatching {
        val primary = seed.artist.substringBefore(',').substringBefore(" feat").trim()
        val sBody = httpGetText("https://api.deezer.com/search/artist?q=" + enc(primary) + "&limit=1") ?: return@runCatching emptyList()
        val artId = JSONObject(sBody).optJSONArray("data")?.optJSONObject(0)?.optLong("id", 0L) ?: 0L
        if (artId <= 0L) return@runCatching emptyList()
        val relBody = httpGetText("https://api.deezer.com/artist/" + artId + "/related?limit=8") ?: return@runCatching emptyList()
        val relArr = JSONObject(relBody).optJSONArray("data") ?: return@runCatching emptyList()
        val out = ArrayList<RadioCandidate>()
        for (i in 0 until minOf(3, relArr.length())) {
            val rid = relArr.optJSONObject(i)?.optLong("id", 0L) ?: continue
            val topBody = httpGetText("https://api.deezer.com/artist/" + rid + "/top?limit=5") ?: continue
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
        out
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
        val dl = downloadAudio(dir, abs(tid), cand) ?: return null
        val audioFile = dl.first; val ytVideoId = dl.second

        val artUrl = cand.artworkUrl.ifBlank {
            if (ytVideoId.isNotEmpty()) "https://i.ytimg.com/vi/" + ytVideoId + "/hqdefault.jpg" else ""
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

    private suspend fun downloadAudio(dir: File, absId: Long, cand: RadioCandidate): Pair<File, String>? {
        val videoIds = searchYouTubeVideoIds(cand)
        if (videoIds.isEmpty()) lastFailReason = "yt search=0 (VPN?)"
        for (vid in videoIds.take(4)) {
            val resolved = resolveYouTubeStream(vid, cand) ?: continue
            val ext = if (resolved.mime.startsWith("audio/mp4")) "m4a" else "webm"
            val outFile = File(dir, "radio_" + absId + "." + ext)
            if (outFile.exists() && outFile.length() > 120_000L) return outFile to vid
            if (downloadStreamToFile(resolved.url, resolved.ua, outFile)) return outFile to vid
        }
        val audiusFile = File(dir, "radio_" + absId + ".mp3")
        return if (tryDownloadAudius(cand, audiusFile)) audiusFile to "" else null
    }

    private data class ResolvedAudio(val url: String, val mime: String, val ua: String)
    private data class YtClientSpec(val name: String, val version: String, val idHeader: String, val ua: String, val extra: Map<String, Any>)

    private fun searchYouTubeVideoIds(cand: RadioCandidate): List<String> {
        val ids = LinkedHashSet<String>()
        val qBase = cand.artist.substringBefore(',').trim() + " - " + cand.title
        val vidRx = Regex("\"videoId\"\\s*:\\s*\"([a-zA-Z0-9_-]{11})\"")

        runCatching {
            val body = JSONObject()
                .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", "1.20260601.01.00").put("hl", "en").put("gl", "US")))
                .put("query", qBase).put("params", "EgWKAQIIAWoKEAkQBRAKEAMQBA==")
            val req = Request.Builder()
                .url("https://music.youtube.com/youtubei/v1/search?prettyPrint=false")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                .header("Origin", "https://music.youtube.com")
                .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            val txt = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
            for (m in vidRx.findAll(txt)) { ids.add(m.groupValues[1]); if (ids.size >= 4) break }
        }
        if (ids.size < 2) {
            runCatching {
                val body = JSONObject()
                    .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", "2.20260601.00.00").put("hl", "en").put("gl", "US")))
                    .put("query", qBase + " audio")
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/search?prettyPrint=false")
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Safari/537.36")
                    .header("Origin", "https://www.youtube.com")
                    .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                val txt = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                for (m in vidRx.findAll(txt)) { ids.add(m.groupValues[1]); if (ids.size >= 6) break }
            }
        }
        return ids.toList()
    }

    private fun resolveYouTubeStream(videoId: String, cand: RadioCandidate): ResolvedAudio? {
        val clients = listOf(
            YtClientSpec("ANDROID_VR", "1.71.26", "28", "com.google.android.apps.youtube.vr.oculus/1.71.26 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", mapOf("androidSdkVersion" to 32, "osName" to "Android", "osVersion" to "12L", "deviceMake" to "Oculus", "deviceModel" to "Quest 3")),
            YtClientSpec("ANDROID_VR", "1.65.10", "28", "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", mapOf("androidSdkVersion" to 32, "osName" to "Android", "osVersion" to "12L", "deviceMake" to "Oculus", "deviceModel" to "Quest 3")),
            YtClientSpec("WEB_EMBEDDED_PLAYER", "1.20260601.01.00", "56", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36", emptyMap()),
            YtClientSpec("IOS", "21.02.3", "5", "com.google.ios.youtube/21.02.3 (iPhone16,2; U; CPU iOS 18_4_1 like Mac OS X;)", mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.4.1.22E252"))
        )
        var rejectedByMeta = false
        for (cl in clients) {
            val res = runCatching {
                val cObj = JSONObject().put("clientName", cl.name).put("clientVersion", cl.version).put("hl", "en").put("gl", "US")
                cl.extra.forEach { (k, v) -> cObj.put(k, v) }
                val payload = JSONObject().put("context", JSONObject().put("client", cObj)).put("videoId", videoId).put("contentCheckOk", true).put("racyCheckOk", true)
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", cl.ua).header("X-YouTube-Client-Name", cl.idHeader)
                    .header("X-YouTube-Client-Version", cl.version).header("Origin", "https://www.youtube.com")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                val txt = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
                if (txt.isEmpty()) return@runCatching null
                val root = JSONObject(txt)
                val ps = root.optJSONObject("playabilityStatus")?.optString("status").orEmpty()
                if (ps != "OK") { lastFailReason = "yt:${cl.name}=$ps"; return@runCatching null }
                val vd = root.optJSONObject("videoDetails")
                if (vd != null && !isAcceptableVideo(vd.optString("title"), vd.optString("lengthSeconds").toLongOrNull() ?: 0L, cand)) {
                    rejectedByMeta = true; return@runCatching null
                }
                val formats = root.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: run { lastFailReason = "yt:${cl.name}=nofmt"; return@runCatching null }
                pickBestAudioFormat(formats, cl.ua).also { if (it == null) lastFailReason = "yt:${cl.name}=nourl" }
            }.getOrNull()
            if (rejectedByMeta) return null
            if (res != null) return res
        }
        for (inst in PIPED_INSTANCES) {
            val res = runCatching {
                val body = httpGetText(inst + "/streams/" + videoId) ?: return@runCatching null
                val root = JSONObject(body)
                if (!isAcceptableVideo(root.optString("title"), root.optLong("duration", 0L), cand)) {
                    rejectedByMeta = true; return@runCatching null
                }
                val streams = root.optJSONArray("audioStreams") ?: return@runCatching null
                var bestM4a: ResolvedAudio? = null; var bestWebm: ResolvedAudio? = null
                val ua = "Mozilla/5.0 (Android 14; Mobile) AppleWebKit/537.36"
                for (i in 0 until streams.length()) {
                    val o = streams.optJSONObject(i) ?: continue
                    val u = o.optString("url").trim(); val m = o.optString("mimeType").lowercase(Locale.US)
                    if (u.isEmpty()) continue
                    if (m.startsWith("audio/mp4")) bestM4a = ResolvedAudio(u, "audio/mp4", ua)
                    else if (m.startsWith("audio/webm") && bestWebm == null) bestWebm = ResolvedAudio(u, "audio/webm", ua)
                }
                bestM4a ?: bestWebm
            }.getOrNull()
            if (rejectedByMeta) return null
            if (res != null) return res
        }
        for (inst in INVIDIOUS_INSTANCES) {
            val res = runCatching {
                val body = httpGetText("$inst/api/v1/videos/$videoId") ?: return@runCatching null
                val root = JSONObject(body)
                if (!isAcceptableVideo(root.optString("title"), root.optLong("lengthSeconds", 0L), cand)) {
                    rejectedByMeta = true; return@runCatching null
                }
                val fmts = root.optJSONArray("adaptiveFormats") ?: return@runCatching null
                pickBestAudioFormat(fmts, "Mozilla/5.0 (Android 14; Mobile) AppleWebKit/537.36")
            }.getOrNull()
            if (rejectedByMeta) return null
            if (res != null) return res
        }
        return null
    }

    private fun isAcceptableVideo(ytTitle: String, lenSec: Long, cand: RadioCandidate): Boolean {
        if (lenSec in 1..60 || lenSec > 600) return false
        val wantSec = cand.durationMs / 1000L
        if (wantSec > 60 && lenSec > 0 && abs(lenSec - wantSec) > 55) return false
        val lowYt = ytTitle.lowercase(Locale.ROOT)
        val lowWant = (cand.title + " " + cand.album).lowercase(Locale.ROOT)
        return BAD_YT_WORDS.none { bw -> bw in lowYt && bw !in lowWant }
    }

    private fun pickBestAudioFormat(formats: JSONArray, ua: String): ResolvedAudio? {
        var bestM4a: Pair<Int, ResolvedAudio>? = null; var bestWebm: Pair<Int, ResolvedAudio>? = null
        for (i in 0 until formats.length()) {
            val o = formats.optJSONObject(i) ?: continue
            val url = o.optString("url").trim(); if (url.isEmpty()) continue
            val mime = o.optString("mimeType").lowercase(Locale.US); if (!mime.startsWith("audio/")) continue
            val br = o.optInt("bitrate", 0)
            if (mime.startsWith("audio/mp4")) {
                if (bestM4a == null || (br in 96_000..220_000 && br > bestM4a.first)) bestM4a = br to ResolvedAudio(url, "audio/mp4", ua)
            } else if (mime.startsWith("audio/webm")) {
                if (bestWebm == null || (br in 96_000..220_000 && br > bestWebm.first)) bestWebm = br to ResolvedAudio(url, "audio/webm", ua)
            }
        }
        return bestM4a?.second ?: bestWebm?.second
    }

    private suspend fun tryDownloadAudius(cand: RadioCandidate, outFile: File): Boolean {
        return try {
            val q = cand.artist.substringBefore(',').trim() + " " + cand.title
            val body = httpGetText("https://api.audius.co/v1/tracks/search?query=" + enc(q) + "&app_name=AIDJ") ?: return false
            val arr = JSONObject(body).optJSONArray("data") ?: return false
            val wantT = RadioStore.normKey("", cand.title)
            for (i in 0 until minOf(5, arr.length())) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id"); val dur = o.optLong("duration", 0L)
                if (id.isBlank() || dur !in 70..540) continue
                val nt = RadioStore.normKey("", o.optString("title"))
                if (nt.contains(wantT) || wantT.contains(nt)) {
                    val streamUrl = "https://api.audius.co/v1/tracks/" + id + "/stream?app_name=AIDJ"
                    if (downloadStreamToFile(streamUrl, "Resona/5.2", outFile)) return true
                }
            }
            false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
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
                if (expectedLen > 26_000_000L) { lastFailReason = "dl=too_large"; return false }
                var total = 0L; var tooLarge = false; val buf = ByteArray(32768)
                body.byteStream().use { ins ->
                    FileOutputStream(tmp).use { fos ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = ins.read(buf); if (n <= 0) break
                            total += n
                            if (total > 26_000_000L) { tooLarge = true; break }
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
        val req = Request.Builder().url(url).header("User-Agent", "Resona/5.2").build()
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
        val req = Request.Builder().url(url).header("User-Agent", "Resona/5.2").build()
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
