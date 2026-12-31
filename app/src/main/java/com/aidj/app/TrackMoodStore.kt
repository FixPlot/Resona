package com.aidj.app

import android.content.Context
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

@Immutable
data class TrackMood(
    val valence: Float,
    val tags: List<String>,
    val hasLyrics: Boolean = false,
    val isManual: Boolean = false
)

@Immutable
data class MoodScanState(
    val isScanning: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val stage: String = "",
    val lastError: String = ""
)

data class PromptMoodHint(
    val valenceMin: Float? = null,
    val valenceMax: Float? = null,
    val preferredMoods: List<String> = emptyList(),
    val excludedMoods: List<String> = emptyList()
) {
    val isActive: Boolean
        get() = valenceMin != null || valenceMax != null || preferredMoods.isNotEmpty() || excludedMoods.isNotEmpty()
}

private data class AiMoodBatchResult(
    val moods: Map<String, TrackMood> = emptyMap(),
    val error: String? = null
)

object TrackMoodStore {
    private const val CACHE_FILE = "track_moods_v1.json"

    val ALLOWED_MOODS: List<String> = listOf(
        "sad", "heartbreak", "lonely", "melancholic", "bittersweet", "nostalgic",
        "dark", "anxious", "angry", "rebellious", "chaotic",
        "chill", "dreamy", "focus", "romantic",
        "confident", "playful", "uplifting", "happy", "hype", "epic"
    )
    private val ALLOWED_SET = ALLOWED_MOODS.toSet()

    private val MOOD_RU = mapOf(
        "sad" to "Грусть",
        "heartbreak" to "Разбитое сердце",
        "lonely" to "Одиночество",
        "melancholic" to "Меланхолия",
        "bittersweet" to "Светлая грусть",
        "nostalgic" to "Ностальгия",
        "dark" to "Мрак",
        "anxious" to "Тревога",
        "angry" to "Злость",
        "rebellious" to "Бунт",
        "chaotic" to "Хаос / Безумие",
        "chill" to "Чилл",
        "dreamy" to "Мечтательность",
        "focus" to "Фокус",
        "romantic" to "Романтика",
        "confident" to "Уверенность",
        "playful" to "Ирония / Фан",
        "uplifting" to "Воодушевление",
        "happy" to "Радость",
        "hype" to "Драйв / Кач",
        "epic" to "Эпик"
    )

    private val MOOD_EN = mapOf(
        "sad" to "Sad",
        "heartbreak" to "Heartbreak",
        "lonely" to "Lonely",
        "melancholic" to "Melancholic",
        "bittersweet" to "Bittersweet",
        "nostalgic" to "Nostalgic",
        "dark" to "Dark",
        "anxious" to "Anxious",
        "angry" to "Angry",
        "rebellious" to "Rebellious",
        "chaotic" to "Chaotic",
        "chill" to "Chill",
        "dreamy" to "Dreamy",
        "focus" to "Focus",
        "romantic" to "Romantic",
        "confident" to "Confident",
        "playful" to "Playful",
        "uplifting" to "Uplifting",
        "happy" to "Happy",
        "hype" to "Hype",
        "epic" to "Epic"
    )

    fun displayMood(tag: String, isEn: Boolean = AppStrings.current().isEn): String {
        val norm = normalizeMood(tag).ifEmpty { tag.lowercase(Locale.ROOT) }
        return if (isEn) (MOOD_EN[norm] ?: norm.replaceFirstChar { it.uppercase() })
        else (MOOD_RU[norm] ?: norm.replaceFirstChar { it.uppercase() })
    }

    fun valenceLabel(valence: Float, isEn: Boolean = AppStrings.current().isEn): String = when {
        valence < 0.24f -> if (isEn) "Bleak / Tearful" else "Глубокая тоска"
        valence < 0.42f -> if (isEn) "Sad / Melancholic" else "Грустно / Меланхолия"
        valence < 0.58f -> if (isEn) "Neutral / Atmospheric" else "Нейтрально / Атмосферно"
        valence < 0.76f -> if (isEn) "Warm / Uplifting" else "Светло / Воодушевляет"
        else -> if (isEn) "Joyful / Euphoric" else "Радостно / Эйфория"
    }

    private val MOOD_ALIASES = mapOf(
        "depressing" to "sad", "cry" to "sad", "crying" to "sad", "sorrow" to "sad", "tragic" to "sad",
        "emotional" to "melancholic", "poignant" to "bittersweet", "wistful" to "bittersweet",
        "memories" to "nostalgic", "throwback" to "nostalgic",
        "alone" to "lonely", "isolated" to "lonely", "breakup" to "heartbreak", "heartbroken" to "heartbreak",
        "gloomy" to "dark", "moody" to "dark", "brooding" to "dark", "eerie" to "dark", "gothic" to "dark",
        "tense" to "anxious", "nervous" to "anxious", "paranoid" to "anxious", "overwhelmed" to "anxious", "panic" to "anxious", "uneasy" to "anxious", "stress" to "anxious",
        "aggressive" to "angry", "rage" to "angry", "furious" to "angry", "intense" to "angry",
        "defiant" to "rebellious", "protest" to "rebellious", "edgy" to "rebellious", "rebel" to "rebellious",
        "manic" to "chaotic", "crazy" to "chaotic", "unhinged" to "chaotic", "frantic" to "chaotic", "weird" to "chaotic", "wild" to "chaotic", "glitchy" to "chaotic",
        "calm" to "chill", "relaxed" to "chill", "cozy" to "chill", "peaceful" to "chill", "mellow" to "chill",
        "ethereal" to "dreamy", "atmospheric" to "dreamy", "sleepy" to "dreamy", "night" to "dreamy",
        "love" to "romantic", "tender" to "romantic", "warm" to "romantic", "sensual" to "romantic",
        "swagger" to "confident", "flex" to "confident", "bold" to "confident", "badass" to "confident", "cool" to "confident", "cocky" to "confident", "sassy" to "confident", "proud" to "confident",
        "quirky" to "playful", "ironic" to "playful", "sarcastic" to "playful", "silly" to "playful", "cheeky" to "playful", "witty" to "playful", "fun" to "playful", "funny" to "playful", "groovy" to "playful",
        "hopeful" to "uplifting", "inspiring" to "uplifting", "euphoric" to "uplifting", "bright" to "uplifting",
        "joyful" to "happy", "cheerful" to "happy", "upbeat" to "happy",
        "energetic" to "hype", "party" to "hype", "club" to "hype", "driving" to "hype", "workout" to "hype", "banger" to "hype",
        "cinematic" to "epic", "heroic" to "epic", "dramatic" to "epic", "grand" to "epic",
        "instrumental" to "focus", "study" to "focus", "ambient" to "focus", "flow" to "focus"
    )

    private val MOOD_AFFINITY: Map<Pair<String, String>, Float> = buildMap {
        fun link(a: String, b: String, w: Float) { put(a to b, w); put(b to a, w) }
        link("sad", "melancholic", 0.85f)
        link("sad", "heartbreak", 0.85f)
        link("sad", "lonely", 0.82f)
        link("sad", "bittersweet", 0.70f)
        link("sad", "nostalgic", 0.58f)
        link("sad", "dark", 0.42f)
        link("melancholic", "bittersweet", 0.86f)
        link("melancholic", "nostalgic", 0.76f)
        link("melancholic", "lonely", 0.75f)
        link("melancholic", "heartbreak", 0.72f)
        link("melancholic", "anxious", 0.52f)
        link("melancholic", "dreamy", 0.48f)
        link("melancholic", "chill", 0.35f)
        link("bittersweet", "nostalgic", 0.82f)
        link("bittersweet", "lonely", 0.60f)
        link("bittersweet", "romantic", 0.55f)
        link("bittersweet", "dreamy", 0.55f)
        link("bittersweet", "uplifting", 0.35f)
        link("lonely", "heartbreak", 0.72f)
        link("lonely", "nostalgic", 0.60f)
        link("lonely", "anxious", 0.52f)
        link("lonely", "dark", 0.52f)
        link("lonely", "dreamy", 0.44f)
        link("nostalgic", "dreamy", 0.58f)
        link("nostalgic", "romantic", 0.45f)
        link("nostalgic", "chill", 0.45f)
        link("dark", "anxious", 0.72f)
        link("dark", "angry", 0.68f)
        link("dark", "rebellious", 0.62f)
        link("dark", "chaotic", 0.50f)
        link("dark", "epic", 0.45f)
        link("anxious", "chaotic", 0.65f)
        link("anxious", "angry", 0.48f)
        link("anxious", "rebellious", 0.42f)
        link("angry", "rebellious", 0.76f)
        link("angry", "chaotic", 0.62f)
        link("angry", "hype", 0.60f)
        link("angry", "epic", 0.54f)
        link("rebellious", "confident", 0.64f)
        link("rebellious", "hype", 0.60f)
        link("rebellious", "epic", 0.52f)
        link("rebellious", "chaotic", 0.50f)
        link("chaotic", "hype", 0.70f)
        link("chaotic", "playful", 0.52f)
        link("chill", "dreamy", 0.76f)
        link("chill", "focus", 0.72f)
        link("chill", "romantic", 0.52f)
        link("chill", "playful", 0.36f)
        link("dreamy", "romantic", 0.58f)
        link("dreamy", "focus", 0.54f)
        link("romantic", "uplifting", 0.45f)
        link("romantic", "happy", 0.40f)
        link("confident", "hype", 0.74f)
        link("confident", "playful", 0.54f)
        link("confident", "uplifting", 0.55f)
        link("confident", "happy", 0.48f)
        link("confident", "epic", 0.50f)
        link("playful", "happy", 0.76f)
        link("playful", "hype", 0.56f)
        link("playful", "romantic", 0.35f)
        link("uplifting", "happy", 0.78f)
        link("uplifting", "hype", 0.62f)
        link("uplifting", "epic", 0.65f)
        link("happy", "hype", 0.72f)
        link("hype", "epic", 0.58f)
    }

    private val _trackMoods = MutableStateFlow(emptyMap<String, TrackMood>())
    val trackMoods = _trackMoods.asStateFlow()

    private val _scanState = MutableStateFlow(MoodScanState())
    val scanState = _scanState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val aiGate = Semaphore(1)
    private val fileLock = Any()
    private var appCtx: Context? = null
    private var scanJob: Job? = null

    fun init(ctx: Context) {
        if (appCtx != null) return
        val app = ctx.applicationContext
        appCtx = app
        scope.launch {
            val loaded = loadCache(app)
            if (loaded.isNotEmpty() && _trackMoods.value.isEmpty()) {
                _trackMoods.value = loaded
            }
        }
    }

    fun trackKey(t: Track): String {
        val a = splitTrackArtists(t.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val ti = t.title.trim().lowercase(Locale.ROOT)
        return if (a.isNotEmpty() && a != "unknown" && ti.isNotEmpty()) "$a::$ti"
        else t.fileName.trim().lowercase(Locale.ROOT).ifEmpty { "id:${t.id}" }
    }

    fun moodFor(track: Track, cache: Map<String, TrackMood> = _trackMoods.value): TrackMood? =
        cache[trackKey(track)]

    fun indexedCountFor(allTracks: List<Track>, cache: Map<String, TrackMood> = _trackMoods.value): Int {
        if (cache.isEmpty() || allTracks.isEmpty()) return 0
        var c = 0
        for (t in allTracks) if (cache.containsKey(trackKey(t))) c++
        return c
    }

    fun normalizeMood(raw: String?): String {
        val low = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (low.isEmpty()) return ""
        if (low in ALLOWED_SET) return low
        MOOD_ALIASES[low]?.let { return it }
        for (m in ALLOWED_MOODS) if (low.contains(m)) return m
        return ""
    }

    fun moodTagCompatibility(a: String, b: String): Float {
        if (a.isEmpty() || b.isEmpty()) return 0f
        if (a == b) return 1f
        return MOOD_AFFINITY[a to b] ?: 0f
    }

    fun saveManualMood(ctx: Context, track: Track, valence: Float, tags: List<String>) {
        init(ctx)
        val app = ctx.applicationContext
        val v = valence.coerceIn(0f, 1f)
        val clean = tags.map { normalizeMood(it) }.filter { it.isNotEmpty() }.distinct().take(4).ifEmpty {
            listOf(when {
                v <= 0.28f -> "sad"
                v <= 0.44f -> "melancholic"
                v <= 0.62f -> "chill"
                v <= 0.78f -> "uplifting"
                else -> "happy"
            })
        }
        val key = trackKey(track)
        val cur = HashMap(_trackMoods.value)
        val prev = cur[key]
        cur[key] = TrackMood(v, clean, hasLyrics = prev?.hasLyrics ?: false, isManual = true)
        _trackMoods.value = cur
        scope.launch { saveCache(app, cur) }
    }

    fun saveManualMoodForArtist(
        ctx: Context,
        artistName: String,
        allTracks: List<Track>,
        valence: Float,
        tags: List<String>
    ): Int {
        init(ctx)
        val app = ctx.applicationContext
        val targetArt = splitTrackArtists(artistName).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (targetArt.isEmpty() || targetArt == "unknown") return 0
        val v = valence.coerceIn(0f, 1f)
        val clean = tags.map { normalizeMood(it) }.filter { it.isNotEmpty() }.distinct().take(4).ifEmpty {
            listOf(when {
                v <= 0.28f -> "sad"
                v <= 0.44f -> "melancholic"
                v <= 0.62f -> "chill"
                v <= 0.78f -> "uplifting"
                else -> "happy"
            })
        }
        val cur = HashMap(_trackMoods.value)
        var count = 0
        for (tr in allTracks) {
            if (tr.isRadio || tr.isRemoteJam) continue
            val pArt = splitTrackArtists(tr.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (pArt == targetArt) {
                val k = trackKey(tr)
                val prev = cur[k]
                cur[k] = TrackMood(v, clean, hasLyrics = prev?.hasLyrics ?: false, isManual = true)
                count++
            }
        }
        if (count > 0) {
            _trackMoods.value = cur
            scope.launch { saveCache(app, cur) }
        }
        return count
    }

    fun clearTrackMood(ctx: Context, track: Track) {
        init(ctx)
        val app = ctx.applicationContext
        val key = trackKey(track)
        if (!_trackMoods.value.containsKey(key)) return
        val cur = HashMap(_trackMoods.value)
        cur.remove(key)
        _trackMoods.value = cur
        scope.launch { saveCache(app, cur) }
    }

    fun detectPromptMood(prompt: String): PromptMoodHint {
        val low = prompt.lowercase(Locale.ROOT).trim()
        if (low.isEmpty()) return PromptMoodHint()
        val pref = LinkedHashSet<String>()
        val excl = LinkedHashSet<String>()
        var vMin: Float? = null
        var vMax: Float? = null

        fun anyOf(vararg kw: String) = kw.any { low.contains(it) }

        if (anyOf("поплак", "плакат", "слез", "слёз", "груст", "печал", "тоск", "депресс", "больно", "разбит", "расставан", "ныть", "sad", "cry", "depress", "heartbreak", "tear", "sorrow")) {
            vMax = minOf(vMax ?: 1f, 0.36f)
            pref.addAll(listOf("sad", "melancholic", "heartbreak", "lonely"))
            excl.addAll(listOf("happy", "hype", "angry", "playful", "confident"))
        }
        if (anyOf("светлая грусть", "горько-слад", "bittersweet")) {
            vMax = minOf(vMax ?: 1f, 0.54f)
            pref.addAll(listOf("bittersweet", "melancholic", "nostalgic"))
            excl.addAll(listOf("angry", "chaotic"))
        }
        if (anyOf("меланхол", "грустинк", "осен", "дожд", "melanchol", "rainy")) {
            vMax = minOf(vMax ?: 1f, 0.48f)
            pref.addAll(listOf("melancholic", "bittersweet", "nostalgic", "sad"))
            excl.addAll(listOf("happy", "angry", "playful"))
        }
        if (anyOf("ностальг", "воспоминан", "прошл", "nostalg", "memories", "throwback")) {
            pref.addAll(listOf("nostalgic", "bittersweet", "melancholic"))
        }
        if (anyOf("одинок", "один дома", "lonely", "alone")) {
            vMax = minOf(vMax ?: 1f, 0.42f)
            pref.addAll(listOf("lonely", "melancholic", "sad"))
            excl.addAll(listOf("happy", "playful"))
        }
        if (anyOf("тревож", "напряж", "паник", "нервн", "перегруз", "anxious", "anxiety", "tense", "paranoid", "nervous")) {
            vMax = minOf(vMax ?: 1f, 0.44f)
            pref.addAll(listOf("anxious", "dark"))
            excl.addAll(listOf("happy", "chill", "playful"))
        }
        if (anyOf("мрачн", "тёмн", "темн", "жутк", "готич", "dark", "gloomy", "creepy", "goth")) {
            vMax = minOf(vMax ?: 1f, 0.40f)
            pref.addAll(listOf("dark", "anxious", "rebellious"))
            excl.addAll(listOf("happy", "uplifting", "playful"))
        }
        if (anyOf("бунт", "протест", "дерзк", "вызов", "rebel", "defiant", "protest", "edgy")) {
            pref.addAll(listOf("rebellious", "angry", "confident"))
            excl.addAll(listOf("chill", "romantic", "dreamy"))
        }
        if (anyOf("хаос", "безум", "сумасшед", "дичь", "угар", "chaotic", "manic", "crazy", "unhinged", "wild")) {
            pref.addAll(listOf("chaotic", "hype", "rebellious"))
            excl.addAll(listOf("chill", "focus", "romantic"))
        }
        if (anyOf("злой", "злост", "агресс", "разъёб", "разьеб", "мясо", "ярост", "angry", "rage", "aggress")) {
            vMax = minOf(vMax ?: 1f, 0.52f)
            pref.addAll(listOf("angry", "rebellious", "dark", "chaotic"))
            excl.addAll(listOf("happy", "chill", "romantic"))
        }
        if (anyOf("уверен", "флекс", "понт", "крут", "босс", "confident", "swagger", "flex", "badass", "boss")) {
            vMin = maxOf(vMin ?: 0f, 0.48f)
            pref.addAll(listOf("confident", "hype", "rebellious"))
            excl.addAll(listOf("sad", "lonely", "heartbreak"))
        }
        if (anyOf("ирони", "стеб", "стёб", "прикол", "игрив", "странн", "фанов", "playful", "ironic", "quirky", "sarcastic", "funny")) {
            vMin = maxOf(vMin ?: 0f, 0.50f)
            pref.addAll(listOf("playful", "happy", "confident"))
            excl.addAll(listOf("sad", "heartbreak", "lonely"))
        }
        if (anyOf("романт", "любов", "нежн", "свидан", "romantic", "love", "tender")) {
            pref.addAll(listOf("romantic", "dreamy", "bittersweet"))
            excl.addAll(listOf("angry", "chaotic"))
        }
        if (anyOf("весел", "весё", "радост", "позитив", "счаст", "улыб", "happy", "joy", "cheerful", "sunny", "good vibes")) {
            vMin = maxOf(vMin ?: 0f, 0.62f)
            pref.addAll(listOf("happy", "uplifting", "playful"))
            excl.addAll(listOf("sad", "heartbreak", "dark", "lonely", "anxious"))
        }
        if (anyOf("воодуш", "мотивац", "вдохнов", "светл", "uplift", "inspir", "motivat", "euphor")) {
            vMin = maxOf(vMin ?: 0f, 0.56f)
            pref.addAll(listOf("uplifting", "epic", "happy"))
            excl.addAll(listOf("sad", "heartbreak", "anxious"))
        }
        if (anyOf("кач", "тусов", "вечерин", "клуб", "драйв", "рейв", "hype", "party", "banger", "club", "gym", "workout")) {
            vMin = maxOf(vMin ?: 0f, 0.45f)
            pref.addAll(listOf("hype", "confident", "uplifting"))
            excl.addAll(listOf("sad", "lonely"))
        }
        if (anyOf("эпич", "кино", "масштаб", "epic", "cinematic", "heroic")) {
            pref.addAll(listOf("epic", "uplifting"))
        }
        if (anyOf("чилл", "спокой", "уют", "расслаб", "сон", "тих", "chill", "calm", "cozy", "relax", "sleep")) {
            pref.addAll(listOf("chill", "dreamy"))
            excl.addAll(listOf("angry", "hype", "chaotic", "anxious"))
        }
        if (anyOf("ноч", "ночн", "мечта", "космос", "атмосфер", "dreamy", "late night", "midnight", "space")) {
            pref.addAll(listOf("dreamy", "chill", "nostalgic"))
        }
        if (anyOf("фокус", "учеб", "работ", "код", "фон", "focus", "study", "coding", "work")) {
            pref.addAll(listOf("focus", "chill", "dreamy"))
        }

        excl.removeAll(pref)
        if (vMin != null && vMax != null && vMin > vMax) { vMin = null; vMax = null }
        return PromptMoodHint(vMin, vMax, pref.toList(), excl.toList())
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        val prev = _scanState.value
        _scanState.value = MoodScanState(false, prev.done, prev.total, "", prev.lastError)
    }

    fun ensureResolved(ctx: Context, allTracks: List<Track>, force: Boolean = false) {
        init(ctx)
        val app = ctx.applicationContext
        if (scanJob?.isActive == true && !force) return
        scanJob?.cancel()

        val effAi = LibraryAiClient.effectiveConfig()
        if (effAi == null) {
            val en = AppStrings.current().isEn
            val msg = if (en) "Set an AI key first (Library AI or AI DJ)" else "Сначала укажи AI-ключ (для библиотеки или AI DJ)"
            _scanState.value = MoodScanState(false, 0, 0, "", msg)
            AppToast.show(msg, isError = true)
            return
        }

        val snap = allTracks.filterNot { it.isRadio || it.isRemoteJam }
        val jobRef = scope.launch(start = CoroutineStart.LAZY) {
            val selfJob = coroutineContext[Job]
            val curCache = HashMap(_trackMoods.value)
            if (curCache.isEmpty()) curCache.putAll(loadCache(app))

            val byKey = LinkedHashMap<String, Track>()
            for (t in snap) {
                val k = trackKey(t)
                if (k !in byKey) byKey[k] = t
            }
            val todo = byKey.entries.filter { (k, _) ->
                val existing = curCache[k]
                if (existing?.isManual == true) false else (force || existing == null)
            }.map { it.key to it.value }
            if (todo.isEmpty()) {
                if (scanJob === selfJob) _scanState.value = MoodScanState()
                return@launch
            }

            val total = todo.size
            val done = AtomicInteger(0)
            val stageLabel = effAi.provider.shortLabel
            val genreCache = GenreStore.artistGenres.value
            var lastErr = ""
            var consecutiveFails = 0

            _scanState.value = MoodScanState(true, 0, total, "$stageLabel 0/${(total + 14) / 15}", "")
            try {
                val batches = todo.chunked(15)
                for ((bIdx, batch) in batches.withIndex()) {
                    ensureActive()
                    val stage = "$stageLabel ${bIdx + 1}/${batches.size}"
                    _scanState.value = MoodScanState(true, done.get().coerceAtMost(total), total, stage, lastErr)

                    val snippets = HashMap<String, String>(batch.size)
                    for ((k, tr) in batch) {
                        val sn = runCatching { LyricsLoader.extractMoodSnippet(app, tr) }.getOrDefault("")
                        if (sn.isNotEmpty()) snippets[k] = sn
                    }

                    aiGate.withPermit {
                        val res = classifyBatchWithAi(effAi, batch, snippets, genreCache)
                        if (res.error != null) {
                            lastErr = res.error
                            consecutiveFails++
                            _scanState.value = MoodScanState(true, done.get().coerceAtMost(total), total, stage, lastErr)
                        } else {
                            consecutiveFails = 0
                            lastErr = ""
                        }
                        if (res.moods.isNotEmpty()) {
                            synchronized(curCache) { curCache.putAll(res.moods) }
                            val d = done.addAndGet(res.moods.size)
                            val copy = synchronized(curCache) { HashMap(curCache) }
                            _trackMoods.value = copy
                            saveCache(app, copy)
                            _scanState.value = MoodScanState(true, d.coerceAtMost(total), total, stage, lastErr)
                        }
                    }
                    if (consecutiveFails >= 4) break
                    if (bIdx < batches.lastIndex) delay(350L)
                }
            } finally {
                val finalCopy = synchronized(curCache) { HashMap(curCache) }
                _trackMoods.value = finalCopy
                saveCache(app, finalCopy)
                if (scanJob === selfJob) {
                    _scanState.value = MoodScanState(false, done.get().coerceAtMost(total), total, "", lastErr)
                }
            }
        }
        scanJob = jobRef
        jobRef.start()
    }

    private suspend fun classifyBatchWithAi(
        cfg: LibraryAiConfig,
        batch: List<Pair<String, Track>>,
        snippets: Map<String, String>,
        genreCache: Map<String, String>
    ): AiMoodBatchResult {
        val sys = buildString {
            appendLine("You are a sharp emotional music & lyrics mood tagger (like Spotify valence + nuanced mood taxonomy).")
            appendLine("For each numbered track, estimate its TRUE emotional mood using lyrics meaning (if provided), sonic energy, key, genre, and artist knowledge.")
            appendLine("CRITICAL RULES:")
            appendLine("1. Use the FULL 21-tag vocabulary accurately — DO NOT default to generic combos like melancholic+dreamy+nostalgic for every minor-key song!")
            appendLine("2. Pick the most specific emotion:")
            appendLine("   - sad / heartbreak / lonely: genuinely vulnerable, grieving, tearful (even if fast/high-energy).")
            appendLine("   - bittersweet: warm yet aching (not bleak, not purely happy).")
            appendLine("   - anxious: fear, paranoia, losing control, overstimulation, tension.")
            appendLine("   - rebellious / angry: protest, defiance, rage, gritty attitude — NEVER tag defiant/edgy rock as sad or dreamy.")
            appendLine("   - chaotic: manic, unhinged, glitchy, frantic, weird high-energy.")
            appendLine("   - confident: swagger, flex, bold, cool, self-assured.")
            appendLine("   - playful: ironic, sarcastic, quirky, cheeky, fun without being generic happy.")
            appendLine("   - romantic / dreamy / nostalgic / chill / focus / dark / epic / uplifting / happy / hype: only when genuinely fitting.")
            appendLine("3. If lyrics are absent and you do not know the song, NEVER guess sad/heartbreak purely from a dramatic title — use genre, energy, and minor/major key.")
            appendLine("Fields per item:")
            appendLine("- i: integer track index")
            appendLine("- v: valence float 0.00..1.00 (0.05-0.25 bleak/tearful, 0.25-0.42 sad/anxious/dark/angry, 0.42-0.58 bittersweet/neutral/chill/rebellious, 0.58-0.78 confident/playful/warm/uplifting, 0.78-0.98 joyful/euphoric)")
            appendLine("- m: 1 to 3 tags STRICTLY from this exact list: ${ALLOWED_MOODS.joinToString(", ")}")
            appendLine("""Return ONLY raw JSON (no markdown, no explanation): {"items":[{"i":0,"v":0.32,"m":["anxious","dark"]}]}""")
        }

        val user = buildString {
            appendLine("Tag emotional mood & valence for these tracks:")
            batch.forEachIndexed { idx, (k, t) ->
                val g = GenreStore.genreFor(t, genreCache)
                val sn = snippets[k].orEmpty()
                append("[").append(idx).append("] ").append(t.artist).append(" — ").append(t.title)
                if (g.isNotEmpty()) append(" | ").append(g)
                if (t.bpm > 45f) append(" | ").append(t.bpm.toInt()).append("bpm")
                if (t.key.isNotEmpty()) {
                    val modeHint = when (t.key.lastOrNull()?.uppercaseChar()) {
                        'A' -> " minor"
                        'B' -> " major"
                        else -> ""
                    }
                    append(" | ").append(t.key).append(modeHint)
                }
                append(" | e").append((t.energy * 100).roundToInt())
                if (sn.isNotEmpty()) append(" | lyrics: \"").append(sn.replace('"', '\'')).append('"')
                appendLine()
            }
        }

        var lastErr: String? = null
        for (attempt in 0 until 2) {
            val res = LibraryAiClient.complete(
                systemPrompt = sys,
                userPrompt = user,
                expectJson = true,
                temperature = 0.08,
                maxTokens = 4096,
                overrideConfig = cfg,
                timeoutSec = 95
            )
            if (res.isSuccess) {
                val rawText = res.text.orEmpty()
                if (rawText.isNotBlank()) {
                    val parsed = parseAiMoodBatch(rawText, batch, snippets)
                    if (parsed.isNotEmpty()) return AiMoodBatchResult(parsed, null)
                    lastErr = "Bad AI JSON (${rawText.length}ch): " + rawText.replace('\n', ' ').trim().take(70)
                } else {
                    lastErr = "Empty AI response"
                }
                if (attempt == 0) delay(1500L)
                continue
            }
            lastErr = cfg.provider.shortLabel + " (" + res.code + "): " + (res.error ?: "error")
            val errLow = res.error.orEmpty().lowercase(Locale.ROOT)
            val transientHttp = res.code == 429 || res.code == 502 || res.code == 503 || res.code == 504
            val isTimeout = res.code == -1 && ("timeout" in errLow || "timed out" in errLow)
            if ((transientHttp || isTimeout) && "unable to resolve" !in errLow) {
                delay(2200L * (attempt + 1))
            } else {
                break
            }
        }
        return AiMoodBatchResult(emptyMap(), lastErr ?: "Empty AI response")
    }

    private fun parseAiMoodBatch(
        rawText: String,
        batch: List<Pair<String, Track>>,
        snippets: Map<String, String>
    ): Map<String, TrackMood> {
        val cleaned = rawText
            .replace(Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE), "")
            .trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val out = LinkedHashMap<String, TrackMood>(batch.size)

        fun consumeEntry(o: JSONObject) {
            val idx = when {
                o.has("i") -> o.optInt("i", -1)
                o.has("id") -> o.optInt("id", -1)
                o.has("idx") -> o.optInt("idx", -1)
                o.has("index") -> o.optInt("index", -1)
                else -> -1
            }
            if (idx !in batch.indices) return
            val rawV = when {
                o.has("v") -> o.optDouble("v", Double.NaN)
                o.has("valence") -> o.optDouble("valence", Double.NaN)
                else -> Double.NaN
            }
            if (rawV.isNaN()) return
            val v = (if (rawV > 1.0 && rawV <= 100.0) rawV / 100.0 else rawV).toFloat().coerceIn(0f, 1f)
            val arr = o.optJSONArray("m") ?: o.optJSONArray("moods") ?: o.optJSONArray("tags")
            val tags = ArrayList<String>(4)
            if (arr != null) {
                for (j in 0 until arr.length()) {
                    val norm = normalizeMood(arr.optString(j))
                    if (norm.isNotEmpty() && norm !in tags) tags.add(norm)
                    if (tags.size >= 4) break
                }
            } else {
                val str = o.optString("m", o.optString("mood", ""))
                str.split(',', ';', '/').forEach { part ->
                    val norm = normalizeMood(part)
                    if (norm.isNotEmpty() && norm !in tags && tags.size < 4) tags.add(norm)
                }
            }
            if (tags.isEmpty()) {
                tags.add(when {
                    v <= 0.28f -> "sad"
                    v <= 0.44f -> "melancholic"
                    v <= 0.62f -> "chill"
                    v <= 0.78f -> "uplifting"
                    else -> "happy"
                })
            }
            val key = batch[idx].first
            out[key] = TrackMood(v, tags, hasLyrics = !snippets[key].isNullOrEmpty())
        }

        val aStart = cleaned.indexOf('['); val aEnd = cleaned.lastIndexOf(']')
        val oStart = cleaned.indexOf('{'); val oEnd = cleaned.lastIndexOf('}')

        if (aStart >= 0 && aEnd > aStart && (oStart < 0 || aStart < oStart)) {
            runCatching {
                val arr = JSONArray(cleaned.substring(aStart, aEnd + 1))
                for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { consumeEntry(it) }
            }
            if (out.isNotEmpty()) return out
        }
        if (oStart >= 0 && oEnd > oStart) {
            runCatching {
                val obj = JSONObject(cleaned.substring(oStart, oEnd + 1))
                val arr = obj.optJSONArray("items") ?: obj.optJSONArray("results") ?: obj.optJSONArray("tracks")
                if (arr != null) {
                    for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { consumeEntry(it) }
                }
            }
            if (out.isNotEmpty()) return out
        }

        // Recovery scanner for truncated JSON: extracts every completed flat {...} item even when outer {"items":[ is unclosed
        var inStr = false; var esc = false; var start = -1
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
                '{' -> start = p
                '}' -> if (start >= 0) {
                    runCatching { JSONObject(cleaned.substring(start, p + 1)) }.getOrNull()?.let { consumeEntry(it) }
                    start = -1
                }
            }
        }
        return out
    }

    fun reloadFromDisk(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        _trackMoods.value = loadCache(app)
    }

    private fun loadCache(ctx: Context): Map<String, TrackMood> = runCatching {
        val f = File(ctx.filesDir, CACHE_FILE)
        if (!f.exists() || f.length() < 4L) return emptyMap()
        val root = JSONObject(f.readText(Charsets.UTF_8))
        val map = HashMap<String, TrackMood>(root.length())
        val it = root.keys()
        while (it.hasNext()) {
            val k = it.next()
            val o = root.optJSONObject(k) ?: continue
            val v = o.optDouble("v", 0.5).toFloat().coerceIn(0f, 1f)
            val mArr = o.optJSONArray("m")
            val tags = ArrayList<String>(4)
            if (mArr != null) {
                for (i in 0 until mArr.length()) {
                    val norm = normalizeMood(mArr.optString(i))
                    if (norm.isNotEmpty() && norm !in tags) tags.add(norm)
                }
            }
            if (tags.isNotEmpty()) {
                map[k] = TrackMood(v, tags, o.optBoolean("l", false), o.optBoolean("u", false))
            }
        }
        map
    }.getOrDefault(emptyMap())

    private fun saveCache(ctx: Context, map: Map<String, TrackMood>) {
        synchronized(fileLock) {
            runCatching {
                val root = JSONObject()
                map.forEach { (k, m) ->
                    val arr = JSONArray().apply { m.tags.forEach { put(it) } }
                    val jo = JSONObject()
                        .put("v", (m.valence * 100f).roundToInt() / 100.0)
                        .put("m", arr)
                    if (m.hasLyrics) jo.put("l", true)
                    if (m.isManual) jo.put("u", true)
                    root.put(k, jo)
                }
                val f = File(ctx.filesDir, CACHE_FILE)
                val tmp = File(ctx.filesDir, "$CACHE_FILE.tmp")
                tmp.writeText(root.toString(), Charsets.UTF_8)
                if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            }
        }
    }
}
