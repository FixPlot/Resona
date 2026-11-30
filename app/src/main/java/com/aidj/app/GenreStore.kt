package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class GenreScanState(
    val isScanning: Boolean = false,
    val done: Int = 0,
    val total: Int = 0
)

object GenreStore {
    private val _artistGenres = MutableStateFlow(emptyMap<String, String>())
    val artistGenres = _artistGenres.asStateFlow()

    private val _scanState = MutableStateFlow(GenreScanState())
    val scanState = _scanState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val netGate = Semaphore(3)
    private val missedArtists = ConcurrentHashMap.newKeySet<String>()
    private var appCtx: Context? = null
    private var scanJob: Job? = null

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private val IGNORED_TAGS = setOf(
        "seen live", "favorites", "favourite", "favorite", "my music", "awesome", "love",
        "spotify", "under 2000 listeners", "all", "music", "good", "best", "check out",
        "russian", "english", "american", "british", "uk", "japanese", "german", "french",
        "swedish", "canadian", "australian", "male vocalists", "female vocalists",
        "singer-songwriter", "90s", "00s", "2000s", "2010s", "2020s", "80s", "70s", "60s"
    )

    private val ID3_GENRES = mapOf(
        0 to "Blues", 1 to "Rock", 4 to "Disco", 7 to "Hip-Hop / Rap", 8 to "Jazz",
        9 to "Metal", 13 to "Pop", 14 to "R&B / Soul", 15 to "Hip-Hop / Rap", 17 to "Rock",
        18 to "Techno", 20 to "Alternative", 24 to "Soundtrack", 26 to "Ambient",
        31 to "Trance", 32 to "Classical", 35 to "House", 52 to "Electronic",
        127 to "Drum & Bass", 131 to "Indie"
    )

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            val loaded = loadCache(app)
            if (loaded.isNotEmpty()) _artistGenres.value = loaded
        }
    }

    fun normalizeGenre(raw: String?): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals("unknown", true) || clean.equals("<unknown>", true) || clean.equals("other", true)) return ""
        Regex("""^\((\d{1,3})\)$""").matchEntire(clean)?.groupValues?.get(1)?.toIntOrNull()?.let { code ->
            return ID3_GENRES[code].orEmpty()
        }
        val low = clean.lowercase(Locale.ROOT).replace('_', ' ').replace(Regex("""\s+"""), " ").trim()
        if (low in IGNORED_TAGS || low.length < 2 || low.all { it.isDigit() }) return ""

        return when {
            listOf("drum and bass", "drum & bass", "drum n bass", "dnb", "d&b", "liquid funk", "liquid dnb", "neurofunk", "jump up", "jungle", "breakcore").any { low.contains(it) } -> "Drum & Bass"
            listOf("color bass", "colour bass", "dubstep", "brostep", "riddim", "melodic dubstep", "bass music", "uk bass").any { low.contains(it) } -> "Dubstep / Bass"
            listOf("future bass", "kawaii future", "melodic bass").any { low.contains(it) } -> "Future Bass"
            listOf("hyperpop", "digicore", "glitchcore", "glitch hop", "glitch", "dariacore").any { low.contains(it) } -> "Hyperpop / Glitch"
            listOf("phonk", "drift phonk").any { low.contains(it) } -> "Phonk"
            listOf("synthwave", "retrowave", "darksynth", "vaporwave", "cyberpunk").any { low.contains(it) } -> "Synthwave"
            listOf("house", "deep house", "tech house", "future house", "progressive house", "electro house", "slap house").any { low.contains(it) } -> "House"
            listOf("techno", "hardstyle", "hardcore", "gabber", "acid").any { low.contains(it) } -> "Techno / Hard"
            listOf("trance", "psytrance").any { low.contains(it) } -> "Trance"
            listOf("lo-fi", "lofi", "chillhop", "chillout", "chillwave", "downtempo", "trip-hop").any { low.contains(it) } -> "Lo-Fi / Chill"
            listOf("ambient", "drone", "new age", "atmospheric").any { low.contains(it) } -> "Ambient"
            listOf("soundtrack", "ost", "video game", "game music", "score", "anime", "j-pop", "vtuber").any { low.contains(it) } -> "Soundtrack / OST"
            listOf("electronic", "edm", "electro", "dance", "idm", "complextro", "chiptune", "midtempo", "nightcore").any { low.contains(it) } -> "Electronic"
            listOf("metal", "metalcore", "deathcore", "nu-metal", "nu metal", "heavy metal", "djent").any { low.contains(it) } -> "Metal"
            listOf("punk", "pop-punk", "pop punk", "post-punk", "emo").any { low.contains(it) } -> "Punk / Emo"
            listOf("indie rock", "indie pop", "indie", "shoegaze", "dream pop", "bedroom pop").any { low.contains(it) } -> "Indie"
            listOf("alternative", "alt rock", "grunge", "britpop").any { low.contains(it) } -> "Alternative"
            listOf("rock", "hard rock", "classic rock", "post-rock", "progressive rock").any { low.contains(it) } -> "Rock"
            listOf("hip-hop", "hip hop", "rap", "trap", "cloud rap", "boom bap", "drill").any { low.contains(it) } -> "Hip-Hop / Rap"
            listOf("r&b", "rnb", "soul", "funk", "neo-soul", "disco").any { low.contains(it) } -> "R&B / Funk"
            listOf("pop", "synthpop", "electropop", "dark pop", "k-pop", "russian pop").any { low.contains(it) } -> "Pop"
            listOf("jazz", "blues", "swing", "bossa").any { low.contains(it) } -> "Jazz / Blues"
            listOf("classical", "orchestral", "piano", "instrumental").any { low.contains(it) } -> "Instrumental"
            listOf("folk", "acoustic", "country").any { low.contains(it) } -> "Folk / Acoustic"
            else -> clean.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }.take(24)
        }
    }

    fun genreFor(track: Track, cache: Map<String, String> = _artistGenres.value): String {
        val emb = normalizeGenre(track.genre)
        if (emb.isNotEmpty()) return emb
        val arts = splitTrackArtists(track.artist)
        for (a in arts) {
            val g = cache[a.lowercase(Locale.ROOT)]
            if (!g.isNullOrEmpty()) return g
        }
        return ""
    }

    fun ensureResolved(ctx: Context, allTracks: List<Track>, force: Boolean = false) {
        init(ctx)
        val app = ctx.applicationContext
        if (force) missedArtists.clear()
        if (scanJob?.isActive == true && !force) return
        scanJob?.cancel()
        val snap = allTracks.toList()
        scanJob = scope.launch {
            val curCache = HashMap(_artistGenres.value)
            if (curCache.isEmpty()) curCache.putAll(loadCache(app))
            val todo = LinkedHashMap<String, String>()
            for (t in snap) {
                if (normalizeGenre(t.genre).isNotEmpty()) continue
                val primary = splitTrackArtists(t.artist).firstOrNull()?.trim().orEmpty()
                if (primary.isEmpty() || primary.equals("Unknown", true)) continue
                val k = primary.lowercase(Locale.ROOT)
                if (force || (k !in curCache && k !in missedArtists)) {
                    todo.putIfAbsent(k, primary)
                }
            }
            if (todo.isEmpty()) {
                _scanState.value = GenreScanState()
                return@launch
            }
            val total = todo.size
            val done = AtomicInteger(0)
            val lfmKey = LastFmStore.state.value.apiKey.trim()
            val dirty = AtomicInteger(0)
            _scanState.value = GenreScanState(true, 0, total)
            try {
                coroutineScope {
                    todo.entries.map { (k, artistName) ->
                        async {
                            netGate.withPermit {
                                val resolved = resolveArtistGenre(artistName, lfmKey)
                                if (resolved.isNotEmpty()) {
                                    synchronized(curCache) { curCache[k] = resolved }
                                    dirty.incrementAndGet()
                                } else {
                                    missedArtists.add(k)
                                }
                                val d = done.incrementAndGet()
                                _scanState.value = GenreScanState(true, d, total)
                                if (dirty.get() >= 10) {
                                    dirty.set(0)
                                    val copy = synchronized(curCache) { HashMap(curCache) }
                                    _artistGenres.value = copy
                                    saveCache(app, copy)
                                }
                            }
                        }
                    }.awaitAll()
                }
            } finally {
                val finalCopy = synchronized(curCache) { HashMap(curCache) }
                _artistGenres.value = finalCopy
                saveCache(app, finalCopy)
                _scanState.value = GenreScanState(false, total, total)
            }
        }
    }

    private fun resolveArtistGenre(artist: String, lfmKey: String): String {
        if (lfmKey.isNotBlank()) {
            fetchLastFmArtistGenre(artist, lfmKey)?.let { if (it.isNotEmpty()) return it }
        }
        fetchItunesArtistGenre(artist)?.let { if (it.isNotEmpty()) return it }
        fetchDeezerArtistGenre(artist)?.let { if (it.isNotEmpty()) return it }
        return ""
    }

    private fun fetchLastFmArtistGenre(artist: String, apiKey: String): String? = runCatching {
        val url = "https://ws.audioscrobbler.com/2.0/?method=artist.gettoptags&artist=${enc(artist)}&api_key=${enc(apiKey)}&autocorrect=1&format=json"
        val body = httpGet(url) ?: return@runCatching null
        val arr = JSONObject(body).optJSONObject("toptags")?.optJSONArray("tag") ?: return@runCatching null
        for (i in 0 until minOf(arr.length(), 10)) {
            val o = arr.optJSONObject(i) ?: continue
            val count = o.optInt("count", 0)
            if (i > 0 && count < 12) break
            val g = normalizeGenre(o.optString("name"))
            if (g.isNotEmpty()) return@runCatching g
        }
        null
    }.getOrNull()

    private fun fetchItunesArtistGenre(artist: String): String? = runCatching {
        val body = httpGet("https://itunes.apple.com/search?term=${enc(artist)}&entity=musicArtist&limit=4") ?: return@runCatching null
        val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching null
        val want = norm(artist)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val got = norm(o.optString("artistName"))
            if (got == want || (want.length >= 4 && (got.startsWith(want) || want.startsWith(got)))) {
                val g = normalizeGenre(o.optString("primaryGenreName"))
                if (g.isNotEmpty()) return@runCatching g
            }
        }
        null
    }.getOrNull()

    private fun fetchDeezerArtistGenre(artist: String): String? = runCatching {
        val sBody = httpGet("https://api.deezer.com/search/artist?q=${enc(artist)}&limit=3") ?: return@runCatching null
        val arr = JSONObject(sBody).optJSONArray("data") ?: return@runCatching null
        val want = norm(artist)
        var artId = 0L
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (norm(o.optString("name")) == want) { artId = o.optLong("id", 0L); break }
        }
        if (artId <= 0L) return@runCatching null
        val albBody = httpGet("https://api.deezer.com/artist/$artId/albums?limit=3") ?: return@runCatching null
        val albs = JSONObject(albBody).optJSONArray("data") ?: return@runCatching null
        for (i in 0 until albs.length()) {
            val albId = albs.optJSONObject(i)?.optLong("id", 0L) ?: continue
            val dBody = httpGet("https://api.deezer.com/album/$albId") ?: continue
            val gArr = JSONObject(dBody).optJSONObject("genres")?.optJSONArray("data") ?: continue
            for (j in 0 until gArr.length()) {
                val g = normalizeGenre(gArr.optJSONObject(j)?.optString("name"))
                if (g.isNotEmpty()) return@runCatching g
            }
        }
        null
    }.getOrNull()

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Resona/4.25").build()
        client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun loadCache(ctx: Context): Map<String, String> = runCatching {
        val f = File(ctx.filesDir, "artist_genres.json")
        if (!f.exists() || f.length() < 4L) return emptyMap()
        val o = JSONObject(f.readText())
        val map = HashMap<String, String>(o.length())
        val it = o.keys()
        while (it.hasNext()) { val k = it.next(); o.optString(k).takeIf { v -> v.isNotBlank() }?.let { v -> map[k] = v } }
        map
    }.getOrDefault(emptyMap())

    private fun saveCache(ctx: Context, map: Map<String, String>) {
        runCatching {
            val o = JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            val f = File(ctx.filesDir, "artist_genres.json")
            val tmp = File(ctx.filesDir, "artist_genres.json.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }
}
