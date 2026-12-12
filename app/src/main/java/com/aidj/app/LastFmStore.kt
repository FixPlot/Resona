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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

enum class LbStatsRange(
    val apiKey: String, val fallbackKey: String?, val days: Int, val ru: String, val en: String
) {
    WEEK("this_week", "week", 7, "1 нед", "1 week"),
    MONTH("this_month", "month", 30, "1 мес", "1 month"),
    QUARTER("quarter", null, 90, "3 мес", "3 months"),
    HALF_YEAR("half_yearly", null, 180, "6 мес", "6 months"),
    YEAR("this_year", "year", 365, "1 год", "1 year"),
    ALL_TIME("all_time", null, 0, "Всё время", "Overall")
}

@Immutable data class LastFmArtist(val name: String, val plays: Int)
@Immutable data class LastFmAlbum(
    val artist: String, val title: String, val plays: Int = 0, val caaMbid: String = "", val caaId: Long = 0L
)
@Immutable data class LastFmTrack(
    val artist: String, val title: String, val plays: Int = 0, val playedAtSec: Long = 0L,
    val album: String = "", val caaMbid: String = "", val caaId: Long = 0L
)
@Immutable data class LbActivityBucket(val label: String, val count: Int, val fromTs: Long = 0L)
@Immutable data class LbPeriodStats(
    val range: LbStatsRange = LbStatsRange.WEEK,
    val totalListens: Long = 0L, val totalArtists: Long = 0L, val totalAlbums: Long = 0L, val totalTracks: Long = 0L,
    val artists: List<LastFmArtist> = emptyList(), val albums: List<LastFmAlbum> = emptyList(),
    val tracks: List<LastFmTrack> = emptyList(), val activity: List<LbActivityBucket> = emptyList(),
    val isLocalEstimate: Boolean = false
)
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
    val isSyncing: Boolean = false, val error: String? = null, val profile: LastFmProfile? = null, val avatar: ImageBitmap? = null,
    val selectedRange: LbStatsRange = LbStatsRange.WEEK, val isStatsLoading: Boolean = false,
    val periodStats: LbPeriodStats? = null, val statsCache: Map<LbStatsRange, LbPeriodStats> = emptyMap(),
    val isLoadingMore: Boolean = false, val canLoadMoreRecent: Boolean = true
) { val isScrobbleAuthorized: Boolean get() = sessionKey.isNotBlank() }

object LastFmStore {
    private val _state = MutableStateFlow(LastFmUiState())
    val state = _state.asStateFlow()
    private class LbApiException(val code: Int, message: String) : IllegalStateException(message)
    private const val API = "https://api.listenbrainz.org"
    private const val UA = "Resona/5.2 (https://github.com/FixPlot/Resona)"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient by lazy { AppHttp.withTimeouts(10, 14, 14) }
    private var prefs: SharedPreferences? = null; private var appCtx: Context? = null
    private var syncJob: Job? = null; private var statsJob: Job? = null; private var nowPlayingJob: Job? = null
    private val scrobbleMutex = Mutex(); private val pendingQueue = ArrayList<PendingScrobble>()
    private val fileLock = Any()
    @Volatile private var authEpoch = 0L
    @Volatile private var activeTrackId = -1L; private var activeStartedSec = 0L; private var listenedMs = 0L
    private var lastTickRealtimeMs = 0L; private var lastTrackPosMs = 0L; private var scrobbledThisPlay = false
    @Volatile private var lastNowPlayingTrackId = -1L; @Volatile private var lastNowPlayingAtMs = 0L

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
            val initEst = cached?.let { estimatePeriodStats(LbStatsRange.WEEK, it.recentTracks, it.totalScrobbles) }
            _state.update { it.copy(profile = cached, pendingScrobblesCount = saved.size, periodStats = initEst) }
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
            val myEpoch = authEpoch
            val st = _state.value
            if (!st.scrobbleEnabled || !st.isScrobbleAuthorized || pendingQueue.isEmpty()) return
            var pendingDirty = false
            var removedSinceSave = 0
            var latestProfile: LastFmProfile? = null
            try {
                while (pendingQueue.isNotEmpty() && authEpoch == myEpoch) {
                    val cur = _state.value; if (!cur.scrobbleEnabled || !cur.isScrobbleAuthorized) break
                    val item = pendingQueue.first()
                    try {
                        submitListen(cur.sessionKey.trim(), "single", buildListenPayload(item.artist, item.title, item.album, item.durationSec * 1000L, item.timestampSec))
                        pendingQueue.removeAt(0)
                        pendingDirty = true
                        if (++removedSinceSave >= 5) {
                            savePendingScrobbles(ctx, pendingQueue)
                            pendingDirty = false
                            removedSinceSave = 0
                        }
                        var updatedProf: LastFmProfile? = null
                        _state.update { curSt ->
                            if (authEpoch != myEpoch) return@update curSt
                            val upd = curSt.profile?.let { p ->
                                p.copy(
                                    totalScrobbles = p.totalScrobbles + 1L,
                                    recentTracks = (listOf(LastFmTrack(item.artist, item.title, 0, item.timestampSec, item.album)) + p.recentTracks).take(1000)
                                )
                            }
                            updatedProf = upd
                            curSt.copy(pendingScrobblesCount = pendingQueue.size, lastScrobbled = "${item.artist} — ${item.title}", authError = null, profile = upd)
                        }
                        if (updatedProf != null) latestProfile = updatedProf
                        if (pendingQueue.isNotEmpty()) delay(300L)
                    } catch (e: LbApiException) {
                        if (e.code == 401) { handleInvalidSession(); break }
                        else if (e.code == 429 || e.code >= 500) break
                        else {
                            pendingQueue.removeAt(0)
                            pendingDirty = true
                            _state.update { it.copy(pendingScrobblesCount = pendingQueue.size) }
                        }
                    } catch (_: Exception) { break }
                }
            } finally {
                if (authEpoch == myEpoch) {
                    if (pendingDirty) savePendingScrobbles(ctx, pendingQueue)
                    latestProfile?.let { saveCache(ctx, it) }
                }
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
        val myEpoch = authEpoch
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
                val minWeekTs = (System.currentTimeMillis() / 1000L) - 8L * 86_400L
                val recent = fetchRecentListensPaginated(eu, tok, maxPages = 10, minTsSec = minWeekTs)
                val lovJ = getJson("/1/feedback/user/$eu/get-feedback?score=1&count=50&metadata=true", tok, true)
                val loved = parseLoved(lovJ)
                delay(180L)
                val artAllJ = getJson("/1/stats/user/$eu/artists?range=all_time&count=30", tok, true)
                val artMonJ = getJson("/1/stats/user/$eu/artists?range=this_month&count=15", tok, true)
                    ?: getJson("/1/stats/user/$eu/artists?range=month&count=15", tok, true)
                val trkAllJ = getJson("/1/stats/user/$eu/recordings?range=all_time&count=30", tok, true)
                delay(180L)
                val trkMonJ = getJson("/1/stats/user/$eu/recordings?range=this_month&count=15", tok, true)
                    ?: getJson("/1/stats/user/$eu/recordings?range=month&count=15", tok, true)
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
                    topArtistsMonth = parseArtists(artMonJ), topTracksOverall = parseRecordings(trkAllJ),
                    topTracksMonth = parseRecordings(trkMonJ), lovedTracks = loved
                )
                if (authEpoch != myEpoch) return@launch
                saveCache(ctx, prof)
                val curRange = _state.value.selectedRange
                _state.update { it.copy(username = user, sessionKey = tok, isSyncing = false, error = null, profile = prof, statsCache = emptyMap(), canLoadMoreRecent = prof.totalScrobbles > recent.size) }
                loadRangeStats(curRange, force = true)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val msg = e.message?.takeIf { it.isNotBlank() } ?: if (en) "ListenBrainz error" else "Ошибка ListenBrainz"
                _state.update { it.copy(isSyncing = false, error = if (silent) null else msg) }
            }
        }
    }
    fun loadRangeStats(range: LbStatsRange, force: Boolean = false) {
        val st = _state.value
        val user = st.profile?.username?.ifBlank { st.username } ?: st.username
        if (user.isBlank()) return
        if (!force) {
            st.statsCache[range]?.let { cached ->
                _state.update { it.copy(selectedRange = range, periodStats = cached, isStatsLoading = false) }
                return
            }
        }
        val est = st.profile?.let { estimatePeriodStats(range, it.recentTracks, it.totalScrobbles) }
        _state.update { it.copy(selectedRange = range, isStatsLoading = true, periodStats = it.statsCache[range] ?: est ?: it.periodStats) }
        statsJob?.cancel()
        statsJob = scope.launch {
            try {
                val tok = _state.value.sessionKey.trim()
                val eu = encPath(user)
                suspend fun fetchStat(kind: String, extra: String): JSONObject? {
                    val primary = getJson("/1/stats/user/$eu/$kind?range=${range.apiKey}$extra", tok, true)
                    if (primary != null) return primary
                    val fb = range.fallbackKey ?: return null
                    return getJson("/1/stats/user/$eu/$kind?range=$fb$extra", tok, true)
                }
                val artJ = fetchStat("artists", "&count=25")
                val relJ = fetchStat("releases", "&count=25")
                delay(160L)
                val recJ = fetchStat("recordings", "&count=25")
                val actJ = fetchStat("listening-activity", "")

                val artists = parseArtists(artJ)
                val albums = parseReleases(relJ)
                val tracks = parseRecordings(recJ)
                val rawAct = parseActivity(actJ, range)
                var recent = _state.value.profile?.recentTracks ?: emptyList()
                val totalAll = _state.value.profile?.totalScrobbles ?: 0L
                val weekFloor = (System.currentTimeMillis() / 1000L) - 8L * 86_400L
                val oldestRec = recent.lastOrNull()?.playedAtSec ?: 0L
                val needBackfill = recent.size in 85..950 && oldestRec > weekFloor && (totalAll == 0L || totalAll > recent.size)
                if (needBackfill && (range == LbStatsRange.WEEK || rawAct.isEmpty() || (artists.isEmpty() && tracks.isEmpty()))) {
                    val extra = fetchRecentListensPaginated(eu, tok, maxPages = 8, minTsSec = weekFloor, startMaxTs = oldestRec)
                    if (extra.isNotEmpty()) {
                        recent = mergeRecentTracks(recent, extra)
                        _state.value.profile?.copy(recentTracks = recent)?.let { upd ->
                            appCtx?.let { c -> saveCache(c, upd) }
                            _state.update { it.copy(profile = upd, canLoadMoreRecent = upd.totalScrobbles > recent.size) }
                        }
                    }
                }
                val fallback = estimatePeriodStats(range, recent, totalAll)

                val stats = if (artists.isEmpty() && albums.isEmpty() && tracks.isEmpty()) {
                    fallback
                } else {
                    val srvAct = if (range == LbStatsRange.WEEK && rawAct.size > 7) rawAct.takeLast(7) else rawAct
                    val actSum = srvAct.sumOf { it.count.toLong() }
                    val fbActSum = fallback.activity.sumOf { it.count.toLong() }
                    val useLiveWeek = range == LbStatsRange.WEEK && fbActSum > actSum
                    val finalAct = when {
                        useLiveWeek -> fallback.activity
                        srvAct.any { it.count > 0 } -> compressBuckets(srvAct, 10)
                        else -> fallback.activity
                    }
                    LbPeriodStats(
                        range = range,
                        totalListens = if (range == LbStatsRange.ALL_TIME && totalAll > 0L) totalAll else maxOf(actSum, if (useLiveWeek) fbActSum else 0L).takeIf { it > 0L } ?: fallback.totalListens,
                        totalArtists = artJ?.optJSONObject("payload")?.optLong("total_artist_count", 0L)?.takeIf { it > 0L } ?: artists.size.toLong(),
                        totalAlbums = relJ?.optJSONObject("payload")?.optLong("total_release_count", 0L)?.takeIf { it > 0L } ?: albums.size.toLong(),
                        totalTracks = recJ?.optJSONObject("payload")?.optLong("total_recording_count", 0L)?.takeIf { it > 0L } ?: tracks.size.toLong(),
                        artists = artists.ifEmpty { fallback.artists },
                        albums = albums.ifEmpty { fallback.albums },
                        tracks = tracks.ifEmpty { fallback.tracks },
                        activity = finalAct,
                        isLocalEstimate = false
                    )
                }
                _state.update { cur ->
                    val nextCache = cur.statsCache + (range to stats)
                    cur.copy(isStatsLoading = false, statsCache = nextCache, periodStats = if (cur.selectedRange == range) stats else cur.periodStats)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _state.update { it.copy(isStatsLoading = false) } }
        }
    }
    private fun estimatePeriodStats(range: LbStatsRange, recent: List<LastFmTrack>, totalAll: Long): LbPeriodStats {
        val nowSec = System.currentTimeMillis() / 1000L
        val cutoff = if (range.days > 0) nowSec - range.days * 86_400L else 0L
        val filtered = recent.filter { it.playedAtSec == 0L || it.playedAtSec >= cutoff }.ifEmpty { if (range == LbStatsRange.ALL_TIME) recent else emptyList() }
        val artMap = LinkedHashMap<String, Pair<String, Int>>()
        val albMap = LinkedHashMap<String, LastFmAlbum>()
        val trkMap = LinkedHashMap<String, LastFmTrack>()
        for (t in filtered) {
            val ak = t.artist.lowercase(Locale.ROOT)
            if (ak.isNotBlank()) artMap[ak] = (artMap[ak]?.first ?: t.artist) to ((artMap[ak]?.second ?: 0) + 1)
            if (t.album.isNotBlank()) {
                val blk = "$ak::${t.album.lowercase(Locale.ROOT)}"
                val prev = albMap[blk]
                albMap[blk] = if (prev == null) LastFmAlbum(t.artist, t.album, 1, t.caaMbid, t.caaId) else prev.copy(plays = prev.plays + 1)
            }
            val tk = "$ak::${t.title.lowercase(Locale.ROOT)}"
            val prevT = trkMap[tk]
            trkMap[tk] = if (prevT == null) t.copy(plays = 1) else prevT.copy(plays = prevT.plays + 1)
        }
        val artists = artMap.values.sortedByDescending { it.second }.take(25).map { LastFmArtist(it.first, it.second) }
        val albums = albMap.values.sortedByDescending { it.plays }.take(25)
        val tracks = trkMap.values.sortedByDescending { it.plays }.take(25)
        val loc = if (AppStrings.current().isEn) Locale.US else Locale("ru")
        val cal = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val todayStartS = cal.timeInMillis / 1000L
        val spanDays = if (range == LbStatsRange.WEEK) 7 else {
            val oldestInRange = filtered.mapNotNull { it.playedAtSec.takeIf { ts -> ts > 0L } }.minOrNull() ?: todayStartS
            val rawDays = ((todayStartS - oldestInRange) / 86_400L).toInt() + 1
            rawDays.coerceIn(7, if (range.days > 0) range.days.coerceAtMost(30) else 30)
        }
        val rawDaysList = ArrayList<LbActivityBucket>(spanDays)
        val dayFmt = SimpleDateFormat(if (spanDays <= 7) "EEE" else "d.MM", loc)
        for (d in (spanDays - 1) downTo 0) {
            val c = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -d) }
            val startS = c.timeInMillis / 1000L; val endS = startS + 86_400L
            val cnt = recent.count { it.playedAtSec in startS until endS }
            rawDaysList.add(LbActivityBucket(dayFmt.format(c.time).replaceFirstChar { it.uppercase(loc) }.take(4), cnt, startS))
        }
        val act = if (rawDaysList.size > 10) compressBuckets(rawDaysList, 10) else rawDaysList
        val total = if (range == LbStatsRange.ALL_TIME && totalAll > filtered.size) totalAll else filtered.size.toLong()
        return LbPeriodStats(range, total, artists.size.toLong(), albums.size.toLong(), tracks.size.toLong(), artists, albums, tracks, act, isLocalEstimate = true)
    }
    private suspend fun fetchRecentListensPaginated(
        eu: String, tok: String, maxPages: Int, minTsSec: Long = 0L, startMaxTs: Long? = null
    ): List<LastFmTrack> {
        val out = ArrayList<LastFmTrack>(maxPages * 100)
        val seen = HashSet<String>(maxPages * 100)
        var maxTs = startMaxTs
        for (page in 0 until maxPages) {
            val path = if (maxTs == null) "/1/user/$eu/listens?count=100" else "/1/user/$eu/listens?count=100&max_ts=$maxTs"
            val j = getJson(path, tok, true) ?: break
            val batch = parseRecent(j)
            if (batch.isEmpty()) break
            for (t in batch) {
                if (seen.add("${t.playedAtSec}::${t.artist}::${t.title}")) out.add(t)
            }
            val oldest = batch.minOfOrNull { it.playedAtSec } ?: 0L
            if (oldest <= 0L || (maxTs != null && oldest >= maxTs)) break
            maxTs = oldest
            if (batch.size < 95) break
            if (page >= 1 && minTsSec > 0L && oldest < minTsSec) break
            delay(120L)
        }
        return out
    }
    private fun mergeRecentTracks(base: List<LastFmTrack>, extra: List<LastFmTrack>): List<LastFmTrack> {
        val seen = HashSet<String>(base.size + extra.size)
        val out = ArrayList<LastFmTrack>(base.size + extra.size)
        for (t in base) if (seen.add("${t.playedAtSec}::${t.artist}::${t.title}")) out.add(t)
        for (t in extra) if (seen.add("${t.playedAtSec}::${t.artist}::${t.title}")) out.add(t)
        return out.take(1000)
    }
    fun loadMoreRecentListens() {
        val st = _state.value
        val prof = st.profile ?: return
        if (st.isLoadingMore || !st.canLoadMoreRecent) return
        val oldest = prof.recentTracks.lastOrNull()?.playedAtSec ?: 0L
        if (oldest <= 0L) { _state.update { it.copy(canLoadMoreRecent = false) }; return }
        _state.update { it.copy(isLoadingMore = true) }
        scope.launch {
            try {
                val eu = encPath(prof.username)
                val extra = fetchRecentListensPaginated(eu, st.sessionKey.trim(), maxPages = 3, minTsSec = 0L, startMaxTs = oldest)
                if (extra.isEmpty()) {
                    _state.update { it.copy(isLoadingMore = false, canLoadMoreRecent = false) }
                } else {
                    val merged = mergeRecentTracks(prof.recentTracks, extra)
                    val upd = prof.copy(recentTracks = merged)
                    appCtx?.let { saveCache(it, upd) }
                    val curRange = _state.value.selectedRange
                    val est = if (_state.value.periodStats?.isLocalEstimate == true) estimatePeriodStats(curRange, merged, upd.totalScrobbles) else null
                    _state.update { cur ->
                        cur.copy(
                            isLoadingMore = false,
                            profile = upd,
                            canLoadMoreRecent = extra.size >= 95 && merged.size < 1000 && (upd.totalScrobbles == 0L || upd.totalScrobbles > merged.size),
                            periodStats = est ?: cur.periodStats
                        )
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { _state.update { it.copy(isLoadingMore = false) } }
        }
    }
    private fun compressBuckets(list: List<LbActivityBucket>, maxBars: Int): List<LbActivityBucket> {
        if (list.size <= maxBars) return list
        val stripped = list.dropWhile { it.count == 0 }
        val trimmed = if (stripped.size >= 7) stripped else list.takeLast(maxBars)
        if (trimmed.size <= maxBars) return trimmed
        val step = (trimmed.size + maxBars - 1) / maxBars
        return trimmed.chunked(step).map { ch -> LbActivityBucket(ch.first().label, ch.sumOf { it.count }, ch.first().fromTs) }
    }
    fun importCredentials(user: String, apiKey: String, apiSecret: String, sessionKey: String, scrobbleEnabled: Boolean) {
        prefs?.edit()?.putString("user", user.trim())?.putString("token", sessionKey.trim())?.putBoolean("scrobble_on", scrobbleEnabled)?.apply()
        _state.update { it.copy(username = user.trim(), sessionKey = sessionKey.trim(), scrobbleEnabled = scrobbleEnabled) }
        if (user.isNotBlank() || sessionKey.isNotBlank()) sync(user, sessionKey, silent = true)
    }
    fun disconnect() {
        authEpoch++
        syncJob?.cancel(); statsJob?.cancel(); nowPlayingJob?.cancel(); prefs?.edit()?.clear()?.apply()
        val ctx = appCtx
        scope.launch {
            scrobbleMutex.withLock {
                pendingQueue.clear()
                synchronized(fileLock) {
                    ctx?.let {
                        runCatching { File(it.filesDir, "lb_profile.json").delete() }
                        runCatching { File(it.filesDir, "lb_pending.json").delete() }
                    }
                }
            }
        }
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
                if (p.topArtistsMonth.any { it.name.equals(tr.artist, true) }) h.add("в топе месяца")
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
            val mp = m.optJSONObject("mbid_mapping")
            val cm = mp?.optString("caa_release_mbid").orEmpty().ifBlank { mp?.optString("release_mbid").orEmpty() }
            if (t.isEmpty()) null else LastFmTrack(a, t, 0, o.optLong("listened_at", 0L), m.optString("release_name").trim(), cm, mp?.optLong("caa_id", 0L) ?: 0L)
        }
    }
    private fun parseLoved(root: JSONObject?): List<LastFmTrack> {
        val arr = root?.optJSONArray("feedback") ?: root?.optJSONObject("payload")?.optJSONArray("feedback") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val m = o.optJSONObject("track_metadata") ?: return@mapNotNull null
            val t = m.optString("track_name").trim(); val a = m.optString("artist_name").trim()
            val mp = m.optJSONObject("mbid_mapping")
            if (t.isEmpty()) null else LastFmTrack(a, t, 0, o.optLong("created", 0L), m.optString("release_name").trim(), mp?.optString("caa_release_mbid").orEmpty(), mp?.optLong("caa_id", 0L) ?: 0L)
        }
    }
    private fun parseArtists(root: JSONObject?): List<LastFmArtist> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("artists") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> val o = arr.optJSONObject(i) ?: return@mapNotNull null; val n = o.optString("artist_name").trim(); if (n.isEmpty()) null else LastFmArtist(n, o.optInt("listen_count", 0)) }
    }
    private fun parseReleases(root: JSONObject?): List<LastFmAlbum> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("releases") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> val o = arr.optJSONObject(i) ?: return@mapNotNull null; val t = o.optString("release_name").trim(); if (t.isEmpty()) null else LastFmAlbum(o.optString("artist_name").trim(), t, o.optInt("listen_count", 0), o.optString("caa_release_mbid").ifBlank { o.optString("release_mbid") }, o.optLong("caa_id", 0L)) }
    }
    private fun parseRecordings(root: JSONObject?): List<LastFmTrack> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("recordings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> val o = arr.optJSONObject(i) ?: return@mapNotNull null; val t = o.optString("track_name").trim(); if (t.isEmpty()) null else LastFmTrack(o.optString("artist_name").trim(), t, o.optInt("listen_count", 0), 0L, o.optString("release_name").trim(), o.optString("caa_release_mbid").ifBlank { o.optString("release_mbid") }, o.optLong("caa_id", 0L)) }
    }
    private fun parseActivity(root: JSONObject?, range: LbStatsRange): List<LbActivityBucket> {
        val arr = root?.optJSONObject("payload")?.optJSONArray("listening_activity") ?: return emptyList()
        val loc = if (AppStrings.current().isEn) Locale.US else Locale("ru")
        val fmt = SimpleDateFormat(when (range) { LbStatsRange.WEEK -> "EEE"; LbStatsRange.MONTH -> "d"; LbStatsRange.ALL_TIME -> "yyyy"; else -> "MMM" }, loc)
        return (0 until arr.length()).mapNotNull { i -> val o = arr.optJSONObject(i) ?: return@mapNotNull null; val ts = o.optLong("from_ts", 0L); LbActivityBucket(if (ts > 0L) fmt.format(Date(ts * 1000L)).replaceFirstChar { it.uppercase() }.take(4) else o.optString("time_range").take(4), o.optInt("listen_count", 0), ts) }
    }
    private fun savePendingScrobbles(ctx: Context, list: List<PendingScrobble>) { synchronized(fileLock) { runCatching { val f = File(ctx.filesDir, "lb_pending.json"); val tmp = File(ctx.filesDir, "lb_pending.json.tmp"); tmp.writeText(JSONArray().apply { list.forEach { put(JSONObject().put("a", it.artist).put("t", it.title).put("al", it.album).put("ts", it.timestampSec).put("d", it.durationSec)) } }.toString()); if (!tmp.renameTo(f)) { tmp.copyTo(f, true); tmp.delete() } } } }
    private fun loadPendingScrobbles(ctx: Context): List<PendingScrobble> = runCatching {
        val f = File(ctx.filesDir, "lb_pending.json"); if (!f.exists()) return emptyList()
        val arr = JSONArray(f.readText())
        List(arr.length()) { i -> val o = arr.getJSONObject(i); PendingScrobble(o.optString("a"), o.optString("t"), o.optString("al"), o.optLong("ts"), o.optInt("d")) }.filter { it.artist.isNotBlank() && it.title.isNotBlank() }
    }.getOrDefault(emptyList())
    private fun saveCache(ctx: Context, p: LastFmProfile) { synchronized(fileLock) { runCatching {
        val j = JSONObject().put("u", p.username).put("sc", p.totalScrobbles).put("ac", p.artistCount).put("alc", p.albumCount).put("tc", p.trackCount).put("at", p.syncedAtMs)
            .put("rec", tracksToJson(p.recentTracks)).put("aa", artistsToJson(p.topArtistsOverall)).put("am", artistsToJson(p.topArtistsMonth))
            .put("ta", tracksToJson(p.topTracksOverall)).put("tm", tracksToJson(p.topTracksMonth)).put("lov", tracksToJson(p.lovedTracks))
        val target = File(ctx.filesDir, "lb_profile.json"); val tmp = File(ctx.filesDir, "lb_profile.json.tmp")
        tmp.writeText(j.toString()); if (!tmp.renameTo(target)) { tmp.copyTo(target, true); tmp.delete() }
    } } }
    private fun loadCache(ctx: Context): LastFmProfile? = runCatching {
        val f = File(ctx.filesDir, "lb_profile.json"); if (!f.exists()) return null
        val j = JSONObject(f.readText())
        LastFmProfile(j.optString("u"), "", j.optLong("sc"), j.optLong("ac"), j.optLong("alc"), j.optLong("tc"), j.optLong("at"),
            jsonToTracks(j.optJSONArray("rec")), jsonToArtists(j.optJSONArray("aa")), jsonToArtists(j.optJSONArray("am")),
            jsonToTracks(j.optJSONArray("ta")), jsonToTracks(j.optJSONArray("tm")), jsonToTracks(j.optJSONArray("lov")))
    }.getOrNull()
    private fun artistsToJson(l: List<LastFmArtist>) = JSONArray().apply { l.forEach { put(JSONObject().put("n", it.name).put("p", it.plays)) } }
    private fun jsonToArtists(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { i -> val o = a.getJSONObject(i); LastFmArtist(o.optString("n"), o.optInt("p")) }
    private fun tracksToJson(l: List<LastFmTrack>) = JSONArray().apply { l.forEach { put(JSONObject().put("a", it.artist).put("t", it.title).put("p", it.plays).put("u", it.playedAtSec).put("al", it.album).put("cm", it.caaMbid)) } }
    private fun jsonToTracks(a: JSONArray?) = if (a == null) emptyList() else List(a.length()) { i -> val o = a.getJSONObject(i); LastFmTrack(o.optString("a"), o.optString("t"), o.optInt("p"), o.optLong("u"), o.optString("al"), o.optString("cm")) }
}
