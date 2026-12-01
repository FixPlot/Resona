package com.aidj.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max

object ArtistAvatarLoader {
    private val memCache = object : LruCache<String, ImageBitmap>(8_192) {
        override fun sizeOf(key: String, v: ImageBitmap): Int = ((v.width * v.height * 4) / 1024).coerceAtLeast(1)
    }
    private val memMiss = ConcurrentHashMap.newKeySet<String>()
    private val netGate = Semaphore(3)
    private const val MISS_TTL_MS = 3L * 24L * 60L * 60L * 1000L

    private val client by lazy { AppHttp.withTimeouts(6, 8, 8) }

    fun trimMemory() {
        memCache.trimToSize(1_024)
    }

    private fun keyFor(name: String): String = name.trim().lowercase(Locale.ROOT)
    private fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('ё', 'е').filter { it.isLetterOrDigit() }
    private fun hashFor(key: String): String =
        MessageDigest.getInstance("MD5").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun dir(ctx: Context): File = File(ctx.filesDir, "artist_avatars").apply { mkdirs() }
    private fun imgFile(ctx: Context, h: String): File = File(dir(ctx), "$h.jpg")
    private fun missFile(ctx: Context, h: String): File = File(dir(ctx), "$h.miss")

    fun getCached(artistName: String): ImageBitmap? = memCache.get(keyFor(artistName))

    suspend fun load(ctx: Context, artistName: String): ImageBitmap? {
        val clean = artistName.trim()
        if (clean.isEmpty() || clean.equals("Unknown", true)) return null
        val key = keyFor(clean)
        memCache.get(key)?.let { return it }
        if (memMiss.contains(key)) return null

        val app = ctx.applicationContext
        val h = hashFor(key)
        return withContext(Dispatchers.IO) {
            memCache.get(key)?.let { return@withContext it }
            val f = imgFile(app, h)
            if (f.exists() && f.length() > 400L) {
                decodeFile(f)?.let { img -> memCache.put(key, img); return@withContext img }
            }
            val mf = missFile(app, h)
            if (mf.exists() && (System.currentTimeMillis() - mf.lastModified()) < MISS_TTL_MS) {
                memMiss.add(key); return@withContext null
            }
            netGate.withPermit {
                memCache.get(key)?.let { return@withPermit it }
                val url = fetchDeezerUrl(clean) ?: fetchAudioDbUrl(clean) ?: fetchAudiusUrl(clean)
                val bytes = url?.let { downloadBytes(it) }
                if (bytes != null && bytes.size > 400) {
                    val img = decodeBytes(bytes)
                    if (img != null) {
                        runCatching { f.writeBytes(bytes); mf.delete() }
                        memCache.put(key, img)
                        return@withPermit img
                    }
                }
                memMiss.add(key)
                runCatching { mf.writeText(System.currentTimeMillis().toString()) }
                null
            }
        }
    }

    private fun nameMatchScore(want: String, got: String): Int {
        val w = norm(want); val g = norm(got)
        if (w.isEmpty() || g.isEmpty()) return 0
        if (w == g) return 100
        if (w.length >= 4 && (g == w || ((g.startsWith(w) || w.startsWith(g)) && abs(g.length - w.length) <= 3))) return 70
        return 0
    }

    private fun fetchDeezerUrl(artist: String): String? = runCatching {
        val body = httpGet("https://api.deezer.com/search/artist?q=${enc(artist)}&limit=5") ?: return@runCatching null
        val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching null
        var bestScore = 0; var bestUrl: String? = null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sc = nameMatchScore(artist, o.optString("name"))
            if (sc <= bestScore) continue
            val u = o.optString("picture_medium").ifBlank { o.optString("picture_big") }.trim()
            if (u.isNotEmpty() && !u.contains("/artist//") && !u.contains("d41d8cd98f00b204e9800998ecf8427e")) {
                bestScore = sc; bestUrl = u
            }
        }
        bestUrl
    }.getOrNull()

    private fun fetchAudioDbUrl(artist: String): String? = runCatching {
        val body = httpGet("https://www.theaudiodb.com/api/v1/json/2/search.php?s=${enc(artist)}") ?: return@runCatching null
        val arr = JSONObject(body).optJSONArray("artists") ?: return@runCatching null
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (nameMatchScore(artist, o.optString("strArtist")) >= 70) {
                val u = o.optString("strArtistThumb").trim()
                if (u.startsWith("http")) return@runCatching u
            }
        }
        null
    }.getOrNull()

    private fun fetchAudiusUrl(artist: String): String? = runCatching {
        val body = httpGet("https://api.audius.co/v1/users/search?query=${enc(artist)}&app_name=AIDJ") ?: return@runCatching null
        val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching null
        for (i in 0 until minOf(5, arr.length())) {
            val o = arr.optJSONObject(i) ?: continue
            if (nameMatchScore(artist, o.optString("name")) >= 70) {
                val pic = o.optJSONObject("profile_picture") ?: continue
                val u = pic.optString("480x480").ifBlank { pic.optString("150x150") }.trim()
                if (u.startsWith("http")) return@runCatching u
            }
        }
        null
    }.getOrNull()

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "AIDJPlayer/4.24").build()
        client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun downloadBytes(url: String): ByteArray? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "AIDJPlayer/4.24").build()
        client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return@runCatching null
            r.body?.bytes()?.takeIf { it.size in 400..2_500_000 }
        }
    }.getOrNull()

    private fun decodeBytes(bytes: ByteArray): ImageBitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var s = 1; val m = max(opts.outWidth, opts.outHeight)
        while (m / (s * 2) >= 220) s *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
    }.getOrNull()

    private fun decodeFile(f: File): ImageBitmap? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, opts)
        var s = 1; val m = max(opts.outWidth, opts.outHeight)
        while (m / (s * 2) >= 220) s *= 2
        BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
    }.getOrNull()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
