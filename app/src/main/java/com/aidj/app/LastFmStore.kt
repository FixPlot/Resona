package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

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
data class PendingScrobble(
    val artist: String,
    val title: String,
    val album: String,
    val timestampSec: Long,
    val durationSec: Int
)

@Immutable
data class LastFmUiState(
    val username: String = "",
    val apiKey: String = "",
    val apiSecret: String = "",
    val sessionKey: String = "",
    val scrobbleEnabled: Boolean = true,
    val pendingAuthToken: String = "",
    val isAuthBusy: Boolean = false,
    val authError: String? = null,
    val pendingScrobblesCount: Int = 0,
    val lastScrobbled: String = "",
    val isSyncing: Boolean = false,
    val error: String? = null,
    val profile: LastFmProfile? = null,
    val avatar: ImageBitmap? = null
) {
    val isScrobbleAuthorized: Boolean get() = sessionKey.isNotBlank() && apiSecret.isNotBlank() && apiKey.isNotBlank()
}

object LastFmStore {
    private val _state = MutableStateFlow(LastFmUiState())
    val state = _state.asStateFlow()

    private class LastFmApiException(val code: Int, message: String) : IllegalStateException(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefs: SharedPreferences? = null
    private var appCtx: Context? = null
    private var syncJob: Job? = null
    private var nowPlayingJob: Job? = null
    private val scrobbleMutex = Mutex()
    private val pendingQueue = ArrayList<PendingScrobble>()

    // Active track scrobble session (accessed from Main ticker / callbacks)
    @Volatile private var activeTrackId: Long = -1L
    private var activeStartedSec: Long = 0L
    private var listenedMs: Long = 0L
    private var lastTickRealtimeMs: Long = 0L
    private var lastTrackPosMs: Long = 0L
    private var scrobbledThisPlay: Boolean = false
    private var lastNowPlayingTrackId: Long = -1L
    private var lastNowPlayingAtMs: Long = 0L

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        appCtx = app
        val p = app.getSharedPreferences("ai_dj_lastfm", Context.MODE_PRIVATE)
        prefs = p
        val user = p.getString("user", "") ?: ""
        val key = p.getString("key", "") ?: ""
        val secret = p.getString("secret", "") ?: ""
        val sk = p.getString("sk", "") ?: ""
        val scrobbleOn = p.getBoolean("scrobble_on", true)
        _state.value = LastFmUiState(
            username = user,
            apiKey = key,
            apiSecret = secret,
            sessionKey = sk,
            scrobbleEnabled = scrobbleOn
        )

        scope.launch {
            val cached = loadCache(app)
            val av = loadCachedAvatar(app)
            val savedPending = loadPendingScrobbles(app)
            scrobbleMutex.withLock {
                pendingQueue.clear()
                pendingQueue.addAll(savedPending)
            }
            _state.update {
                it.copy(
                    profile = cached,
                    avatar = av,
                    pendingScrobblesCount = savedPending.size
                )
            }
            if (savedPending.isNotEmpty() && _state.value.isScrobbleAuthorized && scrobbleOn) {
                flushPendingScrobbles()
            }
            val staleMs = 6L * 60L * 60L * 1000L
            val needsUpgrade = cached != null && cached.artistCount == 0L && cached.avatarUrl.isEmpty()
            if (user.isNotBlank() && key.isNotBlank() && (cached == null || needsUpgrade || System.currentTimeMillis() - cached.syncedAtMs > staleMs)) {
                sync(user, key, silent = true)
            }
        }
    }

    fun setScrobbleEnabled(enabled: Boolean) {
        prefs?.edit()?.putBoolean("scrobble_on", enabled)?.apply()
        _state.update { it.copy(scrobbleEnabled = enabled, authError = null) }
        if (enabled && _state.value.pendingScrobblesCount > 0) {
            flushPendingScrobbles()
        }
    }

    fun clearScrobbleSession() {
        prefs?.edit()?.remove("sk")?.apply()
        _state.update { it.copy(sessionKey = "", pendingAuthToken = "", authError = null) }
    }

    fun startScrobbleAuth(secretRaw: String, onAuthUrlReady: (String) -> Unit) {
        val secret = secretRaw.trim()
        val key = _state.value.apiKey.trim()
        val en = AppStrings.current().isEn
        if (key.isBlank()) {
            _state.update { it.copy(authError = if (en) "Connect Last.fm API key first" else "Сначала подключи API-ключ Last.fm") }
            return
        }
        if (secret.length < 16) {
            _state.update { it.copy(authError = if (en) "Enter your Last.fm Shared Secret" else "Вставь Shared Secret из Last.fm API") }
            return
        }
        prefs?.edit()?.putString("secret", secret)?.apply()
        _state.update { it.copy(apiSecret = secret, isAuthBusy = true, authError = null) }

        scope.launch {
            try {
                val resp = getSigned(mapOf("api_key" to key, "method" to "auth.getToken"), secret)
                val token = resp.optString("token").trim()
                if (token.isEmpty()) throw IllegalStateException(if (en) "Empty auth token" else "Пустой токен авторизации")
                val authUrl = "https://www.last.fm/api/auth/?api_key=${enc(key)}&token=${enc(token)}"
                _state.update { it.copy(pendingAuthToken = token, isAuthBusy = false, authError = null) }
                withContext(Dispatchers.Main) { onAuthUrlReady(authUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: if (en) "Auth failed" else "Ошибка авторизации"
                _state.update { it.copy(isAuthBusy = false, authError = msg) }
            }
        }
    }

    fun completeScrobbleAuth() {
        val st = _state.value
        val key = st.apiKey.trim()
        val secret = st.apiSecret.trim()
        val token = st.pendingAuthToken.trim()
        val en = AppStrings.current().isEn
        if (key.isBlank() || secret.isBlank() || token.isBlank()) {
            _state.update { it.copy(authError = if (en) "Start browser authorization first" else "Сначала нажми «Авторизовать в Last.fm»") }
            return
        }
        _state.update { it.copy(isAuthBusy = true, authError = null) }

        scope.launch {
            try {
                val resp = getSigned(
                    mapOf("api_key" to key, "method" to "auth.getSession", "token" to token),
                    secret
                )
                val sess = resp.optJSONObject("session")
                val sk = sess?.optString("key")?.trim().orEmpty()
                val name = sess?.optString("name")?.trim().orEmpty()
                if (sk.isEmpty()) throw IllegalStateException(if (en) "Session key not received" else "Не удалось получить ключ сессии")
                prefs?.edit()
                    ?.putString("sk", sk)
                    ?.putBoolean("scrobble_on", true)
                    ?.apply { if (name.isNotEmpty()) putString("user", name) }
                    ?.apply()
                _state.update {
                    it.copy(
                        sessionKey = sk,
                        username = name.ifEmpty { it.username },
                        scrobbleEnabled = true,
                        pendingAuthToken = "",
                        isAuthBusy = false,
                        authError = null
                    )
                }
                flushPendingScrobbles()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: if (en) "Failed to confirm session" else "Не удалось подтвердить сессию"
                _state.update { it.copy(isAuthBusy = false, authError = msg) }
            }
        }
    }

    fun onTrackStateChanged(track: Track?, isPlaying: Boolean) {
        if (track == null) {
            lastTickRealtimeMs = 0L
            return
        }
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != activeTrackId) {
            activeTrackId = track.id
            activeStartedSec = System.currentTimeMillis() / 1000L
            listenedMs = 0L
            lastTrackPosMs = 0L
            scrobbledThisPlay = false
            lastTickRealtimeMs = if (isPlaying) nowRt else 0L
            if (isPlaying) scheduleNowPlaying(track)
        } else {
            lastTickRealtimeMs = if (isPlaying) nowRt else 0L
            if (isPlaying && (lastNowPlayingTrackId != track.id || nowRt - lastNowPlayingAtMs > 30_000L)) {
                scheduleNowPlaying(track)
            }
        }
    }

    fun onPlaybackTick(track: Track?, posMs: Long, durMs: Long) {
        if (track == null) return
        val nowRt = SystemClock.elapsedRealtime()
        if (track.id != activeTrackId) {
            onTrackStateChanged(track, isPlaying = true)
            lastTrackPosMs = posMs
            return
        }

        // Handle Repeat One loop: track wrapped back to the beginning after being scrobbled
        if (scrobbledThisPlay && lastTrackPosMs > 15_000L && posMs < 5_000L) {
            activeStartedSec = System.currentTimeMillis() / 1000L
            listenedMs = 0L
            scrobbledThisPlay = false
            scheduleNowPlaying(track)
        }
        val posDelta = posMs - lastTrackPosMs
        lastTrackPosMs = posMs

        if (lastTickRealtimeMs > 0L && posDelta in 1L..2500L) {
            val delta = (nowRt - lastTickRealtimeMs).coerceIn(0L, 1500L)
            listenedMs += minOf(delta, posDelta + 150L)
        }
        lastTickRealtimeMs = nowRt

        val st = _state.value
        if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || scrobbledThisPlay) return
        if (track.title.isBlank() || track.artist.isBlank() || track.artist.equals("Unknown", true)) return

        val effectiveDur = durMs.takeIf { it > 0L } ?: track.durationMs
        if (effectiveDur < 30_000L) return
        val thresholdMs = minOf(effectiveDur / 2L, 240_000L).coerceAtLeast(15_000L)
        if (listenedMs >= thresholdMs) {
            scrobbledThisPlay = true
            val item = PendingScrobble(
                artist = track.artist.trim(),
                title = track.title.trim(),
                album = track.album.trim(),
                timestampSec = activeStartedSec.takeIf { it > 0L } ?: ((System.currentTimeMillis() - listenedMs) / 1000L),
                durationSec = (effectiveDur / 1000L).toInt().coerceAtLeast(30)
            )
            enqueueAndFlush(item)
        }
    }

    private fun scheduleNowPlaying(track: Track) {
        val st = _state.value
        if (!st.scrobbleEnabled || !st.isScrobbleAuthorized) return
        if (track.title.isBlank() || track.artist.isBlank() || track.artist.equals("Unknown", true)) return

        nowPlayingJob?.cancel()
        nowPlayingJob = scope.launch {
            delay(1500L) // Debounce fast cover swipes
            val cur = _state.value
            if (!cur.scrobbleEnabled || !cur.isScrobbleAuthorized || activeTrackId != track.id) return@launch
            val params = LinkedHashMap<String, String>().apply {
                put("api_key", cur.apiKey.trim())
                put("artist", track.artist.trim())
                put("method", "track.updateNowPlaying")
                put("sk", cur.sessionKey.trim())
                put("track", track.title.trim())
                if (track.album.isNotBlank()) put("album", track.album.trim())
                val durSec = (track.durationMs / 1000L).toInt()
                if (durSec > 0) put("duration", durSec.toString())
            }
            val res = runCatching { postSigned(params, cur.apiSecret.trim()) }
            if (res.isSuccess) {
                lastNowPlayingTrackId = track.id
                lastNowPlayingAtMs = SystemClock.elapsedRealtime()
            } else {
                val ex = res.exceptionOrNull()
                if (ex is LastFmApiException && ex.code == 9) handleInvalidSession()
            }
        }
    }

    private fun enqueueAndFlush(item: PendingScrobble) {
        val ctx = appCtx ?: return
        scope.launch {
            scrobbleMutex.withLock {
                pendingQueue.add(item)
                while (pendingQueue.size > 500) pendingQueue.removeAt(0)
                savePendingScrobbles(ctx, pendingQueue)
                _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) }
            }
            flushPendingScrobblesInternal()
        }
    }

    fun loveTrack(track: Track) {
        val cur = _state.value
        if (!cur.isScrobbleAuthorized || track.title.isBlank() || track.artist.isBlank()) return
        scope.launch {
            val p = LinkedHashMap<String, String>().apply { put("api_key", cur.apiKey.trim()); put("artist", track.artist.trim()); put("method", "track.love"); put("sk", cur.sessionKey.trim()); put("track", track.title.trim()) }
            runCatching { postSigned(p, cur.apiSecret.trim()) }
        }
    }

    fun flushPendingScrobbles() {
        scope.launch { flushPendingScrobblesInternal() }
    }

    private suspend fun flushPendingScrobblesInternal() {
        val ctx = appCtx ?: return
        scrobbleMutex.withLock {
            val st = _state.value
            if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || pendingQueue.isEmpty()) return

            var sentAny = false
            while (pendingQueue.isNotEmpty()) {
                val curSt = _state.value
                if (!curSt.scrobbleEnabled || !curSt.isScrobbleAuthorized) break
                val item = pendingQueue.first()
                val params = LinkedHashMap<String, String>().apply {
                    put("api_key", curSt.apiKey.trim())
                    put("artist", item.artist)
                    put("method", "track.scrobble")
                    put("sk", curSt.sessionKey.trim())
                    put("timestamp", item.timestampSec.toString())
                    put("track", item.title)
                    if (item.album.isNotBlank()) put("album", item.album)
                    if (item.durationSec > 0) put("duration", item.durationSec.toString())
                }
                try {
                    postSigned(params, curSt.apiSecret.trim())
                    pendingQueue.removeAt(0)
                    savePendingScrobbles(ctx, pendingQueue)
                    sentAny = true

                    val updatedProf = _state.value.profile?.let { prof ->
                        val newRecent = (listOf(LastFmTrack(item.artist, item.title, 0, item.timestampSec)) + prof.recentTracks).take(40)
                        prof.copy(totalScrobbles = prof.totalScrobbles + 1L, recentTracks = newRecent)
                    }
                    if (updatedProf != null) saveCache(ctx, updatedProf)

                    _state.update {
                        it.copy(
                            pendingScrobblesCount = pendingQueue.size,
                            lastScrobbled = "${item.artist} — ${item.title}",
                            authError = null,
                            profile = updatedProf ?: it.profile
                        )
                    }
                    if (pendingQueue.isNotEmpty()) delay(260L)
                } catch (e: LastFmApiException) {
                    if (e.code == 9) {
                        handleInvalidSession()
                        break
                    } else if (e.code == 11 || e.code == 16 || e.code == 29) {
                        // Temporary Last.fm server / rate-limit error -> retry later
                        break
                    } else {
                        // Rejected payload -> drop so it doesn't block the queue forever
                        pendingQueue.removeAt(0)
                        savePendingScrobbles(ctx, pendingQueue)
                        _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) }
                    }
                } catch (_: Exception) {
                    // Offline / timeout -> keep in queue for later
                    break
                }
            }
            if (sentAny) {
                _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) }
            }
        }
    }

    private fun handleInvalidSession() {
        prefs?.edit()?.remove("sk")?.apply()
        val msg = if (AppStrings.current().isEn) "Last.fm session expired — please re-authorize"
        else "Сессия Last.fm устарела — авторизуй скробблинг заново"
        _state.update { it.copy(sessionKey = "", authError = msg) }
    }

    fun sync(usernameRaw: String, apiKeyRaw: String, silent: Boolean = false) {
        val ctx = appCtx ?: return
        val user = usernameRaw.trim()
        val key = apiKeyRaw.trim()
        if (user.isBlank() || key.isBlank()) {
            if (!silent) _state.update {
                it.copy(error = if (AppStrings.current().isEn) "Enter Last.fm username and API key" else "Укажи ник Last.fm и API-ключ")
            }
            return
        }
        prefs?.edit()?.putString("user", user)?.putString("key", key)?.apply()
        _state.update { it.copy(username = user, apiKey = key, isSyncing = true, error = null) }

        syncJob?.cancel()
        syncJob = scope.launch {
            try {
                if (_state.value.isScrobbleAuthorized && _state.value.scrobbleEnabled && _state.value.pendingScrobblesCount > 0) {
                    flushPendingScrobblesInternal()
                }
                val info = fetchJson(user, key, "user.getinfo")
                val uObj = info.optJSONObject("user")
                    ?: error(if (AppStrings.current().isEn) "Last.fm profile not found" else "Профиль Last.fm не найден")
                val canonicalName = uObj.optString("name", user)
                val totalScrobbles = uObj.optString("playcount", "0").toLongOrNull() ?: 0L
                var artistCount = uObj.optString("artist_count", "0").toLongOrNull() ?: 0L
                var albumCount = uObj.optString("album_count", "0").toLongOrNull() ?: 0L
                var trackCount = uObj.optString("track_count", "0").toLongOrNull() ?: 0L
                val avatarUrl = extractAvatarUrl(uObj)

                val (recentJ, topArtAllJ, topTrkAllJ, avatarImg) = coroutineScope {
                    val d1 = async { fetchJson(canonicalName, key, "user.getrecenttracks", "&limit=40") }
                    val d2 = async { fetchJson(canonicalName, key, "user.gettopartists", "&period=overall&limit=30") }
                    val d3 = async { fetchJson(canonicalName, key, "user.gettoptracks", "&period=overall&limit=30") }
                    val d4 = async { downloadAndCacheAvatar(ctx, avatarUrl) }
                    Quad(d1.await(), d2.await(), d3.await(), d4.await())
                }
                delay(180L)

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
                val msg = e.message?.takeIf { it.isNotBlank() }
                    ?: if (AppStrings.current().isEn) "Failed to connect to Last.fm" else "Ошибка подключения к Last.fm"
                _state.update { it.copy(isSyncing = false, error = if (silent) null else msg) }
            }
        }
    }

    fun importCredentials(user: String, apiKey: String, apiSecret: String, sessionKey: String, scrobbleEnabled: Boolean) {
        prefs?.edit()
            ?.putString("user", user.trim())
            ?.putString("key", apiKey.trim())
            ?.putString("secret", apiSecret.trim())
            ?.putString("sk", sessionKey.trim())
            ?.putBoolean("scrobble_on", scrobbleEnabled)
            ?.apply()
        _state.update {
            it.copy(
                username = user.trim(),
                apiKey = apiKey.trim(),
                apiSecret = apiSecret.trim(),
                sessionKey = sessionKey.trim(),
                scrobbleEnabled = scrobbleEnabled
            )
        }
        if (user.isNotBlank() && apiKey.isNotBlank()) sync(user, apiKey, silent = true)
    }

    fun disconnect() {
        syncJob?.cancel()
        nowPlayingJob?.cancel()
        prefs?.edit()?.clear()?.apply()
        appCtx?.let {
            runCatching { File(it.filesDir, "lastfm_profile.json").delete() }
            runCatching { File(it.filesDir, "lastfm_avatar.img").delete() }
            runCatching { File(it.filesDir, "lastfm_pending.json").delete() }
        }
        scope.launch { scrobbleMutex.withLock { pendingQueue.clear() } }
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

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(32) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                if (v < 16) append('0')
                append(v.toString(16))
            }
        }
    }

    private fun signParams(params: Map<String, String>, secret: String): String {
        val sb = StringBuilder()
        params.toSortedMap().forEach { (k, v) -> sb.append(k).append(v) }
        sb.append(secret)
        return md5Hex(sb.toString())
    }

    private fun checkLastFmJson(code: Int, body: String, userHint: String = ""): JSONObject {
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: throw IllegalStateException("HTTP $code")
        if (json.has("error")) {
            val errCode = json.optInt("error")
            val en = AppStrings.current().isEn
            val msg = when (errCode) {
                4 -> if (en) "Invalid or expired auth token — tap Authorize again" else "Токен устарел — нажми «Авторизовать» ещё раз"
                6 -> if (en) "User «$userHint» not found on Last.fm" else "Пользователь «$userHint» не найден в Last.fm"
                9 -> if (en) "Last.fm session expired — please re-authorize" else "Сессия Last.fm устарела — авторизуйся заново"
                10 -> if (en) "Invalid Last.fm API key" else "Неверный API-ключ Last.fm"
                13 -> if (en) "Invalid Shared Secret (signature mismatch)" else "Неверный Shared Secret (ошибка подписи)"
                14 -> if (en) "Approve access in browser first, then tap Confirm" else "Сначала подтверди доступ в браузере, потом жми сюда"
                15 -> if (en) "Auth token expired — tap Authorize again" else "Токен истёк — нажми «Авторизовать» заново"
                17 -> if (en) "Recent tracks are hidden in Last.fm privacy settings" else "История профиля скрыта настройками приватности Last.fm"
                29 -> if (en) "Last.fm rate limit reached, try again in a minute" else "Лимит запросов Last.fm, попробуй через минуту"
                else -> json.optString("message", if (en) "Last.fm error (#$errCode)" else "Ошибка Last.fm (#$errCode)")
            }
            throw LastFmApiException(errCode, msg)
        }
        if (code !in 200..299) throw IllegalStateException("HTTP $code")
        return json
    }

    private fun getSigned(params: Map<String, String>, secret: String): JSONObject {
        val sig = signParams(params, secret)
        val qs = buildString {
            params.forEach { (k, v) -> append(enc(k)).append('=').append(enc(v)).append('&') }
            append("api_sig=").append(sig).append("&format=json")
        }
        val conn = (URL("https://ws.audioscrobbler.com/2.0/?$qs").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            requestMethod = "GET"
            useCaches = false
            setRequestProperty("User-Agent", "AIDJPlayer/1.3")
            setRequestProperty("Connection", "close")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            checkLastFmJson(code, respBody)
        } finally {
            conn.disconnect()
        }
    }

    private fun postSigned(params: Map<String, String>, secret: String): JSONObject {
        val sig = signParams(params, secret)
        val form = buildString {
            params.forEach { (k, v) -> append(enc(k)).append('=').append(enc(v)).append('&') }
            append("api_sig=").append(sig).append("&format=json")
        }
        val conn = (URL("https://ws.audioscrobbler.com/2.0/").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            requestMethod = "POST"
            doOutput = true
            useCaches = false
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            setRequestProperty("User-Agent", "AIDJPlayer/1.3")
            setRequestProperty("Connection", "close")
        }
        return try {
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            checkLastFmJson(code, respBody)
        } finally {
            conn.disconnect()
        }
    }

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
                setRequestProperty("User-Agent", "AIDJPlayer/1.3")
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
        val url = "https://ws.audioscrobbler.com/2.0/?method=$method&user=${enc(user)}&api_key=${enc(apiKey)}&format=json$extra"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 12_000
            requestMethod = "GET"
            useCaches = false
            setRequestProperty("User-Agent", "AIDJPlayer/1.3")
            setRequestProperty("Connection", "close")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            checkLastFmJson(code, respBody, userHint = user)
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

    private fun savePendingScrobbles(ctx: Context, list: List<PendingScrobble>) {
        runCatching {
            val arr = JSONArray()
            list.forEach {
                arr.put(
                    JSONObject()
                        .put("a", it.artist)
                        .put("t", it.title)
                        .put("al", it.album)
                        .put("ts", it.timestampSec)
                        .put("d", it.durationSec)
                )
            }
            File(ctx.filesDir, "lastfm_pending.json").writeText(arr.toString())
        }
    }

    private fun loadPendingScrobbles(ctx: Context): List<PendingScrobble> = runCatching {
        val f = File(ctx.filesDir, "lastfm_pending.json")
        if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            PendingScrobble(
                artist = o.optString("a"),
                title = o.optString("t"),
                album = o.optString("al"),
                timestampSec = o.optLong("ts"),
                durationSec = o.optInt("d")
            )
        }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
    }.getOrDefault(emptyList())

    private fun saveCache(ctx: Context, p: LastFmProfile) { runCatching {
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
        val target = File(ctx.filesDir, "lastfm_profile.json")
        val tmp = File(ctx.filesDir, "lastfm_profile.json.tmp")
        tmp.writeText(j.toString())
        if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
    } }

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
