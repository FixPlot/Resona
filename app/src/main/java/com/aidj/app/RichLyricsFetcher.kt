package com.aidj.app

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object RichLyricsFetcher {
    private val ENDPOINTS = listOf(
        "https://lyricsplus.prjktla.workers.dev/v2/lyrics/get",
        "https://lyricsplus-seven.vercel.app/v2/lyrics/get",
        "https://lyricsplus.atomix.one/v2/lyrics/get"
    )

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun fetchRichOnly(track: Track): TrackLyrics? {
        val artist = cleanArtist(track.artist)
        val title = cleanTitle(track.title)
        if (artist.isBlank() || title.isBlank() || artist.equals("Unknown", true)) return null
        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val album = track.album.trim()

        val qs = buildString {
            append("?title=").append(enc(title))
            append("&artist=").append(enc(artist))
            if (album.isNotEmpty()) append("&album=").append(enc(album))
            if (durSec != null) append("&duration=").append(durSec)
            append("&source=apple,lyricsplus,musixmatch,spotify")
        }
        for (base in ENDPOINTS) {
            val body = httpGet(base + qs) ?: continue
            val parsed = LyricsParsers.parseAuto(body, "LyricsPlus")
            if (parsed.hasLyrics && parsed.isRichSynced) return parsed
        }
        return null
    }

    fun fetchBestOnline(track: Track): TrackLyrics? {
        val artist = cleanArtist(track.artist)
        val title = cleanTitle(track.title)
        if (artist.isBlank() || title.isBlank() || artist.equals("Unknown", true)) return null
        val durSec = (track.durationMs / 1000L).toInt().takeIf { it > 10 }
        val album = track.album.trim()

        var bestLine: TrackLyrics? = null
        val qs = buildString {
            append("?title=").append(enc(title))
            append("&artist=").append(enc(artist))
            if (album.isNotEmpty()) append("&album=").append(enc(album))
            if (durSec != null) append("&duration=").append(durSec)
            append("&source=apple,lyricsplus,musixmatch,spotify")
        }
        for (base in ENDPOINTS) {
            val body = httpGet(base + qs) ?: continue
            val parsed = LyricsParsers.parseAuto(body, "LyricsPlus")
            if (parsed.hasLyrics) {
                if (parsed.isRichSynced) return parsed
                if (parsed.isSynced && bestLine == null) bestLine = parsed
            }
        }
        if (bestLine != null) return bestLine

        // Fallback to LRCLIB
        val lrcRaw = fetchLrclib(artist, title, album, durSec) ?: return null
        val parsedLrc = LyricsParsers.parseLrc(lrcRaw, "LRCLIB")
        return if (parsedLrc.hasLyrics) parsedLrc else null
    }

    private fun fetchLrclib(artist: String, title: String, album: String, durSec: Int?): String? {
        val getUrl = buildString {
            append("https://lrclib.net/api/get?artist_name=").append(enc(artist))
            append("&track_name=").append(enc(title))
            if (album.isNotEmpty()) append("&album_name=").append(enc(album))
            if (durSec != null) append("&duration=").append(durSec)
        }
        httpGet(getUrl)?.let { body ->
            runCatching {
                val o = JSONObject(body)
                val sy = o.optString("syncedLyrics").trim()
                if (sy.length > 20) return sy
                val pl = o.optString("plainLyrics").trim()
                if (pl.length > 20) return pl
            }
        }

        val searchBody = httpGet("https://lrclib.net/api/search?q=" + enc("$artist $title")) ?: return null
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

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "AIDJPlayer/4.0 (Android)")
            .build()
        client.newCall(req).execute().use { r ->
            if (r.isSuccessful) r.body?.string() else null
        }
    }.getOrNull()

    private fun cleanArtist(raw: String): String =
        raw.substringBefore(',').substringBefore(" feat").substringBefore(" ft.").trim()

    private fun cleanTitle(raw: String): String =
        raw.replace(Regex("""\s*[\(\[](?:feat\.?|ft\.?|official|audio|lyrics|video|remaster(?:ed)?).*?[\)\]]""", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifEmpty { raw.trim() }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
