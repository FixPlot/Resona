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

    private val KPOE_HOSTS = listOf(
        "lyricsplus.prjktla.workers.dev",
        "lyricsplus-seven.vercel.app",
        "lyricsplus.atomix.one",
        "lyricsplus.binimum.org"
    )
    private const val PAX_HOST = "lyrics.paxsenix.org"
    private const val LRCLIB_HOST = "lrclib.net"

    private val deadHostUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var preferredKpoeHost: String? = null
    @Volatile var lastDiagnostic: String = ""
        private set

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private data class HttpRes(val code: Int, val body: String?)

    fun resetDeadHosts() {
        deadHostUntil.clear()
    }

    fun noteKeptExisting() {
        val prev = lastDiagnostic
        lastDiagnostic = if (prev.isNotBlank() && !prev.startsWith("kept")) "kept · $prev" else "kept"
    }

    private fun orderedKpoeHosts(): List<String> {
        val pref = preferredKpoeHost ?: return KPOE_HOSTS
        return listOf(pref) + KPOE_HOSTS.filter { it != pref }
    }

    private fun isHostAlive(host: String): Boolean {
        val until = deadHostUntil[host] ?: return true
        return System.currentTimeMillis() >= until
    }

    private fun markHostDead(host: String) {
        deadHostUntil[host] = System.currentTimeMillis() + 2L * 60L * 1000L
    }

    private fun httpGet(host: String, pathAndQuery: String): HttpRes {
        if (!isHostAlive(host)) return HttpRes(-2, null)
        return try {
            val req = Request.Builder()
                .url(HTTPS + host + pathAndQuery)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/133.0.0.0 Mobile Safari/537.36")
                .header("Accept", "application/json, text/plain, */*")
                .build()
            client.newCall(req).execute().use { r ->
                val code = r.code
                val body = if (r.isSuccessful) r.body?.string() else null
                if (code >= 500 || code == 403 || code == 429) markHostDead(host)
                HttpRes(code, body)
            }
        } catch (_: Exception) {
            markHostDead(host)
            HttpRes(-1, null)
        }
    }

    private fun buildKpoeQueries(track: Track, sources: String): List<String> {
        val rawTitle = track.title.trim()
        val clTitle = cleanTitle(rawTitle)
        val rawArtist = track.artist.trim()
        val clArtist = cleanArtist(rawArtist)
        if (clArtist.isBlank() || clTitle.isBlank() || clArtist.equals("Unknown", true)) return emptyList()

        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }

        fun qs(t: String, a: String, includeDur: Boolean): String = buildString {
            append("/v2/lyrics/get?title=").append(enc(t))
            append("&artist=").append(enc(a))
            if (includeDur && durSec != null) append("&duration=").append(durSec)
            if (sources.isNotEmpty()) append("&source=").append(sources)
        }

        val out = LinkedHashSet<String>()
        // 1. Exact raw title first (matches Apple Music titles like "Dracula (with JENNIE)")
        out.add(qs(rawTitle, rawArtist, true))
        if (!clArtist.equals(rawArtist, true)) {
            out.add(qs(rawTitle, clArtist, true))
        }
        // 2. Cleaned title variants
        if (!clTitle.equals(rawTitle, true)) {
            out.add(qs(clTitle, rawArtist, true))
            if (!clArtist.equals(rawArtist, true)) {
                out.add(qs(clTitle, clArtist, true))
            }
        }
        // 3. Relaxed duration fallback
        out.add(qs(clTitle, clArtist, false))
        return out.toList()
    }

    fun fetchRichOnly(track: Track): TrackLyrics? {
        val log = ArrayList<String>(4)
        queryKpoe(track, "apple,lyricsplus,musixmatch-word", richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }
        queryPaxsenixApple(track, richOnly = true, log = log)?.let {
            lastDiagnostic = "${it.syncType.name} · ${it.source}"
            return it
        }
        lastDiagnostic = log.joinToString(" | ").ifEmpty { "no rich" }
        return null
    }

    fun fetchBestOnline(track: Track): TrackLyrics? {
        val log = ArrayList<String>(6)
        var bestLine: TrackLyrics? = null
        var bestPlain: TrackLyrics? = null

        // 1. KPoe rich-only providers first (Apple / LyricsPlus / Musixmatch-word)
        queryKpoe(track, "apple,lyricsplus,musixmatch-word", richOnly = false, log = log)?.let { res ->
            if (res.isRichSynced) {
                lastDiagnostic = "${res.syncType.name} · ${res.source}"
                return res
            }
            if (res.isSynced) bestLine = res
            else if (res.hasLyrics && bestPlain == null) bestPlain = res
        }

        // 2. Paxsenix Apple Music Search + Lyrics
        queryPaxsenixApple(track, richOnly = false, log = log)?.let { res ->
            if (res.isRichSynced) {
                lastDiagnostic = "${res.syncType.name} · ${res.source}"
                return res
            }
            if (res.isSynced && bestLine == null) bestLine = res
            else if (res.hasLyrics && bestPlain == null) bestPlain = res
        }

        // 3. KPoe line-sync providers if we still have no synced lyrics
        if (bestLine == null) {
            queryKpoe(track, "musixmatch,spotify", richOnly = false, log = log)?.let { res ->
                if (res.isRichSynced) {
                    lastDiagnostic = "${res.syncType.name} · ${res.source}"
                    return res
                }
                if (res.isSynced) bestLine = res
                else if (res.hasLyrics && bestPlain == null) bestPlain = res
            }
        }

        if (bestLine != null) {
            lastDiagnostic = log.joinToString(" | ").ifEmpty { "line only" }
            return bestLine
        }

        // 4. LRCLIB fallback (preserve KPoe/Apple diagnostic log so user sees why rich missed)
        val artist = cleanArtist(track.artist)
        val title = cleanTitle(track.title)
        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val lrcRaw = fetchLrclib(artist, title, track.album.trim(), durSec)
        if (lrcRaw != null) {
            val parsedLrc = LyricsParsers.parseLrc(lrcRaw, "LRCLIB")
            if (parsedLrc.hasLyrics) {
                if (parsedLrc.isSynced || bestPlain == null) {
                    lastDiagnostic = log.joinToString(" | ").ifEmpty { "no rich" }
                    return parsedLrc
                }
            }
        }

        if (bestPlain != null) {
            lastDiagnostic = log.joinToString(" | ").ifEmpty { "plain only" }
            return bestPlain
        }

        lastDiagnostic = log.joinToString(" | ").ifEmpty { "not found" }
        return null
    }

    private fun queryKpoe(track: Track, sources: String, richOnly: Boolean, log: MutableList<String>): TrackLyrics? {
        val queries = buildKpoeQueries(track, sources)
        if (queries.isEmpty()) return null
        var bestLine: TrackLyrics? = null
        var bestPlain: TrackLyrics? = null
        var any200 = false
        var lastCode = 0
        val hosts = orderedKpoeHosts()

        for (qs in queries) {
            var missesOnQuery = 0
            for (host in hosts) {
                val res = httpGet(host, qs)
                if (res.code == -2) continue
                lastCode = res.code
                if (res.code == 404) {
                    missesOnQuery++
                    // Try up to 2 alive mirrors per query in case mirror #1 lacks Apple token
                    if (missesOnQuery >= 2) break
                    continue
                }
                val body = res.body ?: continue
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
                break
            }
        }
        log.add(if (bestLine != null) "KPoe:line" else if (any200) "KPoe:plain" else "KPoe:$lastCode")
        return if (richOnly) null else (bestLine ?: bestPlain)
    }

    private fun queryPaxsenixApple(track: Track, richOnly: Boolean, log: MutableList<String>): TrackLyrics? {
        val rawArtist = track.artist.trim()
        val artist = cleanArtist(rawArtist)
        val rawTitle = track.title.trim()
        val title = cleanTitle(rawTitle)
        if (artist.isBlank() || title.isBlank() || artist.equals("Unknown", true)) return null

        val searchQuery = if (!rawTitle.equals(title, true)) "$artist $rawTitle" else "$artist $title"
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
        val wantArtist = normMatch(artist)
        val wantDurSec = (track.durationMs / 1000L).toInt()

        val scoredIds = ArrayList<Pair<Int, String>>()
        for (i in 0 until minOf(items.length(), 10)) {
            val o = items.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val origSongName = o.optString("songName", o.optString("trackName", o.optString("name", "")))
            val sRawTitle = normMatch(origSongName)
            val sTitle = normMatch(cleanTitle(origSongName))
            val sArtist = normMatch(o.optString("artistName", o.optString("artist", "")))
            val rawD = o.optLong("duration", o.optLong("durationInMillis", 0L))
            val dSec = if (rawD > 10_000L) (rawD / 1000L).toInt() else rawD.toInt()

            var score = 0
            if (sRawTitle == wantRawTitle) score += 75
            else if (sTitle == wantTitle) score += 55
            else if (sTitle.contains(wantTitle) || wantTitle.contains(sTitle)) score += 35
            else continue

            if (sArtist == wantArtist) score += 45
            else if (sArtist.contains(wantArtist) || wantArtist.contains(sArtist)) score += 28
            else score -= 15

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

        var bestLine: TrackLyrics? = null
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
        raw.substringBefore(',').substringBefore(" feat").substringBefore(" ft.").trim()

    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""\s*[\(\[](?:feat\.?|ft\.?|with\s|official|audio|lyrics|video|remaster(?:ed)?).*?[\)\]]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-–—]\s*(?:feat\.?|ft\.?|with\s).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:feat\.?|ft\.?)\s+.*$""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { raw.trim() }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
