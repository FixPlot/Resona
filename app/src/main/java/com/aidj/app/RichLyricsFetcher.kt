package com.aidj.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object RichLyricsFetcher {
    private const val HTTPS = "https" + "://"
    private const val UA = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36"

    private val KPOE_HOSTS = listOf(
        "lyricsplus.atomix.one",
        "lyricsplus.binimum.org",
        "lyricsplus.prjktla.workers.dev",
        "lyricsplus-seven.vercel.app"
    )
    private const val ITUNES_HOST = "itunes.apple.com"
    private const val PAX_HOST = "lyrics.paxsenix.org"
    private const val SONGLINK_HOST = "api.song.link"
    private const val SPICY_HOST = "api.spicylyrics.org"
    private const val LRCLIB_HOST = "lrclib.net"

    private data class AppleMeta(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationSec: Int,
        val trackUrl: String
    )

    private val deadHostUntil = ConcurrentHashMap<String, Long>()
    private val appleMetaCache = ConcurrentHashMap<Long, AppleMeta>()
    private val appleMetaMiss = ConcurrentHashMap.newKeySet<Long>()
    private val spotifyIdCache = ConcurrentHashMap<String, String>()
    private val spotifyIdMiss = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var preferredKpoeHost: String? = null
    @Volatile var lastDiagnostic: String = ""
        private set

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private data class HttpRes(val code: Int, val body: String?)

    fun resetDeadHosts() {
        deadHostUntil.clear()
        appleMetaCache.clear()
        appleMetaMiss.clear()
        spotifyIdCache.clear()
        spotifyIdMiss.clear()
    }

    fun noteKeptExisting() {
        val prev = lastDiagnostic
        lastDiagnostic = if (prev.isNotBlank() && !prev.startsWith("kept")) "kept · $prev" else "kept"
    }

    private fun orderedKpoeHosts(): List<String> {
        val pref = preferredKpoeHost ?: return KPOE_HOSTS
        return listOf(pref) + KPOE_HOSTS.filter { it != pref }
    }

    private fun anyKpoeAlive(): Boolean = KPOE_HOSTS.any { isHostAlive(it) }

    private fun isHostAlive(host: String): Boolean {
        val until = deadHostUntil[host] ?: return true
        return System.currentTimeMillis() >= until
    }

    private fun markHostDead(host: String, ttlMs: Long = 2L * 60L * 1000L) {
        deadHostUntil[host] = System.currentTimeMillis() + ttlMs
    }

    private fun handleErrorCode(host: String, code: Int) {
        when {
            code == 402 -> markHostDead(host, 15L * 60L * 1000L)
            code == 401 || code == 403 || code == 429 || code >= 500 -> markHostDead(host)
        }
    }

    private fun httpGet(host: String, pathAndQuery: String, extraHeaders: Map<String, String> = emptyMap()): HttpRes {
        if (!isHostAlive(host)) return HttpRes(-2, null)
        return try {
            val rb = Request.Builder()
                .url(HTTPS + host + pathAndQuery)
                .header("User-Agent", UA)
                .header("Accept", "application/json, text/plain, */*")
            extraHeaders.forEach { (k, v) -> rb.header(k, v) }
            client.newCall(rb.build()).execute().use { r ->
                val code = r.code
                val body = if (r.isSuccessful) r.body?.string() else null
                handleErrorCode(host, code)
                HttpRes(code, body)
            }
        } catch (_: Exception) {
            markHostDead(host)
            HttpRes(-1, null)
        }
    }

    private fun httpPost(host: String, pathAndQuery: String, jsonBody: String, extraHeaders: Map<String, String> = emptyMap()): HttpRes {
        if (!isHostAlive(host)) return HttpRes(-2, null)
        return try {
            val rb = Request.Builder()
                .url(HTTPS + host + pathAndQuery)
                .header("User-Agent", UA)
                .header("Accept", "application/json, text/plain, */*")
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            extraHeaders.forEach { (k, v) -> rb.header(k, v) }
            client.newCall(rb.build()).execute().use { r ->
                val code = r.code
                val body = if (r.isSuccessful) r.body?.string() else null
                handleErrorCode(host, code)
                HttpRes(code, body)
            }
        } catch (_: Exception) {
            markHostDead(host)
            HttpRes(-1, null)
        }
    }

    private fun splitArtists(raw: String): List<String> =
        raw.split(Regex("""\s*(?:,|&|;|/|\+|×|\bfeat\.?\b|\bft\.?\b|\bwith\b|\bx\b)\s*""", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("Unknown", true) }
            .distinct()

    private fun artistMatchScore(wantRaw: String, wantParts: List<String>, gotArtist: String): Int {
        val wantNorm = normMatch(wantRaw)
        val gotNorm = normMatch(gotArtist)
        if (wantNorm.isEmpty() || gotNorm.isEmpty()) return 0
        if (gotNorm == wantNorm) return 50
        val gotParts = splitArtists(gotArtist).map { normMatch(it) }.filter { it.isNotEmpty() }
        val wantNormParts = wantParts.map { normMatch(it) }.filter { it.isNotEmpty() }
        if (wantNormParts.isEmpty()) return 0

        var matched = 0
        for (wp in wantNormParts) {
            if (gotNorm.contains(wp) || gotParts.any { gp -> gp == wp || gp.contains(wp) || wp.contains(gp) }) {
                matched++
            }
        }
        return when {
            matched == wantNormParts.size -> 46
            matched > 0 -> 30
            else -> -18
        }
    }

    private fun hasCyrillic(track: Track): Boolean =
        track.title.any { it in '\u0400'..'\u04FF' } || track.artist.any { it in '\u0400'..'\u04FF' }

    private fun resolveAppleMeta(track: Track): AppleMeta? {
        appleMetaCache[track.id]?.let { return it }
        if (appleMetaMiss.contains(track.id)) return null

        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val artists = splitArtists(rawArtist)
        val firstArtist = artists.firstOrNull().orEmpty()
        if (firstArtist.isBlank() || clTitle.isBlank() || firstArtist.equals("Unknown", true)) return null

        val countries = if (hasCyrillic(track)) listOf("RU", "US") else listOf("US")
        val terms = LinkedHashSet<String>().apply {
            add("$rawArtist $rawTitle")
            add("$firstArtist $clTitle")
            if (artists.size >= 2) add("${artists[1]} $clTitle")
        }

        val wantRawTitle = normMatch(rawTitle)
        val wantTitle = normMatch(clTitle)
        val wantDurSec = (track.durationMs / 1000L).toInt()

        var bestScore = 0
        var bestMeta: AppleMeta? = null

        for (cc in countries) {
            for (term in terms) {
                val res = httpGet(ITUNES_HOST, "/search?term=" + enc(term) + "&media=music&entity=song&country=$cc&limit=10")
                val body = res.body ?: continue
                val arr = runCatching { JSONObject(body).optJSONArray("results") }.getOrNull() ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val tid = o.optLong("trackId", 0L).takeIf { it > 0L }?.toString() ?: continue
                    val sName = o.optString("trackName", "").trim()
                    val sArtist = o.optString("artistName", "").trim()
                    if (sName.isEmpty() || sArtist.isEmpty()) continue
                    val sAlbum = o.optString("collectionName", "").trim()
                    val sUrl = o.optString("trackViewUrl", "").trim()
                    val dSec = (o.optLong("trackTimeMillis", 0L) / 1000L).toInt()

                    val sRawNorm = normMatch(sName)
                    val sCleanNorm = normMatch(cleanTitle(sName))
                    var score = when {
                        sRawNorm == wantRawTitle -> 75
                        sCleanNorm == wantTitle -> 62
                        sCleanNorm.contains(wantTitle) || wantTitle.contains(sCleanNorm) -> 36
                        else -> continue
                    }
                    score += artistMatchScore(rawArtist, artists, sArtist)
                    if (wantDurSec > 20 && dSec > 20) {
                        val diff = abs(dSec - wantDurSec)
                        score += when {
                            diff <= 3 -> 28
                            diff <= 8 -> 14
                            diff <= 16 -> 0
                            else -> -45
                        }
                    }
                    if (score > bestScore) {
                        bestScore = score
                        bestMeta = AppleMeta(tid, sName, sArtist, sAlbum, dSec, sUrl)
                    }
                }
                if (bestScore >= 120) break
            }
            if (bestScore >= 100) break
        }

        return if (bestMeta != null && bestScore >= 65) {
            appleMetaCache[track.id] = bestMeta
            bestMeta
        } else {
            appleMetaMiss.add(track.id)
            null
        }
    }

    private fun resolveSpotifyId(meta: AppleMeta, isCyr: Boolean, log: MutableList<String>): String? {
        if (meta.trackUrl.isBlank()) return null
        spotifyIdCache[meta.trackId]?.let { return it }
        if (spotifyIdMiss.contains(meta.trackId)) return null

        val cleanUrl = meta.trackUrl.substringBefore("&uo=")
        val countries = if (isCyr) listOf("RU", "US") else listOf("US")
        var lastCode = 0
        for (cc in countries) {
            val res = httpGet(SONGLINK_HOST, "/v1-alpha.1/links?url=" + enc(cleanUrl) + "&userCountry=$cc")
            lastCode = res.code
            val body = res.body ?: continue
            val spId = runCatching {
                val root = JSONObject(body)
                val byPlat = root.optJSONObject("linksByPlatform")?.optJSONObject("spotify")?.optString("url").orEmpty()
                Regex("""/track/([A-Za-z0-9]{20,24})""").find(byPlat)?.groupValues?.get(1)?.let { return@runCatching it }
                val entities = root.optJSONObject("entitiesByUniqueId") ?: return@runCatching null
                val keys = entities.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k.startsWith("SPOTIFY_SONG::")) {
                        val id = entities.optJSONObject(k)?.optString("id")?.trim().orEmpty()
                        if (id.length >= 16) return@runCatching id
                    }
                }
                null
            }.getOrNull()
            if (!spId.isNullOrBlank()) {
                spotifyIdCache[meta.trackId] = spId
                return spId
            }
        }
        spotifyIdMiss.add(meta.trackId)
        log.add("SpId:$lastCode")
        return null
    }

    private fun buildKpoeQueries(
        track: Track,
        appleMeta: AppleMeta?,
        sources: String,
        maxQueries: Int = 6
    ): List<String> {
        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val artists = splitArtists(rawArtist)
        val clArtist = artists.firstOrNull().orEmpty()
        if (clArtist.isBlank() || clTitle.isBlank() || clArtist.equals("Unknown", true)) return emptyList()

        val rawDurSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val rawAlbum = track.album.trim()

        fun qs(t: String, a: String, alb: String, dur: Int?): String = buildString {
            append("/v2/lyrics/get?title=").append(enc(t))
            append("&artist=").append(enc(a))
            if (alb.isNotEmpty()) append("&album=").append(enc(alb))
            if (dur != null && dur > 10) append("&duration=").append(dur)
            if (sources.isNotEmpty()) append("&source=").append(sources)
        }

        val out = LinkedHashSet<String>()
        if (appleMeta != null) {
            val aDur = appleMeta.durationSec.takeIf { it > 10 } ?: rawDurSec
            out.add(qs(appleMeta.title, appleMeta.artist, appleMeta.album, aDur))
            if (appleMeta.title != rawTitle || appleMeta.artist != rawArtist) {
                out.add(qs(appleMeta.title, appleMeta.artist, "", null))
            }
        }
        out.add(qs(rawTitle, rawArtist, rawAlbum, rawDurSec))
        if (rawArtist.contains(",")) {
            val ampArtist = rawArtist.replace(Regex("""\s*,\s*"""), " & ")
            out.add(qs(appleMeta?.title ?: rawTitle, ampArtist, "", rawDurSec))
        }
        if (!clArtist.equals(rawArtist, true)) {
            out.add(qs(appleMeta?.title ?: rawTitle, clArtist, rawAlbum, rawDurSec))
        }
        if (artists.size >= 2) {
            out.add(qs(appleMeta?.title ?: clTitle, artists[1], "", rawDurSec))
        }
        if (!clTitle.equals(rawTitle, true)) {
            out.add(qs(clTitle, clArtist, "", rawDurSec))
        }
        out.add(qs(appleMeta?.title ?: clTitle, clArtist, "", null))
        return out.take(maxQueries)
    }

    fun fetchRichOnly(track: Track, spotifyIdHint: String? = null): TrackLyrics? {
        val log = ArrayList<String>(8)

        // 1. Fast path on alive KPoe mirrors
        if (anyKpoeAlive()) {
            queryKpoe(track, null, "apple,lyricsplus,musixmatch-word", richOnly = true, maxQueries = 2, log = log, tag = "KPoe")?.let {
                lastDiagnostic = "${it.syncType.name} · ${it.source}"
                return it
            }
        }

        // 2. Canonical Apple/iTunes metadata (RU Cyrillic ё, album, exact Apple trackId)
        val appleMeta = resolveAppleMeta(track)

        // 3. Separate KPoe providers (only while at least 1 mirror is alive)
        if (anyKpoeAlive()) {
            if (appleMeta != null) {
                queryKpoe(track, appleMeta, "apple", richOnly = true, maxQueries = 2, log = log, tag = "KPoeAp")?.let {
                    lastDiagnostic = "${it.syncType.name} · ${it.source}"
                    return it
                }
            }
            if (anyKpoeAlive()) {
                queryKpoe(track, appleMeta, "lyricsplus", richOnly = true, maxQueries = 4, log = log, tag = "LPlus")?.let {
                    lastDiagnostic = "${it.syncType.name} · ${it.source}"
                    return it
                }
            }
            if (anyKpoeAlive()) {
                queryKpoe(track, appleMeta, "musixmatch-word", richOnly = true, maxQueries = 4, log = log, tag = "MXW")?.let {
                    lastDiagnostic = "${it.syncType.name} · ${it.source}"
                    return it
                }
            }
        }

        // 4. Paxsenix Apple Music (direct trackId first)
        queryPaxsenixApple(track, appleMeta, richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }

        // 5. Spicy Lyrics backend via FLAC Spotify ID or song.link
        val spId = spotifyIdHint?.takeIf { it.length >= 16 }
            ?: appleMeta?.let { resolveSpotifyId(it, hasCyrillic(track), log) }
        if (!spId.isNullOrBlank()) {
            querySpicyLyrics(spId, richOnly = true, log = log)?.let {
                lastDiagnostic = "${it.syncType.name} · ${it.source}"
                return it
            }
        }

        lastDiagnostic = log.joinToString(" | ").ifEmpty { "no rich" }
        return null
    }

    fun fetchBestOnline(track: Track, spotifyIdHint: String? = null): TrackLyrics? {
        val log = ArrayList<String>(8)
        var bestLine: TrackLyrics? = null
        var bestPlain: TrackLyrics? = null

        fun consider(res: TrackLyrics?): TrackLyrics? {
            if (res == null || !res.hasLyrics) return null
            if (res.isRichSynced) {
                lastDiagnostic = "${res.syncType.name} · ${res.source}"
                return res
            }
            if (res.isSynced && bestLine == null) bestLine = res
            else if (!res.isSynced && bestPlain == null) bestPlain = res
            return null
        }

        // 1. Fast path KPoe
        if (anyKpoeAlive()) {
            consider(queryKpoe(track, null, "apple,lyricsplus,musixmatch-word", richOnly = false, maxQueries = 2, log = log, tag = "KPoe"))?.let { return it }
        }

        // 2. Canonical Apple/iTunes metadata
        val appleMeta = resolveAppleMeta(track)

        // 3. Canonical Apple + unmasked LyricsPlus + Musixmatch-word
        if (anyKpoeAlive()) {
            if (appleMeta != null) {
                consider(queryKpoe(track, appleMeta, "apple", richOnly = false, maxQueries = 2, log = log, tag = "KPoeAp"))?.let { return it }
            }
            if (anyKpoeAlive()) {
                consider(queryKpoe(track, appleMeta, "lyricsplus", richOnly = false, maxQueries = 4, log = log, tag = "LPlus"))?.let { return it }
            }
            if (anyKpoeAlive()) {
                consider(queryKpoe(track, appleMeta, "musixmatch-word", richOnly = false, maxQueries = 4, log = log, tag = "MXW"))?.let { return it }
            }
        }

        // 4. Paxsenix Apple Music (direct trackId first)
        consider(queryPaxsenixApple(track, appleMeta, richOnly = false, log = log))?.let { return it }

        // 5. Spicy Lyrics backend via FLAC Spotify ID or song.link
        val spId = spotifyIdHint?.takeIf { it.length >= 16 }
            ?: appleMeta?.let { resolveSpotifyId(it, hasCyrillic(track), log) }
        if (!spId.isNullOrBlank()) {
            consider(querySpicyLyrics(spId, richOnly = false, log = log))?.let { return it }
        }

        // 6. KPoe line-sync providers if still no synced lyrics
        if (bestLine == null && anyKpoeAlive()) {
            consider(queryKpoe(track, appleMeta, "musixmatch,spotify", richOnly = false, maxQueries = 3, log = log, tag = "MXLine"))?.let { return it }
        }

        if (bestLine != null) {
            lastDiagnostic = log.joinToString(" | ").ifEmpty { "line only" }
            return bestLine
        }

        // 7. LRCLIB fallback
        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val lrcRaw = (if (appleMeta != null) fetchLrclib(cleanArtist(appleMeta.artist), cleanTitle(appleMeta.title), appleMeta.album, appleMeta.durationSec.takeIf { it > 10 } ?: durSec) else null)
            ?: fetchLrclib(cleanArtist(track.artist), cleanTitle(track.title), track.album.trim(), durSec)
        if (lrcRaw != null) {
            val parsedLrc = LyricsParsers.parseLrc(lrcRaw, "LRCLIB")
            if (parsedLrc.hasLyrics && (parsedLrc.isSynced || bestPlain == null)) {
                lastDiagnostic = log.joinToString(" | ").ifEmpty { "no rich" }
                return parsedLrc
            }
        }

        if (bestPlain != null) {
            lastDiagnostic = log.joinToString(" | ").ifEmpty { "plain only" }
            return bestPlain
        }

        lastDiagnostic = log.joinToString(" | ").ifEmpty { "not found" }
        return null
    }

    private fun queryKpoe(
        track: Track,
        appleMeta: AppleMeta?,
        sources: String,
        richOnly: Boolean,
        maxQueries: Int,
        log: MutableList<String>,
        tag: String
    ): TrackLyrics? {
        val queries = buildKpoeQueries(track, appleMeta, sources, maxQueries)
        if (queries.isEmpty()) return null
        var bestLine: TrackLyrics? = null
        var bestPlain: TrackLyrics? = null
        var any200 = false
        var lastCode = 0
        val hosts = orderedKpoeHosts()

        for (qs in queries) {
            if (!anyKpoeAlive()) break
            var validMirrors = 0
            for (host in hosts) {
                val res = httpGet(host, qs)
                if (res.code == -2) continue
                lastCode = res.code
                if (res.code == 404) {
                    validMirrors++
                    if (validMirrors >= 2) break
                    continue
                }
                val body = res.body
                if (body == null) {
                    // Server error (402/403/5xx/timeout) -> skip immediately and try remaining alive mirrors!
                    continue
                }
                validMirrors++
                any200 = true
                val parsed = LyricsParsers.parseAuto(body, "LyricsPlus")
                if (parsed.hasLyrics) {
                    if (parsed.isRichSynced) {
                        preferredKpoeHost = host
                        return parsed
                    }
                    if (!richOnly) {
                        if (parsed.isSynced && bestLine == null) bestLine = parsed
                        else if (!parsed.isSynced && bestPlain == null) bestPlain = parsed
                    }
                }
                if (validMirrors >= 2) break
            }
        }
        val statusTag = when {
            bestLine != null -> "$tag:line"
            any200 -> "$tag:plain"
            lastCode == 0 -> "$tag:dead"
            else -> "$tag:$lastCode"
        }
        log.add(statusTag)
        return if (richOnly) null else (bestLine ?: bestPlain)
    }

    private fun queryPaxsenixApple(
        track: Track,
        appleMeta: AppleMeta?,
        richOnly: Boolean,
        log: MutableList<String>
    ): TrackLyrics? {
        var bestLine: TrackLyrics? = null

        if (appleMeta != null && appleMeta.trackId.isNotBlank()) {
            val lyrRes = httpGet(PAX_HOST, "/apple-music/lyrics?id=" + enc(appleMeta.trackId))
            val body = lyrRes.body?.trim()
            if (!body.isNullOrEmpty()) {
                val parsed = LyricsParsers.parseAuto(body, "Apple Music")
                if (parsed.hasLyrics) {
                    if (parsed.isRichSynced) return parsed
                    if (!richOnly && parsed.isSynced) bestLine = parsed
                }
                if (bestLine == null) log.add("Apple:nosyl") else log.add("Apple:line")
                return if (richOnly) null else bestLine
            }
            if (lyrRes.code != 404) {
                log.add("Apple:${lyrRes.code}")
                return null
            }
        }

        val rawArtist = track.artist.trim()
        val artists = splitArtists(rawArtist)
        val artist = artists.firstOrNull().orEmpty()
        val rawTitle = track.title.trim()
        val title = cleanTitle(rawTitle)
        if (artist.isBlank() || title.isBlank() || artist.equals("Unknown", true)) return null

        val searchQuery = if (appleMeta != null) "${appleMeta.artist} ${appleMeta.title}"
        else if (!rawTitle.equals(title, true)) "$artist $rawTitle" else "$artist $title"
        var searchRes = httpGet(PAX_HOST, "/apple-music/search?q=" + enc(searchQuery))
        if (searchRes.body.isNullOrBlank() && searchQuery != "$artist $title") {
            searchRes = httpGet(PAX_HOST, "/apple-music/search?q=" + enc("$artist $title"))
        }
        val searchBody = searchRes.body?.trim()
        if (searchBody.isNullOrEmpty()) {
            log.add("Apple:${searchRes.code}")
            return null
        }

        val items = runCatching {
            if (searchBody.startsWith("[")) JSONArray(searchBody)
            else {
                val o = JSONObject(searchBody)
                o.optJSONArray("results") ?: o.optJSONArray("data") ?: JSONArray()
            }
        }.getOrNull() ?: return null

        if (items.length() == 0) {
            log.add("Apple:0")
            return null
        }

        val wantRawTitle = normMatch(rawTitle)
        val wantTitle = normMatch(title)
        val wantDurSec = (track.durationMs / 1000L).toInt()

        val scoredIds = ArrayList<Pair<Int, String>>()
        for (i in 0 until minOf(items.length(), 10)) {
            val o = items.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val origSongName = o.optString("songName", o.optString("trackName", o.optString("name", "")))
            val sRawTitle = normMatch(origSongName)
            val sTitle = normMatch(cleanTitle(origSongName))
            val sArtist = o.optString("artistName", o.optString("artist", ""))
            val rawD = o.optLong("duration", o.optLong("durationInMillis", 0L))
            val dSec = if (rawD > 10_000L) (rawD / 1000L).toInt() else rawD.toInt()

            var score = 0
            if (sRawTitle == wantRawTitle) score += 75
            else if (sTitle == wantTitle) score += 55
            else if (sTitle.contains(wantTitle) || wantTitle.contains(sTitle)) score += 35
            else continue

            score += artistMatchScore(rawArtist, artists, sArtist)

            if (wantDurSec > 20 && dSec > 20) {
                val diff = abs(dSec - wantDurSec)
                score += when {
                    diff <= 3 -> 25
                    diff <= 8 -> 12
                    diff <= 16 -> 0
                    else -> -40
                }
            }
            if (score > 20) scoredIds.add(score to id)
        }

        scoredIds.sortByDescending { it.first }
        if (scoredIds.isEmpty()) {
            log.add("Apple:nomatch")
            return null
        }

        for ((_, id) in scoredIds.take(2)) {
            val lyrRes = httpGet(PAX_HOST, "/apple-music/lyrics?id=" + enc(id))
            val body = lyrRes.body?.trim()
            if (body.isNullOrEmpty()) {
                log.add("AppleLyr:${lyrRes.code}")
                continue
            }
            val parsed = LyricsParsers.parseAuto(body, "Apple Music")
            if (parsed.hasLyrics) {
                if (parsed.isRichSynced) return parsed
                if (!richOnly && parsed.isSynced && bestLine == null) bestLine = parsed
            }
        }
        if (bestLine == null) log.add("Apple:nosyl")
        return if (richOnly) null else bestLine
    }

    private fun querySpicyLyrics(spotifyId: String, richOnly: Boolean, log: MutableList<String>): TrackLyrics? {
        val qArr = """[{"operation":"lyrics","variables":{"id":"$spotifyId"}}]"""
        val headers = mapOf("SpicyLyrics-Version" to "5.16.0")
        var res = httpGet(SPICY_HOST, "/query?queries=" + enc(qArr), extraHeaders = headers)
        if (res.body.isNullOrBlank() && (res.code == 400 || res.code == 404 || res.code == 405)) {
            val postBody = """{"queries":$qArr,"client":{"version":"5.16.0"}}"""
            res = httpPost(SPICY_HOST, "/query", postBody, extraHeaders = headers)
        }
        val body = res.body?.trim()
        if (body.isNullOrEmpty()) {
            log.add("Spicy:${res.code}")
            return null
        }
        val parsed = LyricsParsers.parseSpicyLyricsJson(body, "Spicy Lyrics")
        if (parsed.hasLyrics) {
            if (parsed.isRichSynced) return parsed
            if (!richOnly && parsed.isSynced) {
                log.add("Spicy:line")
                return parsed
            }
        }
        log.add("Spicy:nosyl")
        return null
    }

    private fun fetchLrclib(artist: String, title: String, album: String, durSec: Int?): String? {
        val getPath = buildString {
            append("/api/get?artist_name=").append(enc(artist))
            append("&track_name=").append(enc(title))
            if (album.isNotEmpty()) append("&album_name=").append(enc(album))
            if (durSec != null) append("&duration=").append(durSec)
        }
        httpGet(LRCLIB_HOST, getPath).body?.let { body ->
            runCatching {
                val o = JSONObject(body)
                val sy = o.optString("syncedLyrics").trim()
                if (sy.length > 20) return sy
                val pl = o.optString("plainLyrics").trim()
                if (pl.length > 20) return pl
            }
        }

        val searchBody = httpGet(LRCLIB_HOST, "/api/search?q=" + enc("$artist $title")).body ?: return null
        return runCatching {
            val arr = JSONArray(searchBody)
            var plainFallback: String? = null
            for (i in 0 until minOf(arr.length(), 6)) {
                val o = arr.optJSONObject(i) ?: continue
                val d = o.optDouble("duration", 0.0).toInt()
                if (durSec != null && d > 15 && abs(d - durSec) > 12) continue
                val sy = o.optString("syncedLyrics").trim()
                if (sy.contains("[")) return sy
                if (plainFallback == null) {
                    val pl = o.optString("plainLyrics").trim()
                    if (pl.length > 20) plainFallback = pl
                }
            }
            plainFallback
        }.getOrNull()
    }

    private fun normMatch(s: String): String =
        s.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .filter { it.isLetterOrDigit() }

    private fun cleanArtist(raw: String): String =
        splitArtists(raw).firstOrNull() ?: raw.trim()

    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""\s*[\(\[](?:feat\.?|ft\.?|with\s|official|audio|lyrics|video|remaster(?:ed)?).*?[\)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-–—]\s*(?:feat\.?|ft\.?|with\s).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:feat\.?|ft\.?)\s+.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { raw.trim() }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
