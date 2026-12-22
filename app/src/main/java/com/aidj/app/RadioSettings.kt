package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

enum class RadioMode { OFF, MIX, ONLY }

@Immutable
data class RadioConfig(
    val mode: RadioMode = RadioMode.OFF,
    val mixEveryN: Int = 2,
    val likeToSpotify: Boolean = true,
    val serverUrl: String = "",
    val serverKey: String = "",
    val cacheLimitMb: Int = 150
)

@Immutable
data class ServedRadioEntry(
    val key: String,
    val artistLow: String,
    val artist: String,
    val title: String,
    val tsMs: Long
)

@Immutable
data class RadioFeedbackEntry(
    val artist: String,
    val title: String,
    val liked: Boolean,
    val tsMs: Long
)

@Immutable
data class PendingRadioLike(
    val id: String,
    val artist: String,
    val title: String,
    val album: String,
    val durationMs: Long,
    val addToSpotify: Boolean,
    val createdAtMs: Long
)

@Immutable
data class RadioUiState(
    val isFetching: Boolean = false,
    val statusNote: String = "",
    val lastError: String? = null,
    val likedKeys: Set<String> = emptySet(),
    val dislikedCount: Int = 0,
    val pendingLikesCount: Int = 0,
    val cacheUsedMb: Int = 0,
    val cacheFileCount: Int = 0,
    val lastLikedTitle: String = ""
)

object RadioStore {
    private val _config = MutableStateFlow(RadioConfig())
    val config = _config.asStateFlow()

    private val _disliked = MutableStateFlow<Set<String>>(emptySet())
    private val _liked = MutableStateFlow<Set<String>>(emptySet())
    val likedKeys = _liked.asStateFlow()
    private val _pendingLikes = MutableStateFlow<List<PendingRadioLike>>(emptyList())
    val pendingLikes = _pendingLikes.asStateFlow()
    private val _served = MutableStateFlow<List<ServedRadioEntry>>(emptyList())
    private val _feedback = MutableStateFlow<List<RadioFeedbackEntry>>(emptyList())

    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private val ioLock = Any()
    private val fileLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadedDeferred = CompletableDeferred<Unit>()
    private var dislikesSeq = 0L
    private var dislikesSavedSeq = 0L
    private var likesSeq = 0L
    private var likesSavedSeq = 0L
    private var pendingSeq = 0L
    private var pendingSavedSeq = 0L
    private var servedSeq = 0L
    private var servedSavedSeq = 0L
    private var feedbackSeq = 0L
    private var feedbackSavedSeq = 0L
    private var dislikesReplaced = false
    private var likesReplaced = false

    suspend fun awaitLoaded() {
        loadedDeferred.await()
    }

    fun normKey(artist: String, title: String): String {
        val raw = (artist.trim() + " " + title.trim()).lowercase(Locale.ROOT)
        return buildString(raw.length) {
            for (c in raw) if (c.isLetterOrDigit()) append(c)
        }
    }

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_radio", Context.MODE_PRIVATE)
        prefs = p
        _config.value = RadioConfig(
            mode = runCatching { RadioMode.valueOf(p.getString("mode", "OFF")!!) }.getOrDefault(RadioMode.OFF),
            mixEveryN = p.getInt("mixEveryN", 2).coerceIn(1, 5),
            likeToSpotify = p.getBoolean("likeToSpotify", true),
            serverUrl = p.getString("serverUrl", "") ?: "",
            serverKey = p.getString("serverKey", "") ?: "",
            cacheLimitMb = p.getInt("cacheLimitMb", 150).coerceIn(60, 500)
        )
        ioScope.launch {
            val dis = loadStringSet(app, "radio_dislikes.json")
            val lik = loadStringSet(app, "radio_likes.json")
            val pend = loadPendingLikesFile(app)
            val srv = loadServedFile(app)
            val fb = loadFeedbackFile(app)
            synchronized(ioLock) {
                if (!dislikesReplaced && dis.isNotEmpty()) _disliked.value = dis + _disliked.value
                if (!likesReplaced && lik.isNotEmpty()) _liked.value = lik + _liked.value
                if (pend.isNotEmpty()) {
                    val curIds = _pendingLikes.value.mapTo(HashSet()) { it.id }
                    _pendingLikes.value = (pend.filterNot { it.id in curIds } + _pendingLikes.value).takeLast(300)
                }
                if (srv.isNotEmpty()) {
                    val curKeys = _served.value.mapTo(HashSet()) { it.key }
                    _served.value = (srv.filterNot { it.key in curKeys } + _served.value).takeLast(500)
                }
                if (fb.isNotEmpty()) {
                    val curFb = _feedback.value
                    _feedback.value = (fb + curFb).distinctBy { "${it.liked}::${normKey(it.artist, it.title)}" }.takeLast(120)
                }
            }
            loadedDeferred.complete(Unit)
        }
    }

    fun update(block: (RadioConfig) -> RadioConfig) {
        val prev = _config.value
        val next = block(prev)
        _config.value = next
        prefs?.edit()
            ?.putString("mode", next.mode.name)
            ?.putInt("mixEveryN", next.mixEveryN.coerceIn(1, 5))
            ?.putBoolean("likeToSpotify", next.likeToSpotify)
            ?.putString("serverUrl", next.serverUrl.trim())
            ?.putString("serverKey", next.serverKey.trim())
            ?.putInt("cacheLimitMb", next.cacheLimitMb.coerceIn(60, 500))
            ?.apply()
        if (prev.mode != next.mode) DjEngine.onRadioModeChanged(next.mode)
    }

    fun isDisliked(artist: String, title: String): Boolean = normKey(artist, title) in _disliked.value
    fun dislikedCount(): Int = _disliked.value.size

    fun addDisliked(artist: String, title: String) {
        val k = normKey(artist, title)
        if (k.isEmpty()) return
        synchronized(ioLock) {
            _disliked.value = _disliked.value + k
            dislikesSeq++
            _feedback.value = (_feedback.value.filterNot { normKey(it.artist, it.title) == k } +
                RadioFeedbackEntry(artist.trim(), title.trim(), liked = false, tsMs = System.currentTimeMillis())).takeLast(120)
            feedbackSeq++
        }
        appCtx?.let {
            scheduleFlushStringSet(it, isDislikes = true)
            scheduleFlushFeedback(it)
        }
    }

    fun clearDislikes() {
        synchronized(ioLock) {
            dislikesReplaced = true
            _disliked.value = emptySet()
            dislikesSeq++
        }
        appCtx?.let { scheduleFlushStringSet(it, isDislikes = true) }
    }

    fun exportListsJson(): JSONObject = JSONObject()
        .put("liked", JSONArray().apply { _liked.value.forEach { put(it) } })
        .put("disliked", JSONArray().apply { _disliked.value.forEach { put(it) } })

    fun importListsJson(o: JSONObject, replace: Boolean) {
        val inLiked = LinkedHashSet<String>()
        o.optJSONArray("liked")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { inLiked.add(it) } }
        val inDis = LinkedHashSet<String>()
        o.optJSONArray("disliked")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { inDis.add(it) } }
        synchronized(ioLock) {
            if (replace) {
                likesReplaced = true
                dislikesReplaced = true
            }
            _liked.value = if (replace) inLiked else (_liked.value + inLiked)
            _disliked.value = if (replace) inDis else (_disliked.value + inDis)
            likesSeq++
            dislikesSeq++
        }
        appCtx?.let {
            scheduleFlushStringSet(it, isDislikes = false)
            scheduleFlushStringSet(it, isDislikes = true)
        }
    }

    fun markLiked(artist: String, title: String) {
        val k = normKey(artist, title)
        if (k.isEmpty()) return
        synchronized(ioLock) {
            _liked.value = _liked.value + k
            likesSeq++
            _feedback.value = (_feedback.value.filterNot { normKey(it.artist, it.title) == k } +
                RadioFeedbackEntry(artist.trim(), title.trim(), liked = true, tsMs = System.currentTimeMillis())).takeLast(120)
            feedbackSeq++
        }
        appCtx?.let {
            scheduleFlushStringSet(it, isDislikes = false)
            scheduleFlushFeedback(it)
        }
    }

    fun markServed(artist: String, title: String) {
        val k = normKey(artist, title)
        if (k.isEmpty()) return
        val artLow = splitTrackArtists(artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val now = System.currentTimeMillis()
        val cutoff = now - 30L * 86_400_000L
        synchronized(ioLock) {
            val cleaned = _served.value.filter { it.tsMs >= cutoff && it.key != k }
            _served.value = (cleaned + ServedRadioEntry(k, artLow, artist.trim(), title.trim(), now)).takeLast(500)
            servedSeq++
        }
        appCtx?.let { scheduleFlushServed(it) }
    }

    fun recentlyServedKeys(withinDays: Int = 21): Set<String> {
        val cutoff = System.currentTimeMillis() - withinDays.toLong() * 86_400_000L
        return _served.value.filter { it.tsMs >= cutoff }.mapTo(HashSet()) { it.key }
    }

    fun recentlyServedArtists(withinHours: Int = 18): Set<String> {
        val cutoff = System.currentTimeMillis() - withinHours.toLong() * 3_600_000L
        return _served.value.filter { it.tsMs >= cutoff && it.artistLow.isNotBlank() }.mapTo(HashSet()) { it.artistLow }
    }

    fun recentLikedFeedback(limit: Int = 10): List<RadioFeedbackEntry> =
        _feedback.value.filter { it.liked }.takeLast(limit).reversed()

    fun recentDislikedFeedback(limit: Int = 10): List<RadioFeedbackEntry> =
        _feedback.value.filter { !it.liked }.takeLast(limit).reversed()

    fun heavilyDislikedArtists(): Set<String> {
        val counts = HashMap<String, Int>()
        for (fb in _feedback.value) {
            if (fb.liked) continue
            val a = splitTrackArtists(fb.artist).firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (a.isNotEmpty() && a != "unknown") counts[a] = (counts[a] ?: 0) + 1
        }
        return counts.filterValues { it >= 2 }.keys
    }

    fun enqueueLike(item: PendingRadioLike) {
        synchronized(ioLock) {
            val cur = (_pendingLikes.value.filterNot { it.id == item.id } + item).takeLast(300)
            _pendingLikes.value = cur
            pendingSeq++
        }
        appCtx?.let { scheduleFlushPendingLikes(it) }
    }

    fun removePendingLike(id: String) {
        synchronized(ioLock) {
            val next = _pendingLikes.value.filterNot { it.id == id }
            _pendingLikes.value = next
            pendingSeq++
        }
        appCtx?.let { scheduleFlushPendingLikes(it) }
    }

    private fun loadStringSet(ctx: Context, fileName: String): Set<String> = runCatching {
        val f = File(ctx.filesDir, fileName)
        if (!f.exists()) return emptySet()
        val arr = JSONArray(f.readText())
        LinkedHashSet<String>(arr.length()).apply {
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }.getOrDefault(emptySet())

    private fun scheduleFlushStringSet(ctx: Context, isDislikes: Boolean) {
        val app = ctx.applicationContext
        val fileName = if (isDislikes) "radio_dislikes.json" else "radio_likes.json"
        ioScope.launch {
            loadedDeferred.await()
            synchronized(fileLock) {
                val (seq, snap) = synchronized(ioLock) {
                    if (isDislikes) {
                        if (dislikesSeq <= dislikesSavedSeq) return@launch
                        dislikesSeq to _disliked.value.toList()
                    } else {
                        if (likesSeq <= likesSavedSeq) return@launch
                        likesSeq to _liked.value.toList()
                    }
                }
                val ok = runCatching {
                    val arr = JSONArray()
                    snap.forEach { arr.put(it) }
                    val f = File(app.filesDir, fileName)
                    val tmp = File(app.filesDir, "$fileName.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }.isSuccess
                if (ok) {
                    synchronized(ioLock) {
                        if (isDislikes && seq > dislikesSavedSeq) dislikesSavedSeq = seq
                        if (!isDislikes && seq > likesSavedSeq) likesSavedSeq = seq
                    }
                }
            }
        }
    }

    private fun loadServedFile(ctx: Context): List<ServedRadioEntry> = runCatching {
        val f = File(ctx.filesDir, "radio_served.json")
        if (!f.exists()) return emptyList()
        val cutoff = System.currentTimeMillis() - 30L * 86_400_000L
        val arr = JSONArray(f.readText())
        val out = ArrayList<ServedRadioEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ts = o.optLong("ts", 0L)
            val k = o.optString("k", "")
            if (ts >= cutoff && k.isNotBlank()) {
                out.add(ServedRadioEntry(k, o.optString("al", ""), o.optString("a", ""), o.optString("t", ""), ts))
            }
        }
        out.takeLast(500)
    }.getOrDefault(emptyList())

    private fun scheduleFlushServed(ctx: Context) {
        val app = ctx.applicationContext
        ioScope.launch {
            loadedDeferred.await()
            synchronized(fileLock) {
                val (seq, snap) = synchronized(ioLock) {
                    if (servedSeq <= servedSavedSeq) return@launch
                    servedSeq to _served.value.toList()
                }
                val ok = runCatching {
                    val arr = JSONArray()
                    snap.forEach {
                        arr.put(JSONObject().put("k", it.key).put("al", it.artistLow).put("a", it.artist).put("t", it.title).put("ts", it.tsMs))
                    }
                    val f = File(app.filesDir, "radio_served.json")
                    val tmp = File(app.filesDir, "radio_served.json.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }.isSuccess
                if (ok) synchronized(ioLock) { if (seq > servedSavedSeq) servedSavedSeq = seq }
            }
        }
    }

    private fun loadFeedbackFile(ctx: Context): List<RadioFeedbackEntry> = runCatching {
        val f = File(ctx.filesDir, "radio_feedback.json")
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            RadioFeedbackEntry(o.optString("a"), o.optString("t"), o.optBoolean("l", true), o.optLong("ts", 0L))
        }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }.takeLast(120)
    }.getOrDefault(emptyList())

    private fun scheduleFlushFeedback(ctx: Context) {
        val app = ctx.applicationContext
        ioScope.launch {
            loadedDeferred.await()
            synchronized(fileLock) {
                val (seq, snap) = synchronized(ioLock) {
                    if (feedbackSeq <= feedbackSavedSeq) return@launch
                    feedbackSeq to _feedback.value.toList()
                }
                val ok = runCatching {
                    val arr = JSONArray()
                    snap.forEach {
                        arr.put(JSONObject().put("a", it.artist).put("t", it.title).put("l", it.liked).put("ts", it.tsMs))
                    }
                    val f = File(app.filesDir, "radio_feedback.json")
                    val tmp = File(app.filesDir, "radio_feedback.json.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }.isSuccess
                if (ok) synchronized(ioLock) { if (seq > feedbackSavedSeq) feedbackSavedSeq = seq }
            }
        }
    }

    private fun loadPendingLikesFile(ctx: Context): List<PendingRadioLike> = runCatching {
        val f = File(ctx.filesDir, "radio_pending_likes.json")
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            PendingRadioLike(
                id = o.optString("id"),
                artist = o.optString("artist"),
                title = o.optString("title"),
                album = o.optString("album"),
                durationMs = o.optLong("dur"),
                addToSpotify = o.optBoolean("sp", true),
                createdAtMs = o.optLong("ts")
            )
        }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun scheduleFlushPendingLikes(ctx: Context) {
        val app = ctx.applicationContext
        ioScope.launch {
            loadedDeferred.await()
            synchronized(fileLock) {
                val (seq, snap) = synchronized(ioLock) {
                    if (pendingSeq <= pendingSavedSeq) return@launch
                    pendingSeq to _pendingLikes.value.toList()
                }
                val ok = runCatching {
                    val arr = JSONArray()
                    snap.forEach {
                        arr.put(
                            JSONObject()
                                .put("id", it.id).put("artist", it.artist).put("title", it.title)
                                .put("album", it.album).put("dur", it.durationMs)
                                .put("sp", it.addToSpotify).put("ts", it.createdAtMs)
                        )
                    }
                    val f = File(app.filesDir, "radio_pending_likes.json")
                    val tmp = File(app.filesDir, "radio_pending_likes.json.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }.isSuccess
                if (ok) {
                    synchronized(ioLock) {
                        if (seq > pendingSavedSeq) pendingSavedSeq = seq
                    }
                }
            }
        }
    }
}
