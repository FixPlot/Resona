package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

@Immutable
data class GenreScanState(
    val isScanning: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val stage: String = "",
    val lastError: String = ""
)

private data class AiBatchResult(
    val genres: Map<String, String> = emptyMap(),
    val error: String? = null
)

object GenreStore {
    private const val CACHE_FILE = "artist_genres_v4.json"
    private const val HTTPS = "https" + "://"

    private val _artistGenres = MutableStateFlow(emptyMap<String, String>())
    val artistGenres = _artistGenres.asStateFlow()

    private val _scanState = MutableStateFlow(GenreScanState())
    val scanState = _scanState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val netGate = Semaphore(2)
    private val aiGate = Semaphore(1)
    private val mbMutex = Mutex()
    private val itunesMutex = Mutex()
    @Volatile private var lastMbReqMs = 0L
    @Volatile private var lastItunesReqMs = 0L
    private val missedArtists = ConcurrentHashMap.newKeySet<String>()
    private var appCtx: Context? = null
    private var scanJob: Job? = null

    private val webClient by lazy { AppHttp.withTimeouts(7, 12, 10) }
    private val normalizedCache = ConcurrentHashMap<String, String>()
    private val strictNormalizedCache = ConcurrentHashMap<String, String>()
    private val id3NumRx = Regex("""^\((\d{1,3})\)$""")
    private val spacesRx = Regex("""\s+""")

    private val COARSE_GENRES = setOf("Electronic", "Hip-Hop / Rap", "Pop", "Rock", "Alternative")
    private val NON_PHONK_WEB_OVERRIDES = setOf(
        "Pop", "Indie", "Alternative", "Rock", "Post-Punk", "Punk / Emo", "Metal",
        "Soundtrack / OST", "Folk / Acoustic", "Jazz / Blues", "Instrumental", "R&B / Funk",
        "Drum & Bass", "Color Bass / Melodic", "Dubstep / Bass", "Hyperpop / Digicore",
        "Synthwave / Retrowave", "House", "Trance", "Lo-Fi / Chill", "Ambient"
    )

    private val BOUNDARY_KW = setOf(
        "ost", "vgm", "dub", "ska", "emo", "rap", "pop", "dnb", "d&b", "edm", "idm",
        "rnb", "r&b", "acid", "funk", "soul", "wave", "рок", "поп", "рэп", "эмо", "ска"
    )

    private val GENRE_RULES: List<Pair<String, List<String>>> = listOf(
        "Phonk" to listOf(
            "phonk", "drift phonk", "brazilian phonk", "phonk house", "cowbell",
            "memphis rap", "funk automotivo", "funk mandel", "montagem",
            "фонк", "дрифт-фонк", "дрифт фонк", "бразильский фонк"
        ),
        "Drum & Bass" to listOf(
            "drum and bass", "drum & bass", "drum n bass", "drum'n'bass", "dnb", "d&b",
            "liquid funk", "liquid dnb", "neurofunk", "jump up", "dancefloor dnb",
            "jungle", "breakcore",
            "драм-н-бэйс", "драм-н-бейс", "драм энд бэйс", "ликвид фанк", "нейрофанк", "брейккор", "джангл"
        ),
        "Color Bass / Melodic" to listOf(
            "color bass", "colour bass", "melodic dubstep", "melodic bass",
            "future bass", "kawaii future", "kawaii bass", "future riddim", "anime bass",
            "колор-бас", "колор бас", "фьючер-бас", "фьючер бас", "мелодик дабстеп", "мелодик бас"
        ),
        "Dubstep / Bass" to listOf(
            "dubstep", "brostep", "riddim", "tearout", "deathstep", "bass music",
            "uk bass", "midtempo", "hybrid trap",
            "дабстеп", "бас-музыка", "риддим", "мидтемпо"
        ),
        "Hyperpop / Digicore" to listOf(
            "hyperpop", "hyper-pop", "digicore", "glitchcore", "dariacore", "scenecore",
            "krushclub", "sigilkore", "hexd", "angelcore", "webcore", "glitch hop", "glitch",
            "гиперпоп", "диджикор", "глитчкор", "глитч", "крашклаб", "сиджилкор"
        ),
        "Synthwave / Retrowave" to listOf(
            "synthwave", "retrowave", "darksynth", "vaporwave", "cyberpunk", "outrun",
            "coldwave", "hardwave", "wave",
            "синтвейв", "ретровейв", "вейпорвейв", "киберпанк"
        ),
        "House" to listOf(
            "house", "deep house", "tech house", "future house", "progressive house",
            "electro house", "slap house", "bass house", "big room", "uk garage", "speed garage",
            "хаус", "дип-хаус", "тек-хаус", "бигрум", "гэридж"
        ),
        "Techno / Hard" to listOf(
            "techno", "hardstyle", "hardcore", "gabber", "acid", "rawstyle", "frenchcore",
            "hardbass", "uptempo",
            "техно", "хардстайл", "хардкор", "габбер", "хардбасс"
        ),
        "Trance" to listOf("trance", "psytrance", "uplifting trance", "eurotrance", "транс", "псайтранс"),
        "Lo-Fi / Chill" to listOf(
            "lo-fi", "lofi", "chillhop", "chillout", "chillwave", "downtempo", "trip-hop",
            "лоу-фай", "лоуфай", "чилл", "чиллаут", "чиллоут", "даунтемпо", "трип-хоп"
        ),
        "Ambient" to listOf("ambient", "drone", "new age", "atmospheric", "эмбиент", "амбиент", "нью-эйдж", "атмосферная"),
        "Soundtrack / OST" to listOf(
            "soundtrack", "ost", "vgm", "video game", "game music", "score", "anime",
            "j-pop", "j-rock", "vtuber", "virtual youtuber", "vocaloid", "utaite", "doujin", "touhou",
            "саундтрек", "киномузыка", "игровая музыка", "аниме", "джей-поп", "вокалоид"
        ),
        "Electronic" to listOf(
            "electronic", "eletronic", "edm", "electro", "dance", "idm", "complextro", "chiptune",
            "nightcore", "breakbeat", "eurodance", "electronica", "future funk", "bitpop",
            "электронная", "электроника", "электро", "танцевальная", "клубная", "чиптюн", "найткор", "брейкбит"
        ),
        "Metal" to listOf("metal", "metalcore", "deathcore", "nu-metal", "nu metal", "heavy metal", "djent", "метал", "металл", "металкор", "дэткор"),
        "Post-Punk" to listOf("post-punk", "post punk", "russian post-punk", "darkwave", "gothic rock", "new wave", "пост-панк", "пост панк", "дарквейв"),
        "Punk / Emo" to listOf("punk", "pop-punk", "pop punk", "emo", "skate punk", "панк", "поп-панк", "эмо"),
        "Indie" to listOf("indie rock", "indie pop", "indie", "shoegaze", "dream pop", "bedroom pop", "инди", "шугейз", "дрим-поп"),
        "Alternative" to listOf(
            "alternative", "alternativt", "alt rock", "alt-pop", "alt pop", "grunge", "britpop",
            "neo-psychedelia", "neo psychedelia", "psychedelic", "rapcore", "rap rock", "art rock",
            "альтернатив", "альт-рок", "альт-поп", "гранж", "бритпоп", "брит-поп"
        ),
        "Rock" to listOf("rock", "hard rock", "classic rock", "post-rock", "progressive rock", "рок", "хард-рок", "пост-рок"),
        "Hip-Hop / Rap" to listOf(
            "hip-hop", "hip hop", "rap", "trap", "cloud rap", "boom bap", "drill", "russian rap", "emo rap",
            "хип-хоп", "хип хоп", "рэп", "русский рэп", "трэп", "дрилл", "клауд-рэп"
        ),
        "Brazilian" to listOf("brazilian", "brasil", "baile", "mpb", "sertanejo", "бразильская", "бразильский"),
        "Latin" to listOf("latin", "reggaeton", "salsa", "bachata", "латина", "латино", "реггетон", "сальса"),
        "Reggae" to listOf("reggae", "dancehall", "ska", "dub", "регги", "дэнсхолл", "ска"),
        "R&B / Funk" to listOf("r&b", "rnb", "soul", "funk", "neo-soul", "disco", "рнб", "соул", "фанк", "диско"),
        "Pop" to listOf(
            "pop", "synthpop", "electropop", "dark pop", "europop", "adult contemporary",
            "dance pop", "art pop", "k-pop", "russian pop", "chanson",
            "поп", "синтипоп", "синти-поп", "электропоп", "кей-поп", "к-поп", "эстрада", "шансон"
        ),
        "Jazz / Blues" to listOf("jazz", "blues", "swing", "bossa", "джаз", "блюз", "свинг", "босса"),
        "Instrumental" to listOf("classical", "orchestral", "piano", "instrumental", "классическая", "классика", "оркестровая", "фортепиано", "инструментал", "неоклассика"),
        "Folk / Acoustic" to listOf("folk", "acoustic", "country", "singer-songwriter", "фолк", "акустика", "акустическая", "кантри", "авторская песня", "народная", "бард"),
        "World" to listOf("world", "ethnic", "celtic", "мировая", "этническая", "кельтская"),
        "Spoken / Comedy" to listOf("comedy", "spoken", "podcast", "комедия", "разговорный", "подкаст", "стендап")
    )

    private val TRACK_HINT_RULES: List<Pair<String, List<String>>> = listOf(
        "Phonk" to listOf("phonk", "фонк", "drift phonk", "brazilian phonk", "funk automotivo", "montagem"),
        "Drum & Bass" to listOf("dnb", "drum & bass", "drum and bass", "liquid dnb", "liquid funk", "neurofunk", "breakcore"),
        "Color Bass / Melodic" to listOf("color bass", "colour bass", "melodic dubstep", "future bass", "future riddim"),
        "Dubstep / Bass" to listOf("dubstep", "riddim", "tearout"),
        "Hyperpop / Digicore" to listOf("hyperpop", "digicore", "glitchcore", "dariacore", "krushclub", "sigilkore"),
        "Synthwave / Retrowave" to listOf("synthwave", "retrowave", "vaporwave", "darksynth"),
        "Techno / Hard" to listOf("hardstyle", "frenchcore", "hardbass", "rawstyle"),
        "Lo-Fi / Chill" to listOf("lo-fi", "lofi", "chillhop"),
        "Post-Punk" to listOf("post-punk", "пост-панк")
    )

    private val ARTIST_EXPLICIT_HINTS: List<Pair<String, List<String>>> = listOf(
        "Soundtrack / OST" to listOf(
            "hatsune miku", "kasane teto", "kagamine rin", "kagamine len", "megurine luka",
            "vocaloid", "hoyo-mix", "hoyoverse", "hololive", "neuro-sama", "evil neuro",
            "toby fox", "c418", "lena raine", "christopher larkin"
        ),
        "Phonk" to listOf("phonk")
    )

    private val GENRE_RU = mapOf(
        "Phonk" to "Фонк",
        "Drum & Bass" to "Драм-н-бэйс",
        "Color Bass / Melodic" to "Колор-бас / Мелодик",
        "Dubstep / Bass" to "Дабстеп / Бас",
        "Hyperpop / Digicore" to "Гиперпоп / Диджикор",
        "Synthwave / Retrowave" to "Синтвейв / Ретро",
        "House" to "Хаус",
        "Techno / Hard" to "Техно / Хард",
        "Trance" to "Транс",
        "Lo-Fi / Chill" to "Лоу-фай / Чилл",
        "Ambient" to "Эмбиент",
        "Soundtrack / OST" to "Саундтрек / OST",
        "Electronic" to "Электроника",
        "Metal" to "Метал",
        "Post-Punk" to "Пост-панк",
        "Punk / Emo" to "Панк / Эмо",
        "Indie" to "Инди",
        "Alternative" to "Альтернатива",
        "Rock" to "Рок",
        "Hip-Hop / Rap" to "Хип-хоп / Рэп",
        "Brazilian" to "Бразильская",
        "Latin" to "Латина",
        "Reggae" to "Регги",
        "R&B / Funk" to "R&B / Фанк",
        "Pop" to "Поп",
        "Jazz / Blues" to "Джаз / Блюз",
        "Instrumental" to "Инструментал",
        "Folk / Acoustic" to "Фолк / Акустика",
        "World" to "Мировая музыка",
        "Spoken / Comedy" to "Разговорный"
    )

    private val IGNORED_TAGS = setOf(
        "seen live", "favorites", "favourite", "favorite", "my music", "awesome", "love",
        "spotify", "under 2000 listeners", "all", "music", "good", "best", "check out",
        "russian", "english", "american", "british", "uk", "japanese", "german", "french",
        "swedish", "canadian", "australian", "male vocalists", "female vocalists",
        "90s", "00s", "2000s", "2010s", "2020s", "80s", "70s", "60s",
        "furry", "monstercat", "seattle", "awesomename", "politically charged", "ncs",
        "разное", "другое", "неизвестно", "без жанра", "музыка", "песни", "новинки", "хиты"
    )

    private val ID3_GENRES = mapOf(
        0 to "Jazz / Blues", 1 to "Rock", 4 to "R&B / Funk", 7 to "Hip-Hop / Rap", 8 to "Jazz / Blues",
        9 to "Metal", 13 to "Pop", 14 to "R&B / Funk", 15 to "Hip-Hop / Rap", 17 to "Rock",
        18 to "Techno / Hard", 20 to "Alternative", 24 to "Soundtrack / OST", 26 to "Ambient",
        31 to "Trance", 32 to "Instrumental", 35 to "House", 52 to "Electronic",
        127 to "Drum & Bass", 131 to "Indie"
    )

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            runCatching {
                File(app.filesDir, "artist_genres.json").delete()
                File(app.filesDir, "artist_genres_v2.json").delete()
                File(app.filesDir, "artist_genres_v3.json").delete()
            }
            val loaded = loadCache(app)
            if (loaded.isNotEmpty() && _artistGenres.value.isEmpty()) {
                _artistGenres.value = loaded
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        val prev = _scanState.value
        _scanState.value = GenreScanState(false, prev.done, prev.total, "", prev.lastError)
    }

    private fun containsWord(hay: String, kw: String): Boolean {
        var idx = hay.indexOf(kw)
        while (idx >= 0) {
            val leftOk = idx == 0 || !hay[idx - 1].isLetterOrDigit()
            val rightPos = idx + kw.length
            val rightOk = rightPos >= hay.length || !hay[rightPos].isLetterOrDigit()
            if (leftOk && rightOk) return true
            idx = hay.indexOf(kw, idx + 1)
        }
        return false
    }

    private fun matchesKeyword(hay: String, kw: String): Boolean =
        if (kw in BOUNDARY_KW) containsWord(hay, kw) else hay.contains(kw)

    fun normalizeGenre(raw: String?, strict: Boolean = false): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return ""
        val cache = if (strict) strictNormalizedCache else normalizedCache
        cache[clean]?.let { return it }
        val resolved = computeNormalizedGenre(clean, strict)
        if (cache.size < 2048) cache[clean] = resolved
        return resolved
    }

    private fun computeNormalizedGenre(clean: String, strict: Boolean): String {
        if (clean.equals("unknown", true) || clean.equals("<unknown>", true) || clean.equals("other", true) || clean.equals("none", true)) return ""
        id3NumRx.matchEntire(clean)?.groupValues?.get(1)?.toIntOrNull()?.let { code ->
            return ID3_GENRES[code].orEmpty()
        }
        val low = clean.lowercase(Locale.ROOT).replace('_', ' ').replace(spacesRx, " ").trim()
        if (low in IGNORED_TAGS || low.length < 2 || low.all { it.isDigit() }) return ""
        for ((label, keys) in GENRE_RULES) {
            for (k in keys) if (matchesKeyword(low, k)) return label
        }
        if (strict) return ""
        return clean.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }.take(26)
    }

    fun displayGenre(rawOrCanonical: String?, isEn: Boolean = AppStrings.current().isEn): String {
        val canon = normalizeGenre(rawOrCanonical)
        if (canon.isEmpty()) return rawOrCanonical?.trim().orEmpty()
        return if (isEn) canon else (GENRE_RU[canon] ?: canon)
    }

    private fun detectTrackHintGenre(track: Track): String {
        val hay = (track.title + " " + track.album + " " + track.fileName).lowercase(Locale.ROOT)
        for ((label, keys) in TRACK_HINT_RULES) {
            for (k in keys) if (containsWord(hay, k)) return label
        }
        val artLow = track.artist.lowercase(Locale.ROOT)
        for ((label, keys) in ARTIST_EXPLICIT_HINTS) {
            for (k in keys) if (artLow.contains(k)) return label
        }
        return ""
    }

    private fun hasExplicitPhonkHint(artist: String, tracks: List<Track>): Boolean {
        val hay = buildString {
            append(artist.lowercase(Locale.ROOT))
            for (t in tracks.take(6)) {
                append(' ').append(t.title.lowercase(Locale.ROOT))
                append(' ').append(t.album.lowercase(Locale.ROOT))
                append(' ').append(t.genre.lowercase(Locale.ROOT))
            }
        }
        return listOf("phonk", "фонк", "memphis", "cowbell", "montagem", "automotivo", "mandel").any { hay.contains(it) }
    }

    private fun refineCoarseTrackWithAudio(coarse: String, track: Track): String {
        if (coarse == "Electronic") {
            if (track.bpm in 170f..180f && track.energy >= 0.65f && minOf(track.introBass, track.outroBass) >= 0.48f) {
                return "Drum & Bass"
            }
        }
        return coarse
    }

    fun genreFor(track: Track, cache: Map<String, String> = _artistGenres.value): String {
        TrackMetaStore.getOverride(track.id)?.genre?.trim()?.takeIf { it.isNotEmpty() }?.let { manual ->
            return normalizeGenre(manual, strict = false).ifEmpty { manual }
        }

        val hint = detectTrackHintGenre(track)
        if (hint.isNotEmpty()) return hint

        val emb = normalizeGenre(track.genre, strict = true)
        if (emb.isNotEmpty() && emb !in COARSE_GENRES) return emb

        val arts = splitTrackArtists(track.artist)
        var coarseCached = ""
        for (a in arts) {
            val g = normalizeGenre(cache[a.lowercase(Locale.ROOT)], strict = true)
            if (g.isEmpty()) continue
            if (g !in COARSE_GENRES) return g
            if (coarseCached.isEmpty()) coarseCached = g
        }

        if (emb.isNotEmpty()) return refineCoarseTrackWithAudio(emb, track)
        if (coarseCached.isNotEmpty()) return refineCoarseTrackWithAudio(coarseCached, track)
        return refineCoarseTrackWithAudio("", track)
    }

    fun ensureResolved(ctx: Context, allTracks: List<Track>, force: Boolean = false) {
        init(ctx)
        val app = ctx.applicationContext
        if (force) missedArtists.clear()
        if (scanJob?.isActive == true && !force) return
        scanJob?.cancel()
        val snap = allTracks.toList()
        val jobRef = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val selfJob = coroutineContext[kotlinx.coroutines.Job]
            val curCache = HashMap(_artistGenres.value)
            if (curCache.isEmpty()) curCache.putAll(loadCache(app))

            val artistTracksMap = LinkedHashMap<String, MutableList<Track>>()
            val canonicalNames = LinkedHashMap<String, String>()
            for (t in snap) {
                val primary = splitTrackArtists(t.artist).firstOrNull()?.trim().orEmpty()
                if (primary.isEmpty() || primary.equals("Unknown", true)) continue
                val k = primary.lowercase(Locale.ROOT)
                canonicalNames.putIfAbsent(k, primary)
                artistTracksMap.getOrPut(k) { ArrayList() }.add(t)
            }

            val todo = LinkedHashMap<String, String>()
            for ((k, name) in canonicalNames) {
                val tracksOfArt = artistTracksMap[k].orEmpty()
                val specificEmb = tracksOfArt.asSequence()
                    .map { normalizeGenre(it.genre, strict = true) }
                    .firstOrNull { it.isNotEmpty() && it !in COARSE_GENRES }
                if (specificEmb != null) {
                    if (curCache[k] != specificEmb) synchronized(curCache) { curCache[k] = specificEmb }
                    continue
                }
                val existing = curCache[k].orEmpty()
                val needLookup = existing.isEmpty() || force
                if (needLookup && (force || k !in missedArtists)) {
                    todo[k] = name
                }
            }

            if (todo.isEmpty()) {
                val copy = synchronized(curCache) { HashMap(curCache) }
                _artistGenres.value = copy
                saveCache(app, copy)
                if (scanJob === selfJob) _scanState.value = GenreScanState()
                return@launch
            }

            val total = todo.size
            val done = AtomicInteger(0)
            val effAi = LibraryAiClient.effectiveConfig()
            val hasAiKey = effAi != null
            val aiStageLabel = effAi?.provider?.shortLabel ?: "AI"
            val remainingKeys = ConcurrentHashMap.newKeySet<String>()
            remainingKeys.addAll(todo.keys)
            val verifyPhonkKeys = ConcurrentHashMap.newKeySet<String>()
            var lastErrMsg = ""

            _scanState.value = GenreScanState(true, 0, total, if (hasAiKey) aiStageLabel else "Web", "")
            try {
                if (effAi != null) {
                    val batches = todo.keys.toList().chunked(15)
                    var consecutiveFails = 0
                    for ((bIdx, batch) in batches.withIndex()) {
                        ensureActive()
                        val batchStage = aiStageLabel + " " + (bIdx + 1) + "/" + batches.size
                        _scanState.value = GenreScanState(true, done.get().coerceAtMost(total), total, batchStage, lastErrMsg)
                        aiGate.withPermit {
                            val res = classifyBatchWithAi(effAi, batch, canonicalNames, artistTracksMap, curCache)
                            if (res.error != null) {
                                lastErrMsg = res.error
                                consecutiveFails++
                                _scanState.value = GenreScanState(true, done.get().coerceAtMost(total), total, batchStage, lastErrMsg)
                            } else {
                                consecutiveFails = 0
                                lastErrMsg = ""
                            }
                            var hits = 0
                            synchronized(curCache) {
                                for ((k, g) in res.genres) {
                                    curCache[k] = g
                                    remainingKeys.remove(k)
                                    if (g == "Phonk" && !hasExplicitPhonkHint(canonicalNames[k].orEmpty(), artistTracksMap[k].orEmpty())) {
                                        verifyPhonkKeys.add(k)
                                    }
                                    hits++
                                }
                            }
                            if (hits > 0) {
                                val d = done.addAndGet(hits)
                                val copy = synchronized(curCache) { HashMap(curCache) }
                                _artistGenres.value = copy
                                saveCache(app, copy)
                                _scanState.value = GenreScanState(true, d.coerceAtMost(total), total, batchStage, lastErrMsg)
                            }
                        }
                        if (consecutiveFails >= 2) break
                        if (bIdx < batches.lastIndex) delay(350L)
                    }
                }

                val phonkCheck = verifyPhonkKeys.toList()
                if (phonkCheck.isNotEmpty()) {
                    _scanState.value = GenreScanState(true, done.get().coerceAtMost(total), total, "Verify", lastErrMsg)
                    coroutineScope {
                        phonkCheck.map { k ->
                            async {
                                netGate.withPermit {
                                    ensureActive()
                                    val artistName = canonicalNames[k] ?: return@withPermit
                                    val tracksOfArt = artistTracksMap[k].orEmpty()
                                    val webG = verifyAgainstWeb(artistName, tracksOfArt)
                                    if (webG.isNotEmpty() && webG != "Phonk") {
                                        synchronized(curCache) { curCache[k] = webG }
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    val copy = synchronized(curCache) { HashMap(curCache) }
                    _artistGenres.value = copy
                    saveCache(app, copy)
                }

                val webTodo = remainingKeys.toList()
                if (webTodo.isNotEmpty()) {
                    val dirty = AtomicInteger(0)
                    _scanState.value = GenreScanState(true, done.get().coerceAtMost(total), total, "Web", lastErrMsg)
                    coroutineScope {
                        webTodo.map { k ->
                            async {
                                netGate.withPermit {
                                    ensureActive()
                                    val artistName = canonicalNames[k] ?: return@withPermit
                                    val tracksOfArt = artistTracksMap[k].orEmpty()
                                    val resolved = resolveArtistWeb(artistName, tracksOfArt)
                                    if (resolved.isNotEmpty()) {
                                        synchronized(curCache) { curCache[k] = resolved }
                                        dirty.incrementAndGet()
                                    } else {
                                        missedArtists.add(k)
                                    }
                                    val d = done.incrementAndGet()
                                    _scanState.value = GenreScanState(true, d.coerceAtMost(total), total, "Web", lastErrMsg)
                                    if (dirty.get() >= 6 && dirty.getAndSet(0) >= 6) {
                                        val copy = synchronized(curCache) { HashMap(curCache) }
                                        _artistGenres.value = copy
                                        saveCache(app, copy)
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                }
            } finally {
                val finalCopy = synchronized(curCache) { HashMap(curCache) }
                _artistGenres.value = finalCopy
                saveCache(app, finalCopy)
                if (scanJob === selfJob) {
                    _scanState.value = GenreScanState(false, done.get().coerceAtMost(total), total, "", lastErrMsg)
                }
            }
        }
        scanJob = jobRef
        jobRef.start()
    }

    private suspend fun classifyBatchWithAi(
        cfg: LibraryAiConfig,
        batchKeys: List<String>,
        canonicalNames: Map<String, String>,
        artistTracksMap: Map<String, List<Track>>,
        curCache: Map<String, String>
    ): AiBatchResult {
        val allowed = listOf(
            "Pop", "Indie", "Alternative", "Rock", "Post-Punk", "Punk / Emo", "Metal",
            "Hip-Hop / Rap", "R&B / Funk", "Electronic", "House", "Drum & Bass",
            "Color Bass / Melodic", "Dubstep / Bass", "Hyperpop / Digicore",
            "Synthwave / Retrowave", "Techno / Hard", "Trance", "Lo-Fi / Chill",
            "Ambient", "Phonk", "Soundtrack / OST", "Jazz / Blues", "Instrumental",
            "Folk / Acoustic", "Unknown"
        )
        val sys = buildString {
            appendLine("You are a music genre classifier for a DJ library.")
            appendLine("For each numbered artist, pick ONE accurate primary genre from this exact list:")
            appendLine(allowed.joinToString(", "))
            appendLine("Rules:")
            appendLine("- Classify every artist you recognize (mainstream, indie, EDM, NCS/Monstercat, Russian, anime/vocaloid, etc.).")
            appendLine("- Return \"Unknown\" only if genuinely unrecognized AND titles/BPM give no clue.")
            appendLine("- Assign 'Phonk' ONLY to true Memphis / Drift / Brazilian Phonk (Kordhell, DVRST, LXST CXNTURY, Ghostface Playa, MoonDeity, INTERWORLD, Freddie Dredd). NEVER use 'Phonk' as a fallback.")
            appendLine("- 'Color Bass / Melodic': color bass, kawaii future bass, melodic dubstep (Geoxor, Chime, Ace Aura, Virtual Riot, Au5, Skybreak, Steradlye, Chiru-san, Dakku).")
            appendLine("- 'Hyperpop / Digicore': hyperpop, digicore, glitchcore, krushclub, sigilkore (Odetari, 6arelyhuman, glaive, ericdoa, 100 gecs, brakence).")
            appendLine("- 'Drum & Bass': liquid DnB, neurofunk, jungle, breakcore (Netsky, Sub Focus, Pendulum, Noisia, Fox Stevenson, Feint, Wilkinson, Muzz, NCT, Rienk, Rameses B).")
            appendLine("- 'Soundtrack / OST': Vocaloid, VTubers, Anime & Game OST.")
            appendLine("- 'Post-Punk': post-punk, darkwave, coldwave, goth-rock (Molchat Doma, Kino, Jfarrari, Mareux, Ploho, Lebanon Hanover) — NEVER label post-punk/darkwave as generic Electronic.")
            appendLine("""Output ONLY raw JSON (no markdown, no explanation): {"items":[{"i":0,"g":"Exact Genre"}]}""")
        }

        val user = buildString {
            appendLine("Classify these artists:")
            batchKeys.forEachIndexed { idx, k ->
                val name = canonicalNames[k] ?: return@forEachIndexed
                val trs = artistTracksMap[k].orEmpty()
                val coArts = trs.flatMap { splitTrackArtists(it.artist) }
                    .filter { !it.equals(name, true) && !it.equals("Unknown", true) }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .take(2)
                    .joinToString(", ")
                val titles = trs.map { it.title.trim() }.filter { it.isNotEmpty() }.distinct().take(3).joinToString(", ")
                val bpms = trs.mapNotNull { it.bpm.takeIf { b -> b > 45f } }.sorted()
                val medBpm = if (bpms.isNotEmpty()) bpms[bpms.size / 2].toInt() else 0
                val embTag = trs.firstNotNullOfOrNull { normalizeGenre(it.genre, strict = true).takeIf { s -> s.isNotEmpty() } }
                    ?: synchronized(curCache) { curCache[k].orEmpty() }
                append("[").append(idx).append("] ").append(name)
                if (coArts.isNotEmpty()) append(" | feat: ").append(coArts)
                if (titles.isNotEmpty()) append(" | tracks: ").append(titles)
                if (medBpm > 0) append(" | ").append(medBpm).append("bpm")
                if (embTag.isNotEmpty()) append(" | tag:").append(embTag)
                appendLine()
            }
        }

        var rawText = ""
        var lastErr: String? = null
        for (attempt in 0 until 2) {
            val res = LibraryAiClient.complete(
                systemPrompt = sys,
                userPrompt = user,
                expectJson = true,
                temperature = 0.05,
                maxTokens = 4096,
                overrideConfig = cfg,
                timeoutSec = 95
            )
            if (res.isSuccess) {
                rawText = res.text.orEmpty()
                lastErr = null
                break
            }
            lastErr = cfg.provider.shortLabel + " (" + res.code + "): " + (res.error ?: "error")
            val errLow = res.error.orEmpty().lowercase(Locale.ROOT)
            val transientHttp = res.code == 429 || res.code == 502 || res.code == 503 || res.code == 504
            val isTimeout = res.code == -1 && ("timeout" in errLow || "timed out" in errLow)
            val dnsErr = "unable to resolve" in errLow
            if ((transientHttp || isTimeout) && !dnsErr) {
                delay(2200L * (attempt + 1))
            } else {
                break
            }
        }
        if (rawText.isBlank()) return AiBatchResult(emptyMap(), lastErr ?: "Empty AI response")

        val parsed = parseAiGenreBatch(rawText, batchKeys, canonicalNames)
        return if (parsed.isEmpty()) {
            val preview = rawText.replace('\n', ' ').trim().take(70)
            AiBatchResult(emptyMap(), "Bad AI JSON: " + preview)
        } else {
            AiBatchResult(parsed, null)
        }
    }

    private fun parseAiGenreBatch(
        rawText: String,
        batchKeys: List<String>,
        canonicalNames: Map<String, String>
    ): Map<String, String> {
        val cleaned = rawText.trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val out = LinkedHashMap<String, String>()
        val nameToKey = HashMap<String, String>(batchKeys.size)
        for (k in batchKeys) {
            nameToKey[k] = k
            canonicalNames[k]?.lowercase(Locale.ROOT)?.let { nameToKey[it] = k }
        }

        fun consumeEntry(o: JSONObject) {
            val idx = when {
                o.has("i") -> o.optInt("i", -1)
                o.has("id") -> o.optInt("id", -1)
                o.has("idx") -> o.optInt("idx", -1)
                o.has("index") -> o.optInt("index", -1)
                else -> -1
            }
            val rawG = o.optString("g", o.optString("genre", o.optString("category", ""))).trim()
            if (rawG.isEmpty() || rawG.equals("Unknown", true)) return
            val g = normalizeGenre(rawG, strict = true)
            if (g.isEmpty()) return
            if (idx in batchKeys.indices) {
                out[batchKeys[idx]] = g
            } else {
                val aName = o.optString("artist", o.optString("a", o.optString("name", ""))).trim().lowercase(Locale.ROOT)
                nameToKey[aName]?.let { out[it] = g }
            }
        }

        // 1. Try top-level JSONArray: [{"i":0,"g":"Pop"}, ...]
        val aStart = cleaned.indexOf('[')
        val aEnd = cleaned.lastIndexOf(']')
        val oStart = cleaned.indexOf('{')
        val oEnd = cleaned.lastIndexOf('}')

        if (aStart >= 0 && aEnd > aStart && (oStart < 0 || aStart < oStart)) {
            runCatching {
                val arr = JSONArray(cleaned.substring(aStart, aEnd + 1))
                for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { consumeEntry(it) }
            }
            if (out.isNotEmpty()) return out
        }

        // 2. Try top-level JSONObject: {"items":[...]} or {"0":"Pop", ...}
        if (oStart >= 0 && oEnd > oStart) {
            runCatching {
                val obj = JSONObject(cleaned.substring(oStart, oEnd + 1))
                val arr = obj.optJSONArray("items") ?: obj.optJSONArray("results") ?: obj.optJSONArray("artists")
                if (arr != null) {
                    for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { consumeEntry(it) }
                } else {
                    val it = obj.keys()
                    while (it.hasNext()) {
                        val rawKey = it.next()
                        val rawG = obj.optString(rawKey).trim()
                        if (rawG.isEmpty() || rawG.equals("Unknown", true)) continue
                        val g = normalizeGenre(rawG, strict = true)
                        if (g.isEmpty()) continue
                        val idx = rawKey.trim().removePrefix("[").removeSuffix("]").toIntOrNull()
                        if (idx != null && idx in batchKeys.indices) {
                            out[batchKeys[idx]] = g
                        } else {
                            nameToKey[rawKey.trim().lowercase(Locale.ROOT)]?.let { out[it] = g }
                        }
                    }
                }
            }
            if (out.isNotEmpty()) return out
        }

        // 3. Recovery scanner for truncated/noisy JSON: extract every completed {...} object
        var inStr = false; var esc = false; var depth = 0; var start = -1
        for (p in cleaned.indices) {
            val ch = cleaned[p]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> { if (depth == 0) start = p; depth++ }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && start >= 0) {
                            runCatching { JSONObject(cleaned.substring(start, p + 1)) }.getOrNull()?.let { consumeEntry(it) }
                            start = -1
                        }
                    }
                }
            }
        }
        return out
    }

    private suspend fun verifyAgainstWeb(artist: String, tracks: List<Track>): String {
        val mbG = fetchMusicBrainzArtistGenre(artist).orEmpty()
        if (mbG.isNotEmpty() && mbG != "Phonk" && mbG !in COARSE_GENRES) return mbG
        if (mbG == "Phonk") return "Phonk"

        val itG = fetchItunesGenre(artist, tracks).orEmpty()
        if (itG in NON_PHONK_WEB_OVERRIDES) return itG

        val dzG = fetchDeezerArtistGenre(artist).orEmpty()
        if (dzG in NON_PHONK_WEB_OVERRIDES) return dzG
        return ""
    }

    private suspend fun resolveArtistWeb(artist: String, tracks: List<Track>): String {
        val mbG = fetchMusicBrainzArtistGenre(artist).orEmpty()
        if (mbG.isNotEmpty() && mbG !in COARSE_GENRES) return mbG

        val itunesG = fetchItunesGenre(artist, tracks).orEmpty()
        if (itunesG.isNotEmpty() && itunesG !in COARSE_GENRES) return itunesG

        val deezerG = fetchDeezerArtistGenre(artist).orEmpty()
        if (deezerG.isNotEmpty() && deezerG !in COARSE_GENRES) return deezerG

        val coarse = mbG.ifEmpty { itunesG }.ifEmpty { deezerG }.ifEmpty {
            tracks.asSequence().map { normalizeGenre(it.genre, strict = true) }.firstOrNull { it.isNotEmpty() }.orEmpty()
        }
        return refineCoarseArtistWithAudio(coarse, tracks)
    }

    private fun refineCoarseArtistWithAudio(coarse: String, tracks: List<Track>): String {
        if (tracks.isEmpty() || coarse != "Electronic") return coarse
        val bpms = tracks.mapNotNull { it.bpm.takeIf { b -> b > 45f } }.sorted()
        val medBpm = if (bpms.isNotEmpty()) bpms[bpms.size / 2] else 0f
        val avgEnergy = tracks.map { it.energy }.average().toFloat()
        val avgBass = tracks.map { maxOf(it.introBass, it.outroBass) }.average().toFloat()
        val dnbShare = if (bpms.isNotEmpty()) bpms.count { it in 168f..182f }.toFloat() / bpms.size else 0f

        if (medBpm in 170f..180f && dnbShare >= 0.60f && avgEnergy >= 0.64f && avgBass >= 0.52f) return "Drum & Bass"
        if (medBpm in 138f..154f && avgEnergy >= 0.68f && avgBass >= 0.54f) return "Dubstep / Bass"
        if (medBpm in 120f..132f && avgEnergy >= 0.58f && avgBass >= 0.56f) return "House"
        if (medBpm in 68f..96f && avgEnergy <= 0.44f) return "Lo-Fi / Chill"
        return coarse
    }

    private suspend fun fetchMusicBrainzArtistGenre(artist: String): String? {
        mbMutex.withLock {
            val wait = 1050L - (System.currentTimeMillis() - lastMbReqMs)
            if (wait > 0L) delay(wait)
            lastMbReqMs = System.currentTimeMillis()
        }
        return runCatching {
            val q = enc("artist:\"" + artist + "\"")
            val url = HTTPS + "musicbrainz." + "org/ws/2/artist/?query=" + q + "&fmt=json&limit=3"
            val body = httpGet(url) ?: return@runCatching null
            val arr = JSONObject(body).optJSONArray("artists") ?: return@runCatching null
            val want = norm(artist)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val score = o.optInt("score", 0)
                val got = norm(o.optString("name"))
                if (score < 88 && got != want) continue
                val tags = o.optJSONArray("tags") ?: continue
                var bestSpecific = ""
                var bestSpecificCnt = -1
                var bestAny = ""
                var bestAnyCnt = -1
                for (j in 0 until tags.length()) {
                    val to = tags.optJSONObject(j) ?: continue
                    val cnt = to.optInt("count", 0)
                    val g = normalizeGenre(to.optString("name"), strict = true)
                    if (g.isEmpty()) continue
                    if (g !in COARSE_GENRES && cnt > bestSpecificCnt) {
                        bestSpecific = g; bestSpecificCnt = cnt
                    }
                    if (cnt > bestAnyCnt) {
                        bestAny = g; bestAnyCnt = cnt
                    }
                }
                if (bestSpecific.isNotEmpty()) return@runCatching bestSpecific
                if (bestAny.isNotEmpty()) return@runCatching bestAny
            }
            null
        }.getOrNull()
    }

    private suspend fun fetchItunesGenre(artist: String, tracks: List<Track>): String? {
        val want = norm(artist)
        val itHost = "itunes." + "apple.com"
        suspend fun itunesGet(url: String): String? {
            itunesMutex.withLock {
                val wait = 450L - (System.currentTimeMillis() - lastItunesReqMs)
                if (wait > 0L) delay(wait)
                lastItunesReqMs = System.currentTimeMillis()
            }
            return httpGet(url)
        }
        runCatching {
            val url = HTTPS + itHost + "/search?term=" + enc(artist) + "&entity=musicArtist&country=US&limit=4"
            val body = itunesGet(url) ?: return@runCatching null
            val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching null
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val got = norm(o.optString("artistName"))
                if (got == want || (want.length >= 4 && (got.startsWith(want) || want.startsWith(got)))) {
                    val g = normalizeGenre(o.optString("primaryGenreName"), strict = true)
                    if (g.isNotEmpty()) return g
                }
            }
        }
        val sampleTitle = tracks.firstOrNull { it.title.isNotBlank() }?.title?.trim().orEmpty()
        if (sampleTitle.isNotEmpty()) {
            runCatching {
                val url = HTTPS + itHost + "/search?term=" + enc(artist + " " + sampleTitle) + "&media=music&entity=song&country=US&limit=4"
                val body = itunesGet(url) ?: return@runCatching null
                val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching null
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val got = norm(o.optString("artistName"))
                    if (got == want || got.contains(want) || (want.length >= 4 && want.contains(got))) {
                        val g = normalizeGenre(o.optString("primaryGenreName"), strict = true)
                        if (g.isNotEmpty()) return g
                    }
                }
            }
        }
        return null
    }

    private fun fetchDeezerArtistGenre(artist: String): String? = runCatching {
        val dzHost = "api." + "deezer.com"
        val sUrl = HTTPS + dzHost + "/search/artist?q=" + enc(artist) + "&limit=3"
        val sBody = httpGet(sUrl) ?: return@runCatching null
        val arr = JSONObject(sBody).optJSONArray("data") ?: return@runCatching null
        val want = norm(artist)
        var artId = 0L
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (norm(o.optString("name")) == want) { artId = o.optLong("id", 0L); break }
        }
        if (artId <= 0L) return@runCatching null
        val albBody = httpGet(HTTPS + dzHost + "/artist/" + artId + "/albums?limit=3") ?: return@runCatching null
        val albs = JSONObject(albBody).optJSONArray("data") ?: return@runCatching null
        for (i in 0 until albs.length()) {
            val albId = albs.optJSONObject(i)?.optLong("id", 0L) ?: continue
            val dBody = httpGet(HTTPS + dzHost + "/album/" + albId) ?: continue
            val gArr = JSONObject(dBody).optJSONObject("genres")?.optJSONArray("data") ?: continue
            for (j in 0 until gArr.length()) {
                val g = normalizeGenre(gArr.optJSONObject(j)?.optString("name"), strict = true)
                if (g.isNotEmpty()) return@runCatching g
            }
        }
        null
    }.getOrNull()

    private fun httpGet(url: String): String? = runCatching {
        val ua = "Resona/5.8 (" + HTTPS + "github." + "com/FixPlot/Resona)"
        val req = Request.Builder().url(url).header("User-Agent", ua).build()
        webClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }
    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    fun reloadFromDisk(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        _artistGenres.value = loadCache(app)
    }

    private fun loadCache(ctx: Context): Map<String, String> = runCatching {
        val f = File(ctx.filesDir, CACHE_FILE)
        if (!f.exists() || f.length() < 4L) return emptyMap()
        val o = JSONObject(f.readText())
        val map = HashMap<String, String>(o.length())
        val it = o.keys()
        while (it.hasNext()) { val k = it.next(); val v = normalizeGenre(o.optString(k), strict = true); if (v.isNotEmpty()) map[k] = v }
        map
    }.getOrDefault(emptyMap())

    private val GENRE_FAMILY: Map<String, String> = mapOf(
        "Phonk" to "PHONK",
        "Drum & Bass" to "EDM_BASS",
        "Color Bass / Melodic" to "EDM_BASS",
        "Dubstep / Bass" to "EDM_BASS",
        "Hyperpop / Digicore" to "EDM_BASS",
        "Synthwave / Retrowave" to "EDM_BASS",
        "House" to "EDM_CLUB",
        "Techno / Hard" to "EDM_CLUB",
        "Trance" to "EDM_CLUB",
        "Electronic" to "EDM_CLUB",
        "Lo-Fi / Chill" to "CHILL",
        "Ambient" to "CHILL",
        "Instrumental" to "CHILL",
        "Jazz / Blues" to "CHILL",
        "Soundtrack / OST" to "CHILL",
        "Metal" to "HEAVY",
        "Rock" to "GUITAR",
        "Alternative" to "GUITAR",
        "Indie" to "GUITAR",
        "Post-Punk" to "GUITAR",
        "Punk / Emo" to "GUITAR",
        "Folk / Acoustic" to "GUITAR",
        "Hip-Hop / Rap" to "URBAN",
        "R&B / Funk" to "URBAN",
        "Pop" to "URBAN",
        "Brazilian" to "URBAN",
        "Latin" to "URBAN",
        "Reggae" to "URBAN",
        "World" to "CHILL",
        "Spoken / Comedy" to "SPOKEN"
    )

    private val PAIR_AFFINITY: Map<Pair<String, String>, Float> = buildMap {
        fun link(a: String, b: String, w: Float) {
            put(a to b, w)
            put(b to a, w)
        }
        link("Color Bass / Melodic", "Dubstep / Bass", 0.72f)
        link("Color Bass / Melodic", "Electronic", 0.58f)
        link("Color Bass / Melodic", "Drum & Bass", 0.44f)
        link("Color Bass / Melodic", "Hyperpop / Digicore", 0.36f)
        link("Dubstep / Bass", "Electronic", 0.50f)
        link("Dubstep / Bass", "Drum & Bass", 0.42f)
        link("Dubstep / Bass", "Techno / Hard", 0.30f)
        link("Drum & Bass", "Electronic", 0.42f)
        link("Drum & Bass", "Techno / Hard", 0.25f)
        link("House", "Electronic", 0.62f)
        link("House", "Trance", 0.55f)
        link("House", "Techno / Hard", 0.46f)
        link("House", "Pop", 0.25f)
        link("Techno / Hard", "Trance", 0.50f)
        link("Techno / Hard", "Electronic", 0.46f)
        link("Trance", "Electronic", 0.55f)
        link("Synthwave / Retrowave", "Electronic", 0.52f)
        link("Synthwave / Retrowave", "Post-Punk", 0.42f)
        link("Synthwave / Retrowave", "Lo-Fi / Chill", 0.32f)
        link("Synthwave / Retrowave", "Pop", 0.26f)
        link("Hyperpop / Digicore", "Electronic", 0.42f)
        link("Hyperpop / Digicore", "Pop", 0.34f)
        link("Hyperpop / Digicore", "Hip-Hop / Rap", 0.22f)
        link("Phonk", "Brazilian", 0.52f)
        link("Phonk", "Hip-Hop / Rap", 0.34f)
        link("Phonk", "Techno / Hard", 0.20f)
        link("Phonk", "Dubstep / Bass", 0.12f)
        link("Lo-Fi / Chill", "Ambient", 0.66f)
        link("Lo-Fi / Chill", "Instrumental", 0.48f)
        link("Lo-Fi / Chill", "Jazz / Blues", 0.42f)
        link("Lo-Fi / Chill", "Indie", 0.24f)
        link("Ambient", "Instrumental", 0.65f)
        link("Ambient", "Soundtrack / OST", 0.56f)
        link("Soundtrack / OST", "Instrumental", 0.56f)
        link("Soundtrack / OST", "Electronic", 0.22f)
        link("Soundtrack / OST", "Pop", 0.18f)
        link("Indie", "Alternative", 0.72f)
        link("Indie", "Post-Punk", 0.62f)
        link("Indie", "Rock", 0.50f)
        link("Indie", "Pop", 0.38f)
        link("Indie", "Folk / Acoustic", 0.42f)
        link("Alternative", "Rock", 0.72f)
        link("Alternative", "Post-Punk", 0.60f)
        link("Alternative", "Punk / Emo", 0.60f)
        link("Alternative", "Metal", 0.34f)
        link("Alternative", "Pop", 0.34f)
        link("Post-Punk", "Rock", 0.52f)
        link("Post-Punk", "Punk / Emo", 0.45f)
        link("Punk / Emo", "Rock", 0.66f)
        link("Punk / Emo", "Metal", 0.46f)
        link("Rock", "Metal", 0.56f)
        link("Rock", "Folk / Acoustic", 0.26f)
        link("Pop", "R&B / Funk", 0.54f)
        link("Pop", "Hip-Hop / Rap", 0.30f)
        link("Pop", "Electronic", 0.30f)
        link("Hip-Hop / Rap", "R&B / Funk", 0.52f)
        link("Hip-Hop / Rap", "Latin", 0.25f)
        link("R&B / Funk", "Jazz / Blues", 0.45f)
        link("Latin", "Brazilian", 0.60f)
        link("Latin", "Reggae", 0.45f)
        link("Folk / Acoustic", "Instrumental", 0.35f)
        link("Folk / Acoustic", "World", 0.40f)
    }

    fun genreCompatibility(raw1: String, raw2: String): Float {
        if (raw1.isEmpty() || raw2.isEmpty()) return 0f
        if (raw1 == raw2) return 1f
        val g1 = normalizeGenre(raw1)
        val g2 = normalizeGenre(raw2)
        if (g1.isEmpty() || g2.isEmpty()) return 0f
        if (g1 == g2) return 1f
        PAIR_AFFINITY[g1 to g2]?.let { return it }
        val f1 = GENRE_FAMILY[g1] ?: return -0.35f
        val f2 = GENRE_FAMILY[g2] ?: return -0.35f
        if (f1 == f2) {
            return when (f1) {
                "EDM_BASS", "EDM_CLUB" -> 0.16f
                "CHILL" -> 0.18f
                "GUITAR", "URBAN" -> 0.10f
                else -> 0.10f
            }
        }
        val pair = if (f1 < f2) (f1 to f2) else (f2 to f1)
        return when (pair) {
            "EDM_BASS" to "EDM_CLUB" -> 0.08f
            "CHILL" to "PHONK", "GUITAR" to "PHONK", "HEAVY" to "PHONK", "EDM_BASS" to "PHONK" -> -0.85f
            "CHILL" to "HEAVY", "HEAVY" to "URBAN", "EDM_CLUB" to "HEAVY" -> -0.82f
            "CHILL" to "EDM_BASS", "EDM_BASS" to "GUITAR", "EDM_CLUB" to "GUITAR" -> -0.72f
            else -> -0.58f
        }
    }

    private val cacheFileLock = Any()

    private fun saveCache(ctx: Context, map: Map<String, String>) {
        synchronized(cacheFileLock) {
            runCatching {
                val o = JSONObject()
                map.forEach { (k, v) -> o.put(k, v) }
                val f = File(ctx.filesDir, CACHE_FILE)
                val tmp = File(ctx.filesDir, CACHE_FILE + ".tmp")
                tmp.writeText(o.toString())
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }
}
