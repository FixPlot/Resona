package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

@Immutable
data class LastFmArtist(val name: String, val plays: Int)

@Immutable
data class LastFmTrack(val artist: String, val title: String, val plays: Int = 0, val playedAtSec: Long = 0L)

@Immutable
data class LastFmProfile(
    val username: String = "",
    val avatarUrl: String = "",
    val totalScrobbles: Long = 0L,
    val artistCount: Long = 0L,
    val albumCount: Long = 0L,
    val trackCount: Long = 0L,
    val syncedAtMs: Long = 0L,
    val recentTracks: List<LastFmTrack> = emptyList(),
    val topArtistsOverall: List<LastFmArtist> = emptyList(),
    val topArtistsMonth: List<LastFmArtist> = emptyList(),
    val topTracksOverall: List<LastFmTrack> = emptyList(),
    val topTracksMonth: List<LastFmTrack> = emptyList(),
    val lovedTracks: List<LastFmTrack> = emptyList()
)

@Immutable
data class LastFmUiState(
    val username: String = "",
    val apiKey: String = "",
    val isSyncing: Boolean = false,
    val error: String? = null,
    val profile: LastFmProfile? = null,
    val avatar: ImageBitmap? = null
)

object LastFmStore {
    private val _state = MutableStateFlow(LastFmUiState())
    val state = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private var syncJob: Job? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_lastfm", Context.MODE_PRIVATE)
        prefs = p
        val user = p.getString("user", "") ?: ""
        val key = p.getString("key", "") ?: ""
        _state.value = LastFmUiState(username = user, apiKey = key)

        scope.launch {
            val cached = loadCache(app)
            val av = loadCachedAvatar(app)
            if (cached != null) _state.update { it.copy(profile = cached, avatar = av) }
            val staleMs = 6L * 60L * 60L * 1000L
            val needsUpgrade = cached != null && cached.artistCount == 0L && cached.avatarUrl.isEmpty()
            if (user.isNotBlank() && key.isNotBlank() && (cached == null || needsUpgrade || System.currentTimeMillis() - cached.syncedAtMs > staleMs)) {
                sync(user, key, silent = true)
            }
        }
    }

    fun sync(usernameRaw: String, apiKeyRaw: String, silent: Boolean = false) {
        val ctx = appCtx ?: return
        val user = usernameRaw.trim()
        val key = apiKeyRaw.trim()
        if (user.isBlank() || key.isBlank()) {
            if (!silent) _state.update { it.copy(error = if (AppStrings.current().isEn) "Enter Last.fm username and API key" else "Укажи ник Last.fm и API-ключ") }
            return
        }
        prefs?.edit()?.putString("user", user)?.putString("key", key)?.apply()
        _state.update { it.copy(username = user, apiKey = key, isSyncing = true, error = null) }

        syncJob?.cancel()
        syncJob = scope.launch {
            try {
                // 1. Account info + avatar URL + Pano-style counters
                val info = fetchJson(user, key, "user.getinfo")
                val uObj = info.optJSONObject("user") ?: error(if (AppStrings.current().isEn) "Last.fm profile not found" else "Профиль Last.fm не найден")
                val canonicalName = uObj.optString("name", user)
                val totalScrobbles = uObj.optString("playcount", "0").toLongOrNull() ?: 0L
                var artistCount = uObj.optString("artist_count", "0").toLongOrNull() ?: 0L
                var albumCount = uObj.optString("album_count", "0").toLongOrNull() ?: 0L
                var trackCount = uObj.optString("track_count", "0").toLongOrNull() ?: 0L
                val avatarUrl = extractAvatarUrl(uObj)

                // 2. Wave 1: recent + top overall + avatar download
                val (recentJ, topArtAllJ, topTrkAllJ, avatarImg) = coroutineScope {
                    val d1 = async { fetchJson(canonicalName, key, "user.getrecenttracks", "&limit=40") }
                    val d2 = async { fetchJson(canonicalName, key, "user.gettopartists", "&period=overall&limit=30") }
                    val d3 = async { fetchJson(canonicalName, key, "user.gettoptracks", "&period=overall&limit=30") }
                    val d4 = async { downloadAndCacheAvatar(ctx, avatarUrl) }
                    Quad(d1.await(), d2.await(), d3.await(), d4.await())
                }
                delay(180L)

                // 3. Wave 2: monthly rotation + loved tracks
                val (topArtMonJ, topTrkMonJ, lovedJ) = coroutineScope {
                    val d1 = async { fetchJson(canonicalName, key, "user.gettopartists", "&period=1month&limit=15") }
                    val d2 = async { fetchJson(canonicalName, key, "user.gettoptracks", "&period=1month&limit=15") }
                    val d3 = async { fetchJson(canonicalName, key, "user.getlovedtracks", "&limit=30") }
                    Triple(d1.await(), d2.await(), d3.await())
                }

                if (artistCount <= 0L) {
                    artistCount = topArtAllJ.optJSONObject("topartists")?.optJSONObject("@attr")?.optString("total", "0")?.toLongOrNull() ?: 0L
                }
                if (trackCount <= 0L) {
                    trackCount = topTrkAllJ.optJSONObject("toptracks")?.optJSONObject("@attr")?.optString("total", "0")?.toLongOrNull() ?: 0L
                }
                if (albumCount <= 0L) {
                    albumCount = runCatching {
                        fetchJson(canonicalName, key, "user.gettopalbums", "&period=overall&limit=1")
                            .optJSONObject("topalbums")?.optJSONObject("@attr")?.optString("total", "0")?.toLongOrNull() ?: 0L
                    }.getOrDefault(0L)
                }

                val profile = LastFmProfile(
                    username = canonicalName,
                    avatarUrl = avatarUrl,
                    totalScrobbles = totalScrobbles,
                    artistCount = artistCount,
                    albumCount = albumCount,
                    trackCount = trackCount,
                    syncedAtMs = System.currentTimeMillis(),
                    recentTracks = parseRecent(recentJ),
                    topArtistsOverall = parseArtists(topArtAllJ),
                    topArtistsMonth = parseArtists(topArtMonJ),
                    topTracksOverall = parseTopTracks(topTrkAllJ),
                    topTracksMonth = parseTopTracks(topTrkMonJ),
                    lovedTracks = parseLoved(lovedJ)
                )
                saveCache(ctx, profile)
                prefs?.edit()?.putString("user", canonicalName)?.apply()
                _state.update {
                    it.copy(
                        username = canonicalName, isSyncing = false, error = null,
                        profile = profile, avatar = avatarImg ?: it.avatar
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: if (AppStrings.current().isEn) "Failed to connect to Last.fm" else "Ошибка подключения к Last.fm"
                _state.update { it.copy(isSyncing = false, error = if (silent) null else msg) }
            }
        }
    }

    fun disconnect() {
        syncJob?.cancel()
        prefs?.edit()?.clear()?.apply()
        appCtx?.let {
            runCatching { File(it.filesDir, "lastfm_profile.json").delete() }
            runCatching { File(it.filesDir, "lastfm_avatar.img").delete() }
        }
        _state.value = LastFmUiState()
    }

    fun buildAiContextPrompt(current: Track?, next: Track?): String {
        val p = _state.value.profile ?: return ""
        val sb = StringBuilder()
        sb.appendLine("Last.fm профиль слушателя (${p.username}, скробблов: ${p.totalScrobbles}, артистов: ${p.artistCount}, альбомов: ${p.albumCount}, треков: ${p.trackCount}):")

        if (p.topArtistsOverall.isNotEmpty()) {
            sb.append("Топ артистов за всё время: ")
            sb.appendLine(p.topArtistsOverall.take(15).joinToString(", ") { "${it.name} (${it.plays})" })
        }
        if (p.topArtistsMonth.isNotEmpty()) {
            sb.append("В ротации за последний месяц: ")
            sb.appendLine(p.topArtistsMonth.take(10).joinToString(", ") { "${it.name} (${it.plays})" })
        }
        if (p.topTracksOverall.isNotEmpty()) {
            sb.append("Любимые треки за всё время: ")
            sb.appendLine(p.topTracksOverall.take(10).joinToString("; ") { "${it.artist} — ${it.title} (${it.plays})" })
        }
        if (p.topTracksMonth.isNotEmpty()) {
            sb.append("Треки месяца: ")
            sb.appendLine(p.topTracksMonth.take(8).joinToString("; ") { "${it.artist} — ${it.title}" })
        }
        if (p.lovedTracks.isNotEmpty()) {
            sb.append("Избранное (Loved): ")
            sb.appendLine(p.lovedTracks.take(10).joinToString("; ") { "${it.artist} — ${it.title}" })
        }
        if (p.recentTracks.isNotEmpty()) {
            sb.append("Недавняя история прослушивания: ")
            sb.appendLine(p.recentTracks.take(12).joinToString("; ") { "${it.artist} — ${it.title}" })
        }

        listOf("Текущий трек" to current, "Следующий трек" to next).forEach { (label, tr) ->
            if (tr != null) {
                val hints = ArrayList<String>()
                val artIdx = p.topArtistsOverall.indexOfFirst { it.name.equals(tr.artist, true) }
                if (artIdx >= 0) hints.add("артист #${artIdx + 1} за всё время (${p.topArtistsOverall[artIdx].plays} просл.)")
                val monIdx = p.topArtistsMonth.indexOfFirst { it.name.equals(tr.artist, true) }
                if (monIdx >= 0) hints.add("в топе за этот месяц (${p.topArtistsMonth[monIdx].plays} просл.)")
                val trk = p.topTracksOverall.firstOrNull { it.title.equals(tr.title, true) && it.artist.equals(tr.artist, true) }
                if (trk != null) hints.add("трек из топ-30 за всё время (${trk.plays} просл.)")
                if (p.lovedTracks.any { it.title.equals(tr.title, true) && it.artist.equals(tr.artist, true) }) {
                    hints.add("отмечен сердечком в Last.fm")
                }
                if (hints.isNotEmpty()) sb.appendLine("Заметка ($label — ${tr.artist} — ${tr.title}): ${hints.joinToString(", ")}.")
            }
        }
        return sb.toString().trim()
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private fun extractAvatarUrl(uObj: JSONObject): String {
        val arr = uObj.optJSONArray("image") ?: return ""
        var best = ""
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("#text").trim()
            if (url.isNotEmpty() && !url.contains("2a96cbd8b46e442fc41c2b86b821562f")) best = url
        }
        return best
    }

    private fun downloadAndCacheAvatar(ctx: Context, url: String): ImageBitmap? {
        if (url.isBlank()) return loadCachedAvatar(ctx)
        return runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000; readTimeout = 10_000; requestMethod = "GET"
                useCaches = false
                setRequestProperty("User-Agent", "AIDJPlayer/1.2.2")
                setRequestProperty("Connection", "close")
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching loadCachedAvatar(ctx)
                val bytes = conn.inputStream.use { it.readBytes() }
                if (bytes.size < 100) return@runCatching loadCachedAvatar(ctx)
                File(ctx.filesDir, "lastfm_avatar.img").writeBytes(bytes)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            } finally {
                conn.disconnect()
            }
        }.getOrNull() ?: loadCachedAvatar(ctx)
    }

    private fun loadCachedAvatar(ctx: Context): ImageBitmap? = runCatching {
        val f = File(ctx.filesDir, "lastfm_avatar.img")
        if (!f.exists() || f.length() < 100) return null
        BitmapFactory.decodeFile(f.absolutePath)?.asImageBitmap()
    }.getOrNull()

    private fun fetchJson(user: String, apiKey: String, method: String, extra: String = ""): JSONObject {
        val uEnc = URLEncoder.encode(user, "UTF-8")
        val kEnc = URLEncoder.encode(apiKey, "UTF-8")
        val url = "https://ws.audioscrobbler.com/2.0/?method=$method&user=$uEnc&api_key=$kEnc&format=json$extra"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            requestMethod = "GET"
            useCaches = false
                setRequestProperty("User-Agent", "AIDJPlayer/1.2.2")
                setRequestProperty("Connection", "close")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val body = stream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.has("error")) {
                val errCode = json.optInt("error")
                val en = AppStrings.current().isEn
                val msg = when (errCode) {
                    6 -> if (en) "User «$user» not found on Last.fm" else "Пользователь «$user» не найден в Last.fm"
                    10 -> if (en) "Invalid Last.fm API key" else "Неверный API-ключ Last.fm"
                    17 -> if (en) "Recent tracks are hidden in Last.fm privacy settings" else "История профиля скрыта настройками приватности Last.fm"
                    29 -> if (en) "Last.fm rate limit reached, try again in a minute" else "Лимит запросов Last.fm, попробуй через минуту"
                    else -> json.optString("message", if (en) "Last.fm error (#$errCode)" else "Ошибка Last.fm (#$errCode)")
                }
                throw IllegalStateException(msg)
            }
            if (code !in 200..299) throw IllegalStateException("HTTP $code от Last.fm")
            json
        } finally {
            conn.disconnect()
        }
    }

    private fun optObjList(parent: JSONObject?, key: String): List<JSONObject> {
        if (parent == null) return emptyList()
        val arr = parent.optJSONArray(key)
        if (arr != null) return List(arr.length()) { arr.optJSONObject(it) }.filterNotNull()
        val single = parent.optJSONObject(key)
        return if (single != null) listOf(single) else emptyList()
    }

    private fun parseArtists(root: JSONObject): List<LastFmArtist> =
        optObjList(root.optJSONObject("topartists"), "artist").mapNotNull { o ->
            val name = o.optString("name").trim()
            if (name.isEmpty()) null else LastFmArtist(name, o.optString("playcount", "0").toIntOrNull() ?: 0)
        }

    private fun parseTopTracks(root: JSONObject): List<LastFmTrack> =
        optObjList(root.optJSONObject("toptracks"), "track").mapNotNull { o ->
            val title = o.optString("name").trim()
            val art = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
            if (title.isEmpty()) null else LastFmTrack(art, title, o.optString("playcount", "0").toIntOrNull() ?: 0)
        }

    private fun parseRecent(root: JSONObject): List<LastFmTrack> =
        optObjList(root.optJSONObject("recenttracks"), "track").mapNotNull { o ->
            val title = o.optString("name").trim()
            val art = o.optJSONObject("artist")?.optString("#text")?.trim().orEmpty()
            val uts = o.optJSONObject("date")?.optString("uts")?.toLongOrNull() ?: (System.currentTimeMillis() / 1000L)
            if (title.isEmpty()) null else LastFmTrack(art, title, 0, uts)
        }

    private fun parseLoved(root: JSONObject): List<LastFmTrack> =
        optObjList(root.optJSONObject("lovedtracks"), "track").mapNotNull { o ->
            val title = o.optString("name").trim()
            val art = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
            if (title.isEmpty()) null else LastFmTrack(art, title)
        }

    private fun saveCache(ctx: Context, p: LastFmProfile) {
        val j = JSONObject().apply {
            put("username", p.username)
            put("avatarUrl", p.avatarUrl)
            put("totalScrobbles", p.totalScrobbles)
            put("artistCount", p.artistCount)
            put("albumCount", p.albumCount)
            put("trackCount", p.trackCount)
            put("syncedAtMs", p.syncedAtMs)
            put("recentTracks", tracksToJson(p.recentTracks))
            put("topArtistsOverall", artistsToJson(p.topArtistsOverall))
            put("topArtistsMonth", artistsToJson(p.topArtistsMonth))
            put("topTracksOverall", tracksToJson(p.topTracksOverall))
            put("topTracksMonth", tracksToJson(p.topTracksMonth))
            put("lovedTracks", tracksToJson(p.lovedTracks))
        }
        File(ctx.filesDir, "lastfm_profile.json").writeText(j.toString())
    }

    private fun loadCache(ctx: Context): LastFmProfile? = runCatching {
        val f = File(ctx.filesDir, "lastfm_profile.json")
        if (!f.exists()) return null
        val j = JSONObject(f.readText())
        LastFmProfile(
            username = j.optString("username"),
            avatarUrl = j.optString("avatarUrl"),
            totalScrobbles = j.optLong("totalScrobbles"),
            artistCount = j.optLong("artistCount"),
            albumCount = j.optLong("albumCount"),
            trackCount = j.optLong("trackCount"),
            syncedAtMs = j.optLong("syncedAtMs"),
            recentTracks = jsonToTracks(j.optJSONArray("recentTracks")),
            topArtistsOverall = jsonToArtists(j.optJSONArray("topArtistsOverall")),
            topArtistsMonth = jsonToArtists(j.optJSONArray("topArtistsMonth")),
            topTracksOverall = jsonToTracks(j.optJSONArray("topTracksOverall")),
            topTracksMonth = jsonToTracks(j.optJSONArray("topTracksMonth")),
            lovedTracks = jsonToTracks(j.optJSONArray("lovedTracks"))
        )
    }.getOrNull()

    private fun artistsToJson(list: List<LastFmArtist>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("n", it.name).put("p", it.plays)) }
    }
    private fun jsonToArtists(arr: JSONArray?): List<LastFmArtist> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i); LastFmArtist(o.optString("n"), o.optInt("p"))
        }
    }
    private fun tracksToJson(list: List<LastFmTrack>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("a", it.artist).put("t", it.title).put("p", it.plays).put("u", it.playedAtSec)) }
    }
    private fun jsonToTracks(arr: JSONArray?): List<LastFmTrack> {
        if (arr == null) return emptyList()
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i); LastFmTrack(o.optString("a"), o.optString("t"), o.optInt("p"), o.optLong("u"))
        }
    }
}
