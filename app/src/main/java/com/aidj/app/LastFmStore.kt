package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

@Immutable data class LastFmArtist(val name: String, val plays: Int)
@Immutable data class LastFmTrack(val artist: String, val title: String, val plays: Int = 0, val playedAtSec: Long = 0L)
@Immutable data class LastFmProfile(
    val username: String = "", val avatarUrl: String = "", val totalScrobbles: Long = 0L,
    val artistCount: Long = 0L, val albumCount: Long = 0L, val trackCount: Long = 0L, val syncedAtMs: Long = 0L,
    val recentTracks: List<LastFmTrack> = emptyList(), val topArtistsOverall: List<LastFmArtist> = emptyList(),
    val topArtistsMonth: List<LastFmArtist> = emptyList(), val topTracksOverall: List<LastFmTrack> = emptyList(),
    val topTracksMonth: List<LastFmTrack> = emptyList(), val lovedTracks: List<LastFmTrack> = emptyList()
)
@Immutable data class PendingScrobble(
    val artist: String, val title: String, val album: String, val timestampSec: Long, val durationSec: Int
)
@Immutable data class LastFmUiState(
    val username: String = "", val apiKey: String = "", val apiSecret: String = "", val sessionKey: String = "",
    val scrobbleEnabled: Boolean = true, val pendingAuthToken: String = "", val isAuthBusy: Boolean = false,
    val authError: String? = null, val pendingScrobblesCount: Int = 0, val lastScrobbled: String = "",
    val isSyncing: Boolean = false, val error: String? = null, val profile: LastFmProfile? = null, val avatar: ImageBitmap? = null
) { val isScrobbleAuthorized: Boolean get() = sessionKey.isNotBlank() }

object LastFmStore {
    private val _state = MutableStateFlow(LastFmUiState())
    val state = _state.asStateFlow()
    private class LbApiException(val code: Int, message: String) : IllegalStateException(message)
    private const val API = "https://api.listenbrainz.org"
    private const val UA = "Resona/5.1 (https://github.com/FixPlot/ai-dj)"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient by lazy { AppHttp.withTimeouts(10, 14, 14) }
    private var prefs: SharedPreferences? = null; private var appCtx: Context? = null
    private var syncJob: Job? = null; private var nowPlayingJob: Job? = null
    private val scrobbleMutex = Mutex(); private val pendingQueue = ArrayList<PendingScrobble>()
    @Volatile private var activeTrackId = -1L; private var activeStartedSec = 0L; private var listenedMs = 0L
    private var lastTickRealtimeMs = 0L; private var lastTrackPosMs = 0L; private var scrobbledThisPlay = false
    private var lastNowPlayingTrackId = -1L; private var lastNowPlayingAtMs = 0L

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext; appCtx = app
        val p = app.getSharedPreferences("ai_dj_listenbrainz", Context.MODE_PRIVATE); prefs = p
        val user = p.getString("user", "") ?: ""; val tok = p.getString("token", "") ?: ""
        val on = p.getBoolean("scrobble_on", true)
        _state.value = LastFmUiState(username = user, sessionKey = tok, scrobbleEnabled = on)
        scope.launch {
            val cached = loadCache(app); val saved = loadPendingScrobbles(app)
            scrobbleMutex.withLock { pendingQueue.clear(); pendingQueue.addAll(saved) }
            _state.update { it.copy(profile = cached, pendingScrobblesCount = saved.size) }
            if (saved.isNotEmpty() && tok.isNotBlank() && on) flushPendingScrobbles()
            if ((user.isNotBlank() || tok.isNotBlank()) && (cached == null || System.currentTimeMillis() - cached.syncedAtMs > 21_600_000L)) {
                sync(user, tok, silent = true)
            }
        }
    }
    fun setScrobbleEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean("scrobble_on", enabled)?.apply()
        _state.update { it.copy(scrobbleEnabled = enabled, authError = null) }
        if (enabled && _state.value.pendingScrobblesCount > 0) flushPendingScrobbles()
    }
    fun clearScrobbleSession() {
        prefs?.edit()?.remove("token")?.apply()
        _state.update { it.copy(sessionKey = "", authError = null) }
    }
    fun saveToken(tokenRaw: String) {
        val tok = tokenRaw.trim(); val en = AppStrings.current().isEn
        if (tok.length < 16) { _state.update { it.copy(authError = if (en) "Paste ListenBrainz User Token" else "Вставь User Token из ListenBrainz") }; return }
        _state.update { it.copy(isAuthBusy = true, authError = null) }
        scope.launch {
            try {
                val u = validateToken(tok)
                prefs?.edit()?.putString("token", tok)?.putBoolean("scrobble_on", true)?.apply { if (u.isNotBlank()) putString("user", u) }?.apply()
                _state.update { it.copy(sessionKey = tok, username = u.ifBlank { it.username }, scrobbleEnabled = true, isAuthBusy = false, authError = null) }
                flushPendingScrobbles()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(isAuthBusy = false, authError = e.message ?: "Token error") } }
        }
    }
    fun onTrackStateChanged(track: Track?, isPlaying: Boolean) {
        if (track == null) { lastTickRealtimeMs = 0L; return }
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != activeTrackId) {
            activeTrackId = track.id; activeStartedSec = System.currentTimeMillis() / 1000L
            listenedMs = 0L; lastTrackPosMs = 0L; scrobbledThisPlay = false
            lastTickRealtimeMs = if (isPlaying) nowRt else 0L
            if (isPlaying) scheduleNowPlaying(track)
        } else {
            lastTickRealtimeMs = if (isPlaying) nowRt else 0L
            if (isPlaying && (lastNowPlayingTrackId != track.id || nowRt - lastNowPlayingAtMs > 30_000L)) scheduleNowPlaying(track)
        }
    }
    fun onPlaybackTick(track: Track?, posMs: Long, durMs: Long) {
        if (track == null) return
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != activeTrackId) { onTrackStateChanged(track, true); lastTrackPosMs = posMs; return }
        if (scrobbledThisPlay && lastTrackPosMs > 15_000L && posMs < 5_000L) {
            activeStartedSec = System.currentTimeMillis() / 1000L; listenedMs = 0L; scrobbledThisPlay = false; scheduleNowPlaying(track)
        }
        val pd = posMs - lastTrackPosMs; lastTrackPosMs = posMs
        if (lastTickRealtimeMs > 0L && pd in 1L..2500L) listenedMs += minOf((nowRt - lastTickRealtimeMs).coerceIn(0L, 1500L), pd + 150L)
        lastTickRealtimeMs = nowRt
        val st = _state.value
        if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || scrobbledThisPlay) return
        if (track.title.isBlank() || track.artist.isBlank() || track.artist.equals("Unknown", true)) return
        val effDur = durMs.takeIf { it > 0L } ?: track.durationMs; if (effDur < 30_000L) return
        if (listenedMs >= minOf(effDur / 2L, 240_000L).coerceAtLeast(15_000L)) {
            scrobbledThisPlay = true
            enqueueAndFlush(PendingScrobble(track.artist.trim(), track.title.trim(), track.album.trim(), activeStartedSec.takeIf { it > 0L } ?: ((System.currentTimeMillis() - listenedMs) / 1000L), (effDur / 1000L).toInt().coerceAtLeast(30)))
        }
    }
    private fun scheduleNowPlaying(track: Track) {
        val st = _state.value
        if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || track.title.isBlank() || track.artist.isBlank() || track.artist.equals("Unknown", true)) return
        nowPlayingJob?.cancel()
        nowPlayingJob = scope.launch {
            delay(1500L); val cur = _state.value
            if (!cur.scrobbleEnabled || !cur.isScrobbleAuthorized || activeTrackId != track.id) return@launch
            val res = runCatching { submitListen(cur.sessionKey.trim(), "playing_now", buildListenPayload(track.artist.trim(), track.title.trim(), track.album.trim(), track.durationMs, null)) }
            if (res.isSuccess) { lastNowPlayingTrackId = track.id; lastNowPlayingAtMs = SystemClock.elapsedRealtime() }
            else if ((res.exceptionOrNull() as? LbApiException)?.code == 401) handleInvalidSession()
        }
    }
    private fun enqueueAndFlush(item: PendingScrobble) {
        val ctx = appCtx ?: return
        scope.launch {
            scrobbleMutex.withLock {
                pendingQueue.add(item); while (pendingQueue.size > 500) pendingQueue.removeAt(0)
                savePendingScrobbles(ctx, pendingQueue); _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) }
            }
            flushPendingScrobblesInternal()
        }
    }
    fun loveTrack(track: Track) {
        val tok = _state.value.sessionKey.trim(); if (tok.isBlank() || track.title.isBlank() || track.artist.isBlank()) return
        scope.launch {
            runCatching {
                val j = getJson("/1/metadata/lookup/?recording_name=${enc(track.title)}&artist_name=${enc(track.artist)}", tok, true)
                val mbid = j?.optString("recording_mbid")?.trim().orEmpty()
                if (mbid.isNotEmpty()) postJson("/1/feedback/recording-feedback", tok, JSONObject().put("recording_mbid", mbid).put("score", 1))
            }
        }
    }
    fun flushPendingScrobbles() { scope.launch { flushPendingScrobblesInternal() } }
    private suspend fun flushPendingScrobblesInternal() {
        val ctx = appCtx ?: return
        scrobbleMutex.withLock {
            val st = _state.value
            if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || pendingQueue.isEmpty()) return
            while (pendingQueue.isNotEmpty()) {
                val cur = _state.value; if (!cur.scrobbleEnabled || !cur.isScrobbleAuthorized) break
                val item = pendingQueue.first()
                try {
                    submitListen(cur.sessionKey.trim(), "single", buildListenPayload(item.artist, item.title, item.album, item.durationSec * 1000L, item.timestampSec))
                    pendingQueue.removeAt(0); savePendingScrobbles(ctx, pendingQueue)
                    val upd = _state.value.profile?.let { p ->
                        p.copy(totalScrobbles = p.totalScrobbles + 1L, recentTracks = (listOf(LastFmTrack(item.artist, item.title, 0, item.timestampSec)) + p.recentTracks).take(40))
                    }
                    if (upd != null) saveCache(ctx, upd)
                    _state.update { it.copy(pendingScrobblesCount = pendingQueue.size, lastScrobbled = "${item.artist} — ${item.title}", authError = null, profile = upd ?: it.profile) }
                    if (pendingQueue.isNotEmpty()) delay(300L)
                } catch (e: LbApiException) {
                    if (e.code == 401) { handleInvalidSession(); break }
                    else if (e.code == 429 || e.code >= 500) break
                    else { pendingQueue.removeAt(0); savePendingScrobbles(ctx, pendingQueue); _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) } }
                } catch (_: Exception) { break }
            }
        }
    }
    private fun handleInvalidSession() {
        prefs?.edit()?.remove("token")?.apply()
        val en = AppStrings.current().isEn
        _state.update { it.copy(sessionKey = "", authError = if (en) "Invalid ListenBrainz token" else "Неверный токен ListenBrainz") }
    }
    fun sync(usernameRaw: String, tokenRaw: String, silent: Boolean = false) {
        val ctx = appCtx ?: return; val en = AppStrings.current().isEn
        val userIn = usernameRaw.trim(); val tok = tokenRaw.trim()
        if (userIn.isBlank() && tok.isBlank()) {
            if (!silent) _state.update { it.copy(error = if (en) "Enter User Token or username" else "Вставь User Token или введи ник") }
            return
        }
        _state.update { it.copy(isSyncing = true, error = null) }
        syncJob?.cancel()
        syncJob = scope.launch {
            try {
                val tokUser = if (tok.isNotBlank()) validateToken(tok) else ""
                val user = tokUser.ifBlank { userIn }
                if (user.isBlank()) error(if (en) "Username not found" else "Не удалось определить ник")
                prefs?.edit()?.putString("user", user)?.putString("token", tok)?.apply()
                _state.update { it.copy(username = user, sessionKey = tok) }
                if (tok.isNotBlank() && _state.value.scrobbleEnabled && _state.value.pendingScrobblesCount > 0) flushPendingScrobblesInternal()
                val eu = encPath(user)
                val cntJ = getJson("/1/user/$eu/listen-count", tok, false) ?: error(if (en) "User not found" else "Профиль не найден")
                val total = cntJ.optJSONObject("payload")?.optLong("count", 0L) ?: 0L
                val recJ = getJson("/1/user/$eu/listens?count=40", tok, true)
                val recent = parseRecent(recJ)
                delay(220L)
                val artAllJ = getJson("/1/stats/user/$eu/artists?range=all_time&count=30", tok, true)
                val artMonJ = getJson("/1/stats/user/$eu/artists?range=month&count=15", tok, true)
                val trkAllJ = getJson("/1/stats/user/$eu/recordings?range=all_time&count=30", tok, true)
                delay(220L)
                val trkMonJ = getJson("/1/stats/user/$eu/recordings?range=month&count=15", tok, true)
                val relAllJ = getJson("/1/stats/user/$eu/releases?range=all_time&count=1", tok, true)
                val topArt = parseArtists(artAllJ).ifEmpty {
                    recent.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.take(15).map { LastFmArtist(it.key, it.value) }
                }
                val prof = LastFmProfile(
                    username = user, totalScrobbles = total,
                    artistCount = artAllJ?.optJSONObject("payload")?.optLong("total_artist_count", 0L) ?: 0L,
                    albumCount = relAllJ?.optJSONObject("payload")?.optLong("total_release_count", 0L) ?: 0L,
                    trackCount = trkAllJ?.optJSONObject("payload")?.optLong("total_recording_count", 0L) ?: 0L,
                    syncedAtMs = System.currentTimeMillis(), recentTracks = recent, topArtistsOverall = topArt,
                    topArtistsMonth = parseArtists(artMonJ), topTracksOverall = parseRecordings(trkAllJ), topTracksMonth = parseRecordings(trkMonJ)
                )
                saveCache(ctx, prof)
                _state.update { it.copy(username = user, sessionKey = tok, isSyncing = false, error = null, profile = prof) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: if (en) "ListenBrainz error" else "Ошибка ListenBrainz"
                _state.update { it.copy(isSyncing = false, error = if (silent) null else msg) }
            }
        }
    }
    fun importCredentials(user: String, apiKey: String, apiSecret: String, sessionKey: String, scrobbleEnabled: Boolean) {
        prefs?.edit()?.putString("user", user.trim())?.putString("token", sessionKey.trim())?.putBoolean("scrobble_on", scrobbleEnabled)?.apply()
        _state.update { it.copy(username = user.trim(), sessionKey = sessionKey.trim(), scrobbleEnabled = scrobbleEnabled) }
        if (user.isNotBlank() || sessionKey.isNotBlank()) sync(user, sessionKey, silent = true)
    }
    fun disconnect() {
        syncJob?.cancel(); nowPlayingJob?.cancel(); prefs?.edit()?.clear()?.apply()
        appCtx?.let { runCatching { File(it.filesDir, "lb_profile.json").delete() }; runCatching { File(it.filesDir, "lb_pending.json").delete() } }
        scope.launch { scrobbleMutex.withLock { pendingQueue.clear() } }
        _state.value = LastFmUiState()
    }
    fun buildAiContextPrompt(current: Track?, next: Track?): String {
        val p = _state.value.profile ?: return ""
        val sb = StringBuilder()
        sb.appendLine("ListenBrainz профиль слушателя (${p.username}, прослушиваний: ${p.totalScrobbles}, артистов: ${p.artistCount}):")
        if (p.topArtistsOverall.isNotEmpty()) sb.appendLine("Топ артистов: " + p.topArtistsOverall.take(15).joinToString(", ") { "${it.name} (${it.plays})" })
        if (p.topArtistsMonth.isNotEmpty()) sb.appendLine("За месяц: " + p.topArtistsMonth.take(10).joinToString(", ") { "${it.name} (${it.plays})" })
        if (p.topTracksOverall.isNotEmpty()) sb.appendLine("Топ треков: " + p.topTracksOverall.take(10).joinToString("; ") { "${it.artist} — ${it.title} (${it.plays})" })
        if (p.recentTracks.isNotEmpty()) sb.appendLine("Недавние: " + p.recentTracks.take(12).joinToString("; ") { "${it.artist} — ${it.title}" })
        listOf("Текущий трек" to current, "Следующий трек" to next).forEach { (lbl, tr) ->
            if (tr != null) {
                val h = ArrayList<String>()
                val ai = p.topArtistsOverall.indexOfFirst { it.name.equals(tr.artist, true) }
                if (ai >= 0) h.add("артист #${ai + 1} (${p.topArtistsOverall[ai].plays} просл.)")
                val mi = p.topArtistsMonth.indexOfFirst { it.name.equals(tr.artist, true) }
                if (mi >= 0) h.add("в топе месяца")
                if (h.isNotEmpty()) sb.appendLine("Заметка ($lbl — ${tr.artist} — ${tr.title}): ${h.joinToString(", ")}.")
            }
        }
        return sb.toString().trim()
    }
    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")
    private fun encPath(v: String) = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
    private fun validateToken(token: String): String {
        val j = getJson("/1/validate-token", token, false) ?: error("Empty response")
        if (!j.optBoolean("valid", false)) throw LbApiException(401, if (AppStrings.current().isEn) "Invalid User Token" else "Неверный User Token")
        return j.optString("user_name", "").trim()
    }
    private fun getJson(path: String, token: String, allow204: Boolean): JSONObject? {
        val rb = Request.Builder().url("$API$path").header("User-Agent", UA).get()
        if (token.isNotBlank()) rb.header("Authorization", "Token $token")
        return httpClient.newCall(rb.build()).execute().use { r ->
            if (allow204 && (r.code == 204 || r.code == 404)) return@use null
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(body).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${r.code}"
                throw LbApiException(r.code, msg)
            }
            if (body.isBlank()) null else JSONObject(body)
        }
    }
    private fun postJson(path: String, token: String, body: JSONObject) {
        val req = Request.Builder().url("$API$path").header("User-Agent", UA).header("Authorization", "Token $token")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        httpClient.newCall(req).execute().use { r ->
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(r.body?.string().orEmpty()).optString("error") }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP ${r.code}"
                throw LbApiException(r.code, msg)
            }
        }
    }
    private fun buildListenPayload(artist: String, title: String, album: String, durMs: Long, tsSec: Long?): JSONObject {
        val info = JSONObject().put("media_player", "Resona").put("submission_client", "Resona")
        if (durMs > 0L) info.put("duration_ms", durMs)
        val meta = JSONObject().put("artist_name", artist).put("track_name", title).put("additional_info", info)
        if (album.isNotBlank()) meta.put("release_name", album)
        return JSONObject().put("track_metadata", meta).apply { if (tsSec != null) put("listened_at", tsSec) }
    }
    private fun submitListen(token: String, type: String, item: JSONObject) =
        postJson("/1/submit-listens", token, JSONObject().put("listen_type", type).put("payload", JSONArray().put(item)))
    private fun parseRecent(root: JSONObject?): List<LastFmTrack> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("listens") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val m = o.optJSONObject("track_metadata") ?: return@mapNotNull null
            val t = m.optString("track_name").trim(); val a = m.optString("artist_name").trim()
            if (t.isEmpty()) null else LastFmTrack(a, t, 0, o.optLong("listened_at", 0L))
        }
    }
    private fun parseArtists(root: JSONObject?): List<LastFmArtist> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("artists") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val n = o.optString("artist_name").trim()
            if (n.isEmpty()) null else LastFmArtist(n, o.optInt("listen_count", 0))
        }
    }
    private fun parseRecordings(root: JSONObject?): List<LastFmTrack> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("recordings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optString("track_name").trim(); val a = o.optString("artist_name").trim()
            if (t.isEmpty()) null else LastFmTrack(a, t, o.optInt("listen_count", 0))
        }
    }
    private fun savePendingScrobbles(ctx: Context, list: List<PendingScrobble>) { runCatching {
        val arr = JSONArray().apply { list.forEach { put(JSONObject().put("a", it.artist).put("t", it.title).put("al", it.album).put("ts", it.timestampSec).put("d", it.durationSec)) } }
        File(ctx.filesDir, "lb_pending.json").writeText(arr.toString())
    } }
    private fun loadPendingScrobbles(ctx: Context): List<PendingScrobble> = runCatching {
        val f = File(ctx.filesDir, "lb_pending.json"); if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i -> val o = arr.getJSONObject(i); PendingScrobble(o.optString("a"), o.optString("t"), o.optString("al"), o.optLong("ts"), o.optInt("d")) }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
    }.getOrDefault(emptyList())
    private fun saveCache(ctx: Context, p: LastFmProfile) { runCatching {
        val j = JSONObject().put("u", p.username).put("sc", p.totalScrobbles).put("ac", p.artistCount).put("alc", p.albumCount).put("tc", p.trackCount).put("at", p.syncedAtMs)
            .put("rec", tracksToJson(p.recentTracks)).put("aa", artistsToJson(p.topArtistsOverall)).put("am", artistsToJson(p.topArtistsMonth))
            .put("ta", tracksToJson(p.topTracksOverall)).put("tm", tracksToJson(p.topTracksMonth))
        val target = File(ctx.filesDir, "lb_profile.json"); val tmp = File(ctx.filesDir, "lb_profile.json.tmp")
        tmp.writeText(j.toString()); if (!tmp.renameTo(target)) { tmp.copyTo(target, true); tmp.delete() }
    } }
    private fun loadCache(ctx: Context): LastFmProfile? = runCatching {
        val f = File(ctx.filesDir, "lb_profile.json"); if (!f.exists()) return null
        val j = JSONObject(f.readText())
        LastFmProfile(j.optString("u"), "", j.optLong("sc"), j.optLong("ac"), j.optLong("alc"), j.optLong("tc"), j.optLong("at"),
            jsonToTracks(j.optJSONArray("rec")), jsonToArtists(j.optJSONArray("aa")), jsonToArtists(j.optJSONArray("am")),
            jsonToTracks(j.optJSONArray("ta")), jsonToTracks(j.optJSONArray("tm")))
    }.getOrNull()
    private fun artistsToJson(l: List<LastFmArtist>) = JSONArray().apply { l.forEach { put(JSONObject().put("n", it.name).put("p", it.plays)) } }
    private fun jsonToArtists(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { i -> val o = a.getJSONObject(i); LastFmArtist(o.optString("n"), o.optInt("p")) }
    private fun tracksToJson(l: List<LastFmTrack>) = JSONArray().apply { l.forEach { put(JSONObject().put("a", it.artist).put("t", it.title).put("p", it.plays).put("u", it.playedAtSec)) } }
    private fun jsonToTracks(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { i -> val o = a.getJSONObject(i); LastFmTrack(o.optString("a"), o.optString("t"), o.optInt("p"), o.optLong("u")) }
}
