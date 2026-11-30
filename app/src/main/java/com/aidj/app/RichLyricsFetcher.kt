package com.aidj.app

import okhttp3.OkHttpClient
import okhttp3.Request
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

    private const val SPICY_HOST = "api.spicylyrics.org"
    private val BETTER_HOSTS = listOf("api.betterlyrics.org", "lyrics-api.boidu.dev")
    private val UNISON_HOSTS = listOf("unison.boidu.dev", "unison.betterlyrics.org")
    private val KPOE_HOSTS = listOf(
        "lyricsplus.binimum.org",
        "lyricsplus.prjktla.workers.dev",
        "lyricsplus-seven.vercel.app"
    )
    private const val ITUNES_HOST = "itunes.apple.com"
    private const val PAX_HOST = "lyrics.paxsenix.org"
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

    private fun httpGet(
        host: String,
        pathAndQuery: String,
        extraHeaders: Map<String, String> = emptyMap(),
        banOnAuthError: Boolean = true
    ): HttpRes {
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
                when {
                    code == 402 -> markHostDead(host, 15L * 60L * 1000L)
                    (code == 401 || code == 403) && banOnAuthError -> markHostDead(host)
                    code == 429 || code >= 500 -> markHostDead(host)
                }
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

    private fun extractSpicySearchItems(raw: String): JSONArray? = runCatching {
        val t = raw.trim()
        if (t.startsWith("[")) return@runCatching JSONArray(t)
        val root = JSONObject(t)
        val body = root.opt("Body") ?: root.opt("body") ?: root
        when (body) {
            is JSONArray -> body
            is JSONObject -> body.optJSONArray("tracks")
                ?: body.optJSONArray("items")
                ?: body.optJSONArray("results")
                ?: body.optJSONArray("data")
                ?: body.optJSONArray("Content")
            else -> null
        }
    }.getOrNull()

    private fun searchSpicyTrackIds(track: Track, appleMeta: AppleMeta?, apiKey: String): List<String> {
        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val artists = splitArtists(rawArtist)
        val firstArtist = artists.firstOrNull().orEmpty()
        if (firstArtist.isBlank() || clTitle.isBlank()) return emptyList()

        val queries = LinkedHashSet<String>().apply {
            add("$firstArtist $clTitle")
            if (appleMeta != null) add("${appleMeta.artist} ${appleMeta.title}")
            add("$rawArtist $rawTitle")
        }

        val wantRawTitle = normMatch(rawTitle)
        val wantTitle = normMatch(clTitle)
        val wantDurSec = (track.durationMs / 1000L).toInt()
        val headers = mapOf("Authorization" to "Bearer $apiKey")
        val scored = ArrayList<Pair<Int, String>>()

        for (q in queries.take(2)) {
            val res = httpGet(SPICY_HOST, "/v1/tracks/search?q=" + enc(q), extraHeaders = headers, banOnAuthError = false)
            if (res.code == 401 || res.code == 403) return listOf("__AUTH_${res.code}__")
            val body = res.body?.trim() ?: continue
            val items = extractSpicySearchItems(body) ?: continue
            for (i in 0 until minOf(items.length(), 10)) {
                val o = items.optJSONObject(i) ?: continue
                val idsObj = o.optJSONObject("ids")
                val spId = idsObj?.optString("spotify")?.trim().orEmpty()
                    .ifEmpty { o.optString("id", "").trim() }
                if (spId.isEmpty()) continue
                val sName = o.optString("name", o.optString("title", o.optString("trackName", ""))).trim()
                val sArtist = when (val af = o.opt("artists") ?: o.opt("artist") ?: o.opt("artistName")) {
                    is String -> af
                    is JSONArray -> List(af.length()) { k ->
                        val el = af.opt(k)
                        when (el) {
                            is String -> el
                            is JSONObject -> el.optString("name", "")
                            else -> ""
                        }
                    }.filter { it.isNotBlank() }.joinToString(", ")
                    else -> ""
                }
                val rawD = o.optLong("duration_ms", o.optLong("durationMs", o.optLong("duration", 0L)))
                val dSec = if (rawD > 10_000L) (rawD / 1000L).toInt() else rawD.toInt()

                var score = 0
                val sRawNorm = normMatch(sName)
                val sCleanNorm = normMatch(cleanTitle(sName))
                if (sRawNorm == wantRawTitle) score += 75
                else if (sCleanNorm == wantTitle) score += 60
                else if (sCleanNorm.contains(wantTitle) || wantTitle.contains(sCleanNorm)) score += 35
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
                if (score > 25) scored.add(score to spId)
            }
            if (scored.any { it.first >= 100 }) break
        }
        return scored.sortedByDescending { it.first }.map { it.second }.distinct().take(2)
    }

    private fun querySpicyLyricsV1(
        track: Track,
        getAppleMeta: () -> AppleMeta?,
        spotifyIdHint: String?,
        richOnly: Boolean,
        log: MutableList<String>
    ): TrackLyrics? {
        val apiKey = ThemeStore.config.value.spicyLyricsKey.trim()
        if (apiKey.isEmpty()) { log.add("Spicy:nokey"); return null }

        val headers = mapOf("Authorization" to "Bearer $apiKey")
        var bestLine: TrackLyrics? = null
        var bestPlain: TrackLyrics? = null
        var lastCode = 0
        val tried = HashSet<String>()

        fun tryId(id: String): TrackLyrics? {
            if (id.isBlank() || !tried.add(id)) return null
            val res = httpGet(SPICY_HOST, "/v1/lyrics/" + enc(id), extraHeaders = headers, banOnAuthError = false)
            lastCode = res.code
            if (res.code == 401 || res.code == 403) return TrackLyrics(source = "__AUTH_${res.code}__")
            val body = res.body?.trim() ?: return null
            val parsed = LyricsParsers.parseSpicyLyricsJson(body, "Spicy Lyrics")
            if (parsed.hasLyrics) {
                if (parsed.isRichSynced) return parsed
                if (!richOnly) {
                    if (parsed.isSynced && bestLine == null) bestLine = parsed
                    else if (!parsed.isSynced && bestPlain == null) bestPlain = parsed
                }
            }
            return null
        }

        val fastIds = LinkedHashSet<String>()
        spotifyIdHint?.trim()?.takeIf { it.length >= 16 }?.let { fastIds.add(it) }
        val searchIds = searchSpicyTrackIds(track, null, apiKey)
        if (searchIds.firstOrNull()?.startsWith("__AUTH_") == true) {
            log.add("Spicy:key" + searchIds.first().removePrefix("__AUTH_").removeSuffix("__"))
            return null
        }
        fastIds.addAll(searchIds)
        for (id in fastIds.take(2)) {
            val r = tryId(id) ?: continue
            if (r.source.startsWith("__AUTH_")) { log.add("Spicy:key" + r.source.removePrefix("__AUTH_").removeSuffix("__")); return null }
            return r
        }
        getAppleMeta()?.trackId?.let { aid ->
            val r = tryId(aid)
            if (r != null) {
                if (r.source.startsWith("__AUTH_")) { log.add("Spicy:key" + r.source.removePrefix("__AUTH_").removeSuffix("__")); return null }
                return r
            }
        }
        log.add(if (bestLine != null) "Spicy:line" else if (bestPlain != null) "Spicy:plain" else if (tried.isEmpty()) "Spicy:noid" else "Spicy:$lastCode")
        return if (richOnly) null else (bestLine ?: bestPlain)
    }

    private fun queryBetterLyrics(
        track: Track,
        appleMeta: AppleMeta?,
        richOnly: Boolean,
        log: MutableList<String>
    ): TrackLyrics? {
        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val firstArtist = splitArtists(rawArtist).firstOrNull().orEmpty()
        if (firstArtist.isBlank() || clTitle.isBlank()) return null

        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val queries = LinkedHashSet<String>()
        fun addQs(t: String, a: String, alb: String, d: Int?) {
            queries.add(buildString {
                append("/getLyrics?s=").append(enc(t)).append("&a=").append(enc(a))
                if (alb.isNotEmpty()) append("&al=").append(enc(alb))
                if (d != null && d > 10) append("&d=").append(d)
            })
        }
        if (appleMeta != null) addQs(appleMeta.title, appleMeta.artist, appleMeta.album, appleMeta.durationSec.takeIf { it > 10 } ?: durSec)
        addQs(rawTitle, rawArtist, track.album.trim(), durSec)
        addQs(clTitle, firstArtist, "", null)

        var bestLine: TrackLyrics? = null
        var lastCode = 0
        for (qs in queries.take(3)) {
            for (host in BETTER_HOSTS) {
                val res = httpGet(host, qs)
                if (res.code == -2) continue
                lastCode = res.code
                val body = res.body?.trim()
                if (body.isNullOrEmpty()) {
                    if (res.code == 404) break
                    continue
                }
                val parsed = LyricsParsers.parseAuto(body, "Better Lyrics")
                if (parsed.hasLyrics) {
                    if (parsed.isRichSynced) return parsed
                    if (!richOnly && parsed.isSynced && bestLine == null) bestLine = parsed
                }
                break
            }
        }
        log.add(if (bestLine != null) "BL:line" else "BL:$lastCode")
        return if (richOnly) null else bestLine
    }

    private fun queryUnison(
        track: Track,
        appleMeta: AppleMeta?,
        richOnly: Boolean,
        log: MutableList<String>
    ): TrackLyrics? {
        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val artists = splitArtists(rawArtist)
        val firstArtist = artists.firstOrNull().orEmpty()
        if (firstArtist.isBlank() || clTitle.isBlank()) return null

        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val wantTitle = normMatch(clTitle)
        var bestLine: TrackLyrics? = null
        var lastCode = 0

        val directQueries = LinkedHashSet<String>().apply {
            val t = appleMeta?.title ?: rawTitle
            val a = appleMeta?.artist ?: rawArtist
            val alb = appleMeta?.album?.ifBlank { track.album.trim() } ?: track.album.trim()
            add(buildString {
                append("/lyrics?song=").append(enc(t)).append("&artist=").append(enc(a))
                if (alb.isNotEmpty()) append("&album=").append(enc(alb))
                if (durSec != null) append("&duration=").append(durSec)
            })
            if (!firstArtist.equals(a, true) || !clTitle.equals(t, true)) {
                add("/lyrics?song=" + enc(clTitle) + "&artist=" + enc(firstArtist))
            }
        }

        for (qs in directQueries) {
            for (host in UNISON_HOSTS) {
                val res = httpGet(host, qs)
                if (res.code == -2) continue
                lastCode = res.code
                val body = res.body?.trim()
                if (body.isNullOrEmpty()) {
                    if (res.code == 404) break
                    continue
                }
                val parsed = LyricsParsers.parseAuto(body, "Unison")
                if (parsed.hasLyrics) {
                    if (parsed.isRichSynced) return parsed
                    if (!richOnly && parsed.isSynced && bestLine == null) bestLine = parsed
                }
                break
            }
        }

        // Unison search endpoint for community TTML entries
        val searchQ = enc("$firstArtist $clTitle")
        for (host in UNISON_HOSTS) {
            val res = httpGet(host, "/lyrics/search?q=$searchQ")
            if (res.code == -2) continue
            lastCode = res.code
            val body = res.body?.trim() ?: continue
            val arr = runCatching {
                if (body.startsWith("[")) JSONArray(body)
                else {
                    val o = JSONObject(body)
                    o.optJSONArray("results") ?: o.optJSONArray("lyrics") ?: o.optJSONArray("data")
                }
            }.getOrNull() ?: break
            for (i in 0 until minOf(arr.length(), 8)) {
                val o = arr.optJSONObject(i) ?: continue
                val sTitle = normMatch(cleanTitle(o.optString("song", o.optString("title", o.optString("name", "")))))
                val sArtist = o.optString("artist", o.optString("artistName", ""))
                if (!(sTitle == wantTitle || sTitle.contains(wantTitle) || wantTitle.contains(sTitle))) continue
                if (artistMatchScore(rawArtist, artists, sArtist) < 20) continue
                val rawLyr = o.optString("ttml", o.optString("lyrics", o.optString("syncedLyrics", ""))).trim()
                if (rawLyr.isEmpty()) continue
                val parsed = LyricsParsers.parseAuto(rawLyr, "Unison · Community")
                if (parsed.hasLyrics) {
                    if (parsed.isRichSynced) return parsed
                    if (!richOnly && parsed.isSynced && bestLine == null) bestLine = parsed
                }
            }
            break
        }

        log.add(if (bestLine != null) "Uni:line" else "Uni:$lastCode")
        return if (richOnly) null else bestLine
    }

    private fun buildKpoeQueries(
        track: Track,
        appleMeta: AppleMeta?,
        sources: String,
        maxQueries: Int = 5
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
        }
        out.add(qs(rawTitle, rawArtist, rawAlbum, rawDurSec))
        if (!clArtist.equals(rawArtist, true)) {
            out.add(qs(appleMeta?.title ?: rawTitle, clArtist, rawAlbum, rawDurSec))
        }
        if (artists.size >= 2) {
            out.add(qs(appleMeta?.title ?: clTitle, artists[1], "", rawDurSec))
        }
        out.add(qs(appleMeta?.title ?: clTitle, clArtist, "", null))
        return out.take(maxQueries)
    }

    fun fetchRichOnly(track: Track, spotifyIdHint: String? = null): TrackLyrics? {
        val log = ArrayList<String>(8)
        val deadline = System.currentTimeMillis() + 10_000L
        val hasSpicyKey = ThemeStore.config.value.spicyLyricsKey.isNotBlank()
        var cachedMeta: AppleMeta? = null
        var metaResolved = false
        fun getApple(): AppleMeta? {
            if (!metaResolved) { metaResolved = true; cachedMeta = resolveAppleMeta(track) }
            return cachedMeta
        }

        // 1. Official Spicy Lyrics API v1 (Community -> Apple -> Spotify hierarchy)
        if (hasSpicyKey) {
            querySpicyLyricsV1(track, ::getApple, spotifyIdHint, richOnly = true, log = log)?.let {
                lastDiagnostic = "${it.syncType.name} · ${it.source}"
                return it
            }
        }

        // 2. Better Lyrics & Unison (free keyless syllable/community TTML)
        val meta = getApple()
        queryBetterLyrics(track, meta, richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }
        if (System.currentTimeMillis() < deadline) queryUnison(track, meta, richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }

        // 3. KPoe (Apple / LyricsPlus / Musixmatch-word)
        if (System.currentTimeMillis() < deadline && anyKpoeAlive()) {
            queryKpoe(track, meta, "apple,lyricsplus,musixmatch-word", richOnly = true, maxQueries = 3, log = log, tag = "KPoe")?.let {
                lastDiagnostic = "${it.syncType.name} · ${it.source}"
                return it
            }
        }

        // 4. Paxsenix Apple Music
        if (System.currentTimeMillis() < deadline) queryPaxsenixApple(track, meta, richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }

        if (!hasSpicyKey) log.add("Spicy:nokey")
        lastDiagnostic = log.joinToString(" | ").ifEmpty { "no rich" }
        return null
    }

    fun fetchBestOnline(track: Track, spotifyIdHint: String? = null): TrackLyrics? {
        val log = ArrayList<String>(8)
        val deadline = System.currentTimeMillis() + 11_000L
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

        val hasSpicyKey = ThemeStore.config.value.spicyLyricsKey.isNotBlank()
        var cachedMeta: AppleMeta? = null
        var metaResolved = false
        fun getApple(): AppleMeta? {
            if (!metaResolved) { metaResolved = true; cachedMeta = resolveAppleMeta(track) }
            return cachedMeta
        }

        // 1. Official Spicy Lyrics API v1 (Community -> Apple -> Spotify)
        if (hasSpicyKey) {
            consider(querySpicyLyricsV1(track, ::getApple, spotifyIdHint, richOnly = false, log = log))?.let { return it }
        }

        val appleMeta = getApple()
        // 2. Better Lyrics & Unison (free keyless syllable/community TTML)
        consider(queryBetterLyrics(track, appleMeta, richOnly = false, log = log))?.let { return it }
        if (System.currentTimeMillis() < deadline) consider(queryUnison(track, appleMeta, richOnly = false, log = log))?.let { return it }

        // 3. KPoe rich providers
        if (System.currentTimeMillis() < deadline && anyKpoeAlive()) {
            consider(queryKpoe(track, appleMeta, "apple,lyricsplus,musixmatch-word", richOnly = false, maxQueries = 3, log = log, tag = "KPoe"))?.let { return it }
        }

        // 4. Paxsenix Apple Music
        if (System.currentTimeMillis() < deadline) consider(queryPaxsenixApple(track, appleMeta, richOnly = false, log = log))?.let { return it }

        // 5. KPoe line-sync fallback
        if (bestLine == null && System.currentTimeMillis() < deadline && anyKpoeAlive()) {
            consider(queryKpoe(track, appleMeta, "musixmatch,spotify", richOnly = false, maxQueries = 2, log = log, tag = "MXLine"))?.let { return it }
        }

        if (!hasSpicyKey) log.add("Spicy:nokey")
        if (bestLine != null) {
            lastDiagnostic = log.joinToString(" | ").ifEmpty { "line only" }
            return bestLine
        }

        // 6. LRCLIB fallback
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
                val body = res.body ?: continue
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
