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
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs

object RadioEngine {
    private val _uiState = MutableStateFlow(RadioUiState())
    val uiState = _uiState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fetchMutex = Mutex()
    private val httpClient by lazy { AppHttp.shared }

    private var appCtx: Context? = null
    private var fetchJob: Job? = null
    @Volatile private var pendingQueueReset = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext
        if (appCtx != null) return
        appCtx = app
        RadioStore.init(app)
        scope.launch {
            RadioStore.awaitLoaded()
            cleanTempFiles(app)
            refreshStats(app)
            syncFromPlugin(app)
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
        pendingQueueReset = true
        appCtx?.let { c -> scope.launch { PluginManager.sendRadioFeedback(c, "clear_queue") } }
    }

    fun syncFromPlugin(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            val snap = PluginManager.fetchRadioLikesSnapshot(app)?.getOrNull() ?: return@launch
            val keys = snap.likes.mapTo(HashSet()) { RadioStore.normKey(it.artist, it.title) }
            RadioStore.syncLikedKeys(keys)
            _uiState.update {
                it.copy(
                    savedLikes = snap.likes,
                    likedKeys = keys,
                    dislikedCount = maxOf(RadioStore.dislikedCount(), snap.dislikedCount)
                )
            }
        }
    }

    fun ensurePrefetch(ctx: Context, seed: Track?, allTracks: List<Track>, moodPrompt: String, playNow: Boolean) {
        val app = ctx.applicationContext
        appCtx = app
        if (fetchJob?.isActive == true && !playNow) return
        if (playNow) fetchJob?.cancel()

        fetchJob = scope.launch {
            fetchMutex.withLock {
                RadioStore.awaitLoaded()
                PluginManager.init(app)
                val en = AppStrings.current().isEn
                if (!PluginManager.isRadioPluginActive()) {
                    _uiState.update {
                        it.copy(
                            isFetching = false,
                            statusNote = "",
                            lastError = if (en) "Install «Resona Discovery Radio» plugin in Settings → Plugins"
                            else "Установи плагин «Resona Discovery Radio» в Настройки → Плагины"
                        )
                    }
                    return@withLock
                }
                val cfg = RadioStore.config.value
                if (!playNow && cfg.mode == RadioMode.OFF) return@withLock

                _uiState.update {
                    it.copy(isFetching = true, lastError = null, statusNote = if (en) "Tuning wave..." else "Подбираю волну...")
                }

                try {
                    val resetNow = pendingQueueReset
                    pendingQueueReset = false
                    val extraSeeds = pickDiverseSeeds(seed, allTracks)
                    val extraSeedsJson = JSONArray().apply {
                        extraSeeds.forEach { (a, t) -> put(JSONObject().put("a", a).put("t", t)) }
                    }.toString()
                    val excludeJson = buildExcludeKeysJson(allTracks)

                    val aiCfg = AiDjStore.config.value
                    val aiCandsJson = if (aiCfg.effectiveDjKey.isNotBlank() && (moodPrompt.isNotBlank() || Math.random() < 0.55)) {
                        fetchGeminiCandidatesJson(aiCfg, seed, allTracks, moodPrompt)
                    } else "[]"

                    val seedGenre = seed?.let { GenreStore.genreFor(it) }.orEmpty()
                    val res = PluginManager.requestRadioNextTrack(
                        ctx = app,
                        seedArtist = seed?.artist.orEmpty(),
                        seedTitle = seed?.title.orEmpty(),
                        seedBpm = seed?.bpm ?: 0f,
                        seedGenre = seedGenre,
                        moodPrompt = moodPrompt,
                        extraSeedsJson = extraSeedsJson,
                        aiCandidatesJson = aiCandsJson,
                        excludeKeysJson = excludeJson,
                        audioQuality = cfg.audioQuality.wire,
                        clearQueue = resetNow
                    ) { note ->
                        _uiState.update { it.copy(statusNote = note) }
                    }

                    val got = res?.getOrNull()
                    if (got == null) {
                        val err = res?.exceptionOrNull()?.message?.take(120)
                            ?: (if (en) "Radio plugin unavailable" else "Плагин радио недоступен")
                        _uiState.update { it.copy(isFetching = false, statusNote = "", lastError = err) }
                        return@withLock
                    }

                    val built = materializeFromPlugin(app, got)
                    if (built != null) {
                        RadioStore.markServed(built.artist, built.title)
                        trimCache(app, protectedIds = setOf(built.id))
                        refreshStats(app)
                        _uiState.update {
                            it.copy(isFetching = false, statusNote = "${built.artist} — ${built.title}", lastError = null)
                        }
                        DjEngine.injectRadioTrack(built, playNow = playNow)
                    } else {
                        _uiState.update {
                            it.copy(
                                isFetching = false,
                                statusNote = "",
                                lastError = if (en) "Couldn't read audio from plugin" else "Не удалось прочитать аудио из плагина"
                            )
                        }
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

    private suspend fun materializeFromPlugin(ctx: Context, got: PluginRadioTrackResult): Track? {
        val tid = stableRadioId(got.artist, got.title)
        val absId = abs(tid)
        val dir = cacheDir(ctx)
        val ext = got.audioExt.lowercase(Locale.US).filter { it.isLetterOrDigit() }.ifBlank { "m4a" }
        val audioFile = File(dir, "radio_${absId}.$ext")
        val tmp = File(dir, "radio_${absId}.$ext.tmp")
        val copied = runCatching {
            ctx.contentResolver.openInputStream(got.audioUri)?.use { ins ->
                FileOutputStream(tmp).use { fos -> ins.copyTo(fos, 32768) }
            } ?: return@runCatching false
            if (tmp.length() < 48_000L) { tmp.delete(); return@runCatching false }
            if (!tmp.renameTo(audioFile)) { tmp.copyTo(audioFile, overwrite = true); tmp.delete() }
            audioFile.setLastModified(System.currentTimeMillis())
            true
        }.getOrDefault(false)
        if (!copied) { runCatching { tmp.delete() }; return null }

        val artF = artFileFor(ctx, tid)
        if (!artF.exists() || artF.length() < 512L) {
            val copiedArt = got.artUri?.let { u ->
                runCatching {
                    ctx.contentResolver.openInputStream(u)?.use { ins ->
                        val bytes = ins.readBytes()
                        if (bytes.size in 512..4_500_000) { artF.writeBytes(bytes); true } else false
                    } ?: false
                }.getOrDefault(false)
            } ?: false
            if (!copiedArt && got.artworkUrl.startsWith("http")) {
                runCatching {
                    val req = Request.Builder().url(got.artworkUrl).header("User-Agent", "Resona/6.4").build()
                    httpClient.newCall(req).execute().use { r ->
                        val bytes = if (r.isSuccessful) r.body?.bytes() else null
                        if (bytes != null && bytes.size in 512..4_500_000) artF.writeBytes(bytes)
                    }
                }
            }
        }
        if (got.lrcText.length > 20) {
            runCatching { lrcFileFor(ctx, tid).writeText(got.lrcText, Charsets.UTF_8) }
        }

        val baseTrack = Track(
            id = tid, uri = Uri.fromFile(audioFile), title = got.title, artist = got.artist,
            durationMs = got.durationMs.takeIf { it > 15_000L } ?: 180_000L,
            fileName = audioFile.name, folderPath = "Radio", album = got.album,
            isRadio = true, artworkUrl = got.artworkUrl
        )
        val meta = TrackAnalyzer.analyzeSingle(ctx, baseTrack)
        val analyzed = if (meta != null) TrackRepository.applyMeta(baseTrack, meta) else baseTrack
        val realDur = probeDurationMs(audioFile)
        return if (realDur > 20_000L) analyzed.copy(durationMs = realDur) else analyzed
    }

    fun likeTrack(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        appCtx = app
        RadioStore.markLiked(track.artist, track.title)
        LastFmStore.loveTrack(track)
        _uiState.update { it.copy(likedKeys = RadioStore.likedKeys.value, lastLikedTitle = "${track.artist} — ${track.title}") }
        val en = AppStrings.current().isEn
        AppToast.show(if (en) "Saved to Radio Likes · wave tuned" else "Сохранено в лайки Радио · волна подстроена")
        scope.launch {
            PluginManager.sendRadioFeedback(
                ctx = app, action = "like", artist = track.artist, title = track.title,
                album = track.album, artworkUrl = track.artworkUrl, durationMs = track.durationMs
            )
            syncFromPlugin(app)
        }
    }

    fun removeSavedLike(ctx: Context, item: PluginRadioSavedLike) {
        val app = ctx.applicationContext
        RadioStore.unmarkLiked(item.artist, item.title)
        _uiState.update {
            it.copy(
                savedLikes = it.savedLikes.filterNot { l -> l.id == item.id },
                likedKeys = RadioStore.likedKeys.value
            )
        }
        scope.launch {
            PluginManager.sendRadioFeedback(app, "unlike", item.artist, item.title)
            syncFromPlugin(app)
        }
    }

    fun dislikeTrack(ctx: Context, track: Track) {
        val app = ctx.applicationContext
        RadioStore.addDisliked(track.artist, track.title)
        scope.launch {
            PluginManager.sendRadioFeedback(app, "dislike", track.artist, track.title)
            deleteCachedFilesFor(app, track.id)
            refreshStats(app)
        }
        DjEngine.onRadioTrackDisliked(track.id)
    }

    fun clearCache(ctx: Context) {
        val app = ctx.applicationContext
        scope.launch {
            val activeIds = DjEngine.state.value.queue.filter { it.isRadio }.map { it.id }.toSet()
            cacheDir(app).listFiles()?.forEach { f ->
                if (activeIds.none { id -> f.name.contains(abs(id).toString()) }) runCatching { f.delete() }
            }
            PluginManager.clearPluginRadioCache(app)
            refreshStats(app)
        }
    }

    fun clearDislikes() {
        RadioStore.clearDislikes()
        _uiState.update { it.copy(dislikedCount = 0) }
        appCtx?.let { c -> scope.launch { PluginManager.sendRadioFeedback(c, "clear_dislikes") } }
    }

    private fun buildExcludeKeysJson(allTracks: List<Track>): String {
        val set = LinkedHashSet<String>(minOf(allTracks.size * 2 + 256, 3500))
        for (t in allTracks) {
            if (t.isRadio || t.isRemoteJam) continue
            set.add(RadioStore.normKey(t.artist, t.title))
            val primary = t.artist.substringBefore(',').substringBefore(" feat").trim()
            if (primary.isNotEmpty()) set.add(RadioStore.normKey(primary, t.title))
            if (set.size >= 3000) break
        }
        set.addAll(RadioStore.recentlyServedKeys(21))
        set.addAll(RadioStore.dislikedKeys())
        return JSONArray().apply { set.forEach { if (it.isNotEmpty()) put(it) } }.toString()
    }

    private fun pickDiverseSeeds(seed: Track?, allTracks: List<Track>): List<Pair<String, String>> {
        val seeds = ArrayList<Pair<String, String>>(6)
        val usedArts = HashSet<String>()
        fun addSeed(artist: String, title: String) {
            val a = artist.substringBefore(',').substringBefore(" feat").trim()
            val t = title.trim()
            if (a.isEmpty() || a.equals("Unknown", true) || t.isEmpty()) return
            if (usedArts.add(a.lowercase(Locale.ROOT))) seeds.add(a to t)
        }
        if (seed != null) addSeed(seed.artist, seed.title)
        RadioStore.recentLikedFeedback(6).shuffled().take(2).forEach { addSeed(it.artist, it.title) }
        LocalStatsStore.events.value.take(120).filter { it.listenedMs >= 30_000L }.shuffled().take(6).forEach {
            if (seeds.size < 5) addSeed(it.artist, it.title)
        }
        val favs = FavoritesStore.ids.value
        if (seeds.size < 5 && favs.isNotEmpty()) {
            allTracks.filter { it.id in favs }.shuffled().take(4).forEach { if (seeds.size < 5) addSeed(it.artist, it.title) }
        }
        if (seeds.size < 3 && allTracks.isNotEmpty()) {
            allTracks.shuffled().take(3).forEach { if (seeds.size < 4) addSeed(it.artist, it.title) }
        }
        return seeds
    }

    private fun fetchGeminiCandidatesJson(cfg: AiDjConfig, seed: Track?, allTracks: List<Track>, moodPrompt: String): String = runCatching {
        val evs = LocalStatsStore.events.value.take(300)
        val topArt = evs.groupingBy { splitTrackArtists(it.artist).firstOrNull()?.trim().orEmpty() }
            .eachCount().filterKeys { it.isNotEmpty() && !it.equals("Unknown", true) }
            .entries.sortedByDescending { it.value }.take(10).joinToString(", ") { it.key }
        val liked = RadioStore.recentLikedFeedback(6).joinToString("; ") { "${it.artist} - ${it.title}" }
        val disliked = RadioStore.recentDislikedFeedback(6).joinToString("; ") { "${it.artist} - ${it.title}" }
        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val daypart = when (hr) { in 5..11 -> "morning"; in 12..17 -> "afternoon"; in 18..21 -> "evening"; else -> "late night" }
        val prompt = buildString {
            appendLine("Recommend 12 real studio music tracks NOT in the listener's library for an endless DJ wave. Time: $daypart.")
            if (moodPrompt.isNotBlank()) appendLine("Target vibe: $moodPrompt")
            if (seed != null) appendLine("Seed: ${seed.artist} - ${seed.title}")
            if (topArt.isNotBlank()) appendLine("Top artists: $topArt")
            if (liked.isNotBlank()) appendLine("Liked on radio: $liked")
            if (disliked.isNotBlank()) appendLine("Disliked (avoid): $disliked")
            appendLine("""Return ONLY raw JSON array: [{"a":"Artist","t":"Title"}]""")
        }
        val payload = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("temperature", 0.95).put("maxOutputTokens", 520))
        val req = Request.Builder()
            .url(cfg.effectiveBaseUrl + "/v1beta/models/" + cfg.effectiveTextModelId + ":generateContent")
            .header("x-goog-api-key", cfg.effectiveDjKey)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        val txt = httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val raw = JSONObject(txt).optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            ?.let { parts -> buildString { for (i in 0 until parts.length()) parts.optJSONObject(i)?.optString("text")?.let { append(it) } } }
            .orEmpty()
        val sIdx = raw.indexOf('['); val eIdx = raw.lastIndexOf(']')
        if (sIdx >= 0 && eIdx > sIdx) JSONArray(raw.substring(sIdx, eIdx + 1)).toString() else "[]"
    }.getOrDefault("[]")

    private fun probeDurationMs(f: File): Long {
        val mmr = android.media.MediaMetadataRetriever()
        return try {
            mmr.setDataSource(f.absolutePath)
            mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L } finally { runCatching { mmr.release() } }
    }

    private fun cleanTempFiles(ctx: Context) {
        runCatching { cacheDir(ctx).listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() } }
    }

    private fun deleteCachedFilesFor(ctx: Context, trackId: Long) {
        val token = abs(trackId).toString()
        runCatching { cacheDir(ctx).listFiles()?.forEach { f -> if (f.name.contains(token)) f.delete() } }
    }

    private fun trimCache(ctx: Context, protectedIds: Set<Long>) {
        val limitBytes = RadioStore.config.value.cacheLimitMb.toLong() * 1024L * 1024L
        val keepTokens = (protectedIds + DjEngine.state.value.queue.filter { it.isRadio }.map { it.id }).map { abs(it).toString() }.toSet()
        val files = cacheDir(ctx).listFiles { f -> f.isFile && !f.name.endsWith(".tmp") }?.sortedByDescending { it.lastModified() } ?: return
        var acc = 0L
        for (f in files) {
            val sz = f.length()
            if (keepTokens.any { f.name.contains(it) } || acc + sz <= limitBytes) acc += sz else runCatching { f.delete() }
        }
    }

    private fun refreshStats(ctx: Context) {
        val files = cacheDir(ctx).listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: emptyArray()
        _uiState.update {
            it.copy(
                likedKeys = RadioStore.likedKeys.value,
                dislikedCount = maxOf(it.dislikedCount, RadioStore.dislikedCount()),
                cacheUsedMb = (files.sumOf { f -> f.length() } / (1024L * 1024L)).toInt(),
                cacheFileCount = files.count { f -> f.name.startsWith("radio_") }
            )
        }
    }
}
