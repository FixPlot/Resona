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

    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private val ioLock = Any()
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loadedDeferred = CompletableDeferred<Unit>()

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
            synchronized(ioLock) {
                if (dis.isNotEmpty()) _disliked.value = dis + _disliked.value
                if (lik.isNotEmpty()) _liked.value = lik + _liked.value
                if (pend.isNotEmpty()) {
                    val curIds = _pendingLikes.value.mapTo(HashSet()) { it.id }
                    _pendingLikes.value = (pend.filterNot { it.id in curIds } + _pendingLikes.value).takeLast(300)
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
        val next = _disliked.value + k
        _disliked.value = next
        appCtx?.let { saveStringSet(it, "radio_dislikes.json", next) }
    }

    fun clearDislikes() {
        _disliked.value = emptySet()
        appCtx?.let { saveStringSet(it, "radio_dislikes.json", emptySet()) }
    }

    fun exportListsJson(): JSONObject = JSONObject()
        .put("liked", JSONArray().apply { _liked.value.forEach { put(it) } })
        .put("disliked", JSONArray().apply { _disliked.value.forEach { put(it) } })

    fun importListsJson(o: JSONObject, replace: Boolean) {
        val inLiked = LinkedHashSet<String>()
        o.optJSONArray("liked")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { inLiked.add(it) } }
        val inDis = LinkedHashSet<String>()
        o.optJSONArray("disliked")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotBlank() }?.let { inDis.add(it) } }
        val nextLiked = if (replace) inLiked else (_liked.value + inLiked)
        val nextDis = if (replace) inDis else (_disliked.value + inDis)
        _liked.value = nextLiked
        _disliked.value = nextDis
        appCtx?.let {
            saveStringSet(it, "radio_likes.json", nextLiked)
            saveStringSet(it, "radio_dislikes.json", nextDis)
        }
    }

    fun markLiked(artist: String, title: String) {
        val k = normKey(artist, title)
        if (k.isEmpty()) return
        val next = _liked.value + k
        _liked.value = next
        appCtx?.let { saveStringSet(it, "radio_likes.json", next) }
    }

    fun enqueueLike(item: PendingRadioLike) {
        synchronized(ioLock) {
            val cur = (_pendingLikes.value.filterNot { it.id == item.id } + item).takeLast(300)
            _pendingLikes.value = cur
            appCtx?.let { savePendingLikesFile(it, cur) }
        }
    }

    fun removePendingLike(id: String) {
        synchronized(ioLock) {
            val next = _pendingLikes.value.filterNot { it.id == id }
            _pendingLikes.value = next
            appCtx?.let { savePendingLikesFile(it, next) }
        }
    }

    private fun loadStringSet(ctx: Context, fileName: String): Set<String> = runCatching {
        val f = File(ctx.filesDir, fileName)
        if (!f.exists()) return emptySet()
        val arr = JSONArray(f.readText())
        LinkedHashSet<String>(arr.length()).apply {
            for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
        }
    }.getOrDefault(emptySet())

    private fun saveStringSet(ctx: Context, fileName: String, set: Set<String>) {
        val app = ctx.applicationContext
        val snap = set.toList()
        ioScope.launch {
            synchronized(ioLock) {
                runCatching {
                    val arr = JSONArray()
                    snap.forEach { arr.put(it) }
                    val f = File(app.filesDir, fileName)
                    val tmp = File(app.filesDir, "$fileName.tmp")
                    tmp.writeText(arr.toString())
                    if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
                }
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

    private fun savePendingLikesFile(ctx: Context, list: List<PendingRadioLike>) {
        val app = ctx.applicationContext
        val snap = list.toList()
        ioScope.launch {
            synchronized(ioLock) {
                runCatching {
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
                }
            }
        }
    }
}
