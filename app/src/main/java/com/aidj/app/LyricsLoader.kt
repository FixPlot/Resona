package com.aidj.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.LruCache
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

object LyricsLoader {
    private val cache = LruCache<Long, TrackLyrics>(36)
    fun trimMemory(aggressive: Boolean) { cache.trimToSize(if (aggressive) 4 else 12) }
    private val emptyIds = ConcurrentHashMap<Long, Long>()
    private const val MEM_MISS_TTL_MS = 10L * 60L * 1000L
    private val upgradingIds = ConcurrentHashMap.newKeySet<Long>()
    private val forceRefreshIds = ConcurrentHashMap.newKeySet<Long>()
    private val prevBeforeRefresh = ConcurrentHashMap<Long, TrackLyrics>()
    private val tsRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,4}))?]""")
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jamLanClient by lazy { AppHttp.withTimeouts(4, 8, 8, noProxy = true) }

    private fun fetchRemoteJamLyrics(url: String): String? {
        if (!url.startsWith("http://", ignoreCase = true)) return null
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            jamLanClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@runCatching null
                r.body?.string()?.takeIf { it.length in 5..1_500_000 }
            }
        }.getOrNull()
    }

    private const val MISS_TTL_MS = 24L * 60L * 60L * 1000L
    private const val RICH_CACHE_VER = 7

    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    private fun richDir(ctx: Context): File = File(ctx.filesDir, "lyrics_rich").apply { mkdirs() }
    private fun richFile(ctx: Context, trackId: Long): File = File(richDir(ctx), "$trackId.json")
    private fun missFile(ctx: Context, trackId: Long): File = File(richDir(ctx), "$trackId.miss_v7")

    fun hasCustomLyrics(ctx: Context, trackId: Long): Boolean {
        val dir = File(ctx.applicationContext.filesDir, "lyrics")
        val f1 = File(dir, "$trackId.ttml")
        val f2 = File(dir, "$trackId.lrc")
        return (f1.exists() && f1.length() > 4L) || (f2.exists() && f2.length() > 4L)
    }

    suspend fun saveEditedLyrics(ctx: Context, trackId: Long, ttml: String, fallbackLrc: String): Boolean = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val pTtml = LyricsParsers.parseTtml(ttml, "Lyrics Studio")
        val useTtml = pTtml.hasLyrics
        val parsed = if (useTtml) pTtml else LyricsParsers.parseLrc(fallbackLrc, "Lyrics Studio")
        if (!parsed.hasLyrics) return@withContext false
        runCatching {
            val dir = File(app.filesDir, "lyrics").apply { mkdirs() }
            File(dir, "$trackId.lrc").delete()
            File(dir, "$trackId.ttml").delete()
            File(dir, if (useTtml) "$trackId.ttml" else "$trackId.lrc").writeText(if (useTtml) ttml else fallbackLrc, Charsets.UTF_8)
            richFile(app, trackId).delete()
            missFile(app, trackId).delete()
        }
        prevBeforeRefresh.remove(trackId)
        emptyIds.remove(trackId)
        cache.put(trackId, parsed)
        _revision.value += 1
        true
    }

    suspend fun saveGeneratedLyrics(ctx: Context, trackId: Long, lyrics: TrackLyrics): Boolean = withContext(Dispatchers.IO) {
        if (!lyrics.hasLyrics) return@withContext false
        val app = ctx.applicationContext
        saveRichCache(app, trackId, lyrics)
        prevBeforeRefresh.remove(trackId)
        emptyIds.remove(trackId)
        cache.put(trackId, lyrics)
        _revision.value += 1
        true
    }

    fun clearMemoryCache() {
        cache.evictAll()
        emptyIds.clear()
        prevBeforeRefresh.clear()
        _revision.value += 1
    }

    fun resetCustomLyrics(ctx: Context, trackId: Long) {
        val app = ctx.applicationContext
        runCatching {
            val dir = File(app.filesDir, "lyrics")
            File(dir, "$trackId.lrc").delete()
            File(dir, "$trackId.ttml").delete()
        }
        invalidateForRefresh(app, trackId, hardClear = true)
    }

    private fun qualityRank(l: TrackLyrics?): Int = when {
        l == null || !l.hasLyrics -> 0
        l.syncType == LyricSyncType.UNSYNCED -> 1
        l.syncType == LyricSyncType.LINE -> 2
        l.syncType == LyricSyncType.WORD -> 3
        l.syncType == LyricSyncType.SYLLABLE -> 4
        else -> 0
    }

    fun extractMoodSnippet(ctx: Context, track: Track, maxLines: Int = 5, maxChars: Int = 210): String {
        if (track.isRemoteJam) return ""
        val app = ctx.applicationContext
        val lyrics = cache.get(track.id)
            ?: readRichCache(app, track.id)
            ?: loadLocalParsed(app, track)
        if (!lyrics.hasLyrics) return ""
        val clean = ArrayList<String>(lyrics.lines.size)
        val seen = HashSet<String>()
        for (ln in lyrics.lines) {
            if (ln.isInterlude) continue
            val t = ln.text.replace(tsRegex, "").replace(Regex("""\s+"""), " ").trim()
            if (t.length < 10) continue
            val low = t.lowercase()
            if (low.startsWith("written by") || low.startsWith("produced by") || low.startsWith("lyrics by")) continue
            if (seen.add(low)) clean.add(t)
        }
        if (clean.isEmpty()) return ""
        val picked = if (clean.size <= maxLines) clean else {
            val out = ArrayList<String>(maxLines)
            val step = (clean.size - 1).toFloat() / (maxLines - 1).coerceAtLeast(1)
            for (k in 0 until maxLines) {
                val idx = (k * step).toInt().coerceIn(0, clean.lastIndex)
                val line = clean[idx]
                if (line !in out) out.add(line)
            }
            out
        }
        val sb = StringBuilder(maxChars + 16)
        for (line in picked) {
            if (sb.isNotEmpty()) sb.append(" / ")
            val remain = maxChars - sb.length
            if (remain <= 12) break
            sb.append(if (line.length <= remain) line else line.take(remain - 1) + "…")
        }
        return sb.toString().trim()
    }

    fun loadRawText(ctx: Context, track: Track): String? =
        (if (track.isRemoteJam) fetchRemoteJamLyrics(track.jamLyricsUrl) else null)
            ?: (if (track.isRadio) RadioEngine.readRadioLrc(ctx, track.id) else null)
            ?: readCustomLyrics(ctx, track.id)?.first
            ?: readSidecarLyrics(track)?.first
            ?: readEmbeddedLyrics(ctx, track)

    fun getCached(trackId: Long): TrackLyrics? {
        if (forceRefreshIds.contains(trackId)) return null
        cache.get(trackId)?.let { return it }
        val missedAt = emptyIds[trackId] ?: return null
        if (System.currentTimeMillis() - missedAt < MEM_MISS_TTL_MS) return TrackLyrics()
        emptyIds.remove(trackId)
        return null
    }

    fun onlineCacheStats(ctx: Context): Pair<Int, Long> {
        val dir = richDir(ctx.applicationContext)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    fun clearOnlineCache(ctx: Context): Int {
        val app = ctx.applicationContext
        val dir = richDir(app)
        var removed = 0
        dir.listFiles()?.forEach { f -> if (f.isFile && f.delete()) removed++ }
        cache.evictAll()
        emptyIds.clear()
        upgradingIds.clear()
        RichLyricsFetcher.resetDeadHosts()
        _revision.value += 1
        return removed
    }

    fun clearAllMisses(ctx: Context) {
        val app = ctx.applicationContext
        emptyIds.clear()
        upgradingIds.clear()
        runCatching {
            richDir(app).listFiles { f -> f.name.contains(".miss_") }?.forEach { it.delete() }
        }
        RichLyricsFetcher.resetDeadHosts()
        _revision.value += 1
    }

    fun invalidateForRefresh(ctx: Context, trackId: Long, hardClear: Boolean = false) {
        val app = ctx.applicationContext
        if (hardClear) {
            prevBeforeRefresh.remove(trackId)
            runCatching { richFile(app, trackId).delete() }
        } else {
            val existing = cache.get(trackId) ?: readRichCache(app, trackId)
            if (existing != null && existing.hasLyrics) {
                prevBeforeRefresh[trackId] = existing
            }
        }
        forceRefreshIds.add(trackId)
        cache.remove(trackId)
        emptyIds.remove(trackId)
        upgradingIds.remove(trackId)
        runCatching { missFile(app, trackId).delete() }
        RichLyricsFetcher.resetDeadHosts()
        _revision.value += 1
    }

    suspend fun load(ctx: Context, track: Track, allowOnline: Boolean = false): TrackLyrics {
        val app = ctx.applicationContext
        val force = forceRefreshIds.remove(track.id)
        if (!force) {
            getCached(track.id)?.let { existing ->
                if (allowOnline && !existing.isRichSynced && !hasCustomLyrics(app, track.id)) {
                    scheduleBackgroundRichUpgrade(app, track, existing.hasLyrics)
                }
                return existing
            }
        }

        return withContext(Dispatchers.IO) {
            if (!force) {
                cache.get(track.id)?.let { return@withContext it }
                if (hasCustomLyrics(app, track.id)) {
                    val custom = loadLocalParsed(app, track)
                    if (custom.hasLyrics) {
                        emptyIds.remove(track.id)
                        cache.put(track.id, custom)
                        return@withContext custom
                    }
                }
                readRichCache(app, track.id)?.let { cached ->
                    emptyIds.remove(track.id)
                    cache.put(track.id, cached)
                    if (allowOnline && !cached.isRichSynced) {
                        scheduleBackgroundRichUpgrade(app, track)
                    }
                    return@withContext cached
                }
            }

            // Explicit user Refresh: never downgrade an existing higher-quality sync (e.g. SYLLABLE -> LINE)
            if (force) {
                val prev = prevBeforeRefresh.remove(track.id)
                val spHint = readEmbeddedSpotifyId(app, track)
                val online = RichLyricsFetcher.fetchBestOnline(track, spHint)
                val local = loadLocalParsed(app, track)
                val prevRank = qualityRank(prev)
                val onlineRank = qualityRank(online)
                val localRank = qualityRank(local)

                val chosen = when {
                    prev != null && prevRank > onlineRank && prevRank >= localRank -> {
                        RichLyricsFetcher.noteKeptExisting()
                        prev
                    }
                    online != null && online.hasLyrics && onlineRank >= localRank -> {
                        if (online.isRichSynced || !local.hasLyrics || onlineRank > localRank) {
                            saveRichCache(app, track.id, online)
                        }
                        online
                    }
                    local.hasLyrics -> local
                    prev != null && prev.hasLyrics -> {
                        RichLyricsFetcher.noteKeptExisting()
                        prev
                    }
                    else -> null
                }

                if (chosen != null && chosen.hasLyrics) {
                    if (!chosen.isRichSynced) markMiss(app, track.id)
                    emptyIds.remove(track.id)
                    cache.put(track.id, chosen)
                    return@withContext chosen
                }
                emptyIds[track.id] = System.currentTimeMillis()
                return@withContext TrackLyrics()
            }

            // Local sources (custom imported, sidecar .ttml / .lrc, radio .lrc, embedded FLAC/ID3)
            val local = loadLocalParsed(app, track)
            if (local.hasLyrics) {
                emptyIds.remove(track.id)
                cache.put(track.id, local)
                if (allowOnline && !local.isRichSynced && !hasCustomLyrics(app, track.id)) {
                    scheduleBackgroundRichUpgrade(app, track)
                }
                return@withContext local
            }

            // No local lyrics: fetch online if allowed and not recently missed
            if (allowOnline && !isFreshMiss(app, track.id)) {
                val spHint = readEmbeddedSpotifyId(app, track)
                val online = RichLyricsFetcher.fetchBestOnline(track, spHint)
                if (online != null && online.hasLyrics) {
                    saveRichCache(app, track.id, online)
                    emptyIds.remove(track.id)
                    cache.put(track.id, online)
                    return@withContext online
                } else {
                    markMiss(app, track.id)
                }
            }

            if (allowOnline) emptyIds[track.id] = System.currentTimeMillis()
            TrackLyrics()
        }
    }

    private fun scheduleBackgroundRichUpgrade(app: Context, track: Track, hasAnyLyrics: Boolean = true) {
        if (isFreshMiss(app, track.id) || !upgradingIds.add(track.id)) return
        bgScope.launch {
            try {
                val spHint = readEmbeddedSpotifyId(app, track)
                val fetched = runCatching {
                    if (hasAnyLyrics) RichLyricsFetcher.fetchRichOnly(track, spHint)
                    else RichLyricsFetcher.fetchBestOnline(track, spHint)
                }.getOrNull()
                if (fetched != null && fetched.hasLyrics && (fetched.isRichSynced || !hasAnyLyrics)) {
                    saveRichCache(app, track.id, fetched)
                    emptyIds.remove(track.id)
                    cache.put(track.id, fetched)
                    _revision.value += 1
                } else {
                    markMiss(app, track.id)
                }
            } finally {
                upgradingIds.remove(track.id)
            }
        }
    }

    private fun loadLocalParsed(ctx: Context, track: Track): TrackLyrics {
        if (track.isRemoteJam && track.jamLyricsUrl.startsWith("http://", ignoreCase = true)) {
            fetchRemoteJamLyrics(track.jamLyricsUrl)?.let { raw ->
                val p = LyricsParsers.parseAuto(raw, "Jam · ${track.jamOwnerName.ifBlank { "Peer" }}")
                if (p.hasLyrics) return p
            }
            return TrackLyrics()
        }
        if (track.isRadio) {
            RadioEngine.readRadioLrc(ctx, track.id)?.let { raw ->
                val p = LyricsParsers.parseAuto(raw, "Radio LRC")
                if (p.hasLyrics) return p
            }
        }
        readCustomLyrics(ctx, track.id)?.let { (raw, src) ->
            val p = LyricsParsers.parseAuto(raw, src)
            if (p.hasLyrics) return p
        }
        readSidecarLyrics(track)?.let { (raw, src) ->
            val p = LyricsParsers.parseAuto(raw, src)
            if (p.hasLyrics) return p
        }
        readEmbeddedLyrics(ctx, track)?.let { raw ->
            val p = LyricsParsers.parseAuto(raw, "Embedded")
            if (p.hasLyrics) return p
        }
        return TrackLyrics()
    }

    suspend fun importLrcForTrack(ctx: Context, trackId: Long, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val raw = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val bytes = ins.readBytes()
                if (bytes.size in 3..1_500_000) String(bytes, Charsets.UTF_8) else null
            }
        }.getOrNull() ?: return@withContext false

        val isTtml = raw.trimStart().startsWith("<")
        val parsed = LyricsParsers.parseAuto(raw, if (isTtml) "Imported TTML" else "Imported .lrc")
        if (!parsed.hasLyrics) return@withContext false

        runCatching {
            val dir = File(ctx.filesDir, "lyrics").apply { mkdirs() }
            File(dir, "$trackId.lrc").delete()
            File(dir, "$trackId.ttml").delete()
            File(dir, if (isTtml) "$trackId.ttml" else "$trackId.lrc").writeText(raw, Charsets.UTF_8)
            richFile(ctx.applicationContext, trackId).delete()
            missFile(ctx.applicationContext, trackId).delete()
        }
        prevBeforeRefresh.remove(trackId)
        emptyIds.remove(trackId)
        cache.put(trackId, parsed)
        _revision.value += 1
        true
    }

    private fun readRichCache(ctx: Context, trackId: Long): TrackLyrics? {
        val f = richFile(ctx, trackId)
        if (!f.exists() || f.length() < 16L) return null
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            if (org.json.JSONObject(raw).optInt("ver", 0) < RICH_CACHE_VER) return null
            TrackLyrics.fromJson(raw)
        }.getOrNull()?.takeIf { it.hasLyrics }
    }

    private fun saveRichCache(ctx: Context, trackId: Long, lyrics: TrackLyrics) {
        runCatching {
            val f = richFile(ctx, trackId)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(lyrics.toJson().put("ver", RICH_CACHE_VER).toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
            missFile(ctx, trackId).delete()
        }
    }

    private fun isFreshMiss(ctx: Context, trackId: Long): Boolean {
        val f = missFile(ctx, trackId)
        return f.exists() && (System.currentTimeMillis() - f.lastModified()) < MISS_TTL_MS
    }

    private fun markMiss(ctx: Context, trackId: Long) {
        runCatching { missFile(ctx, trackId).writeText(System.currentTimeMillis().toString()) }
    }

    private fun readCustomLyrics(ctx: Context, trackId: Long): Pair<String, String>? {
        val dir = File(ctx.filesDir, "lyrics")
        val ttml = File(dir, "$trackId.ttml")
        if (ttml.exists() && ttml.canRead() && ttml.length() in 10..1_500_000) {
            runCatching { ttml.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it to "Imported TTML" }
        }
        val lrc = File(dir, "$trackId.lrc")
        if (lrc.exists() && lrc.canRead() && lrc.length() in 3..500_000) {
            runCatching { lrc.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it to "Imported .lrc" }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun readSidecarLyrics(track: Track): Pair<String, String>? {
        val base = track.fileName.substringBeforeLast('.')
        if (base.isBlank()) return null
        val dirs = ArrayList<File>(2)
        if (track.folderPath.isNotBlank()) dirs.add(File(Environment.getExternalStorageDirectory(), track.folderPath))
        dirs.add(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "SpotifyFLAC"))

        for (d in dirs) {
            for ((ext, label) in listOf("ttml" to "Local TTML", "lrc" to "Local .lrc")) {
                val f = File(d, "$base.$ext")
                val txt = runCatching { if (f.exists() && f.canRead() && f.length() in 5..1_500_000) f.readText() else null }.getOrNull()
                if (!txt.isNullOrBlank()) return txt to label
            }
        }
        return null
    }

    private val spotifyUrlRx = Regex("""(?:open\.spotify\.com/track/|spotify:track:)([A-Za-z0-9]{20,24})""", RegexOption.IGNORE_CASE)
    private val spotifyIdOnlyRx = Regex("""^[A-Za-z0-9]{22}$""")

    private fun readEmbeddedSpotifyId(ctx: Context, track: Track): String? {
        if (track.isRadio || track.isRemoteJam) return null
        return runCatching {
            ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                val head = ByteArray(4)
                if (!readFully(ins, head)) return@use null
                if (head[0] != 0x66.toByte() || head[1] != 0x4C.toByte() || head[2] != 0x61.toByte() || head[3] != 0x43.toByte()) return@use null
                val hdr = ByteArray(4)
                while (readFully(ins, hdr)) {
                    val isLast = (hdr[0].toInt() and 0x80) != 0
                    val type = hdr[0].toInt() and 0x7F
                    val len = ((hdr[1].toInt() and 0xFF) shl 16) or ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
                    if (type == 4 && len in 8..2_000_000) {
                        val buf = ByteArray(len)
                        if (!readFully(ins, buf)) return@use null
                        var pos = 0
                        fun readLE(): Int {
                            if (pos + 4 > buf.size) return -1
                            val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                                ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
                            pos += 4; return v
                        }
                        val vLen = readLE(); if (vLen < 0 || pos + vLen > buf.size) return@use null
                        pos += vLen
                        val count = readLE(); if (count <= 0) return@use null
                        for (i in 0 until count.coerceAtMost(256)) {
                            val sLen = readLE(); if (sLen < 0 || pos + sLen > buf.size) break
                            val entry = String(buf, pos, sLen, Charsets.UTF_8)
                            pos += sLen
                            val eq = entry.indexOf('='); if (eq <= 0) continue
                            val k = entry.substring(0, eq).uppercase()
                            val v = entry.substring(eq + 1).trim()
                            spotifyUrlRx.find(v)?.groupValues?.get(1)?.let { return@use it }
                            if ((k.contains("SPOTIFY") && k.contains("ID")) && spotifyIdOnlyRx.matches(v)) return@use v
                        }
                        return@use null
                    } else {
                        if (!skipFully(ins, len.toLong())) return@use null
                    }
                    if (isLast) break
                }
                null
            }
        }.getOrNull()
    }

    private fun readEmbeddedLyrics(ctx: Context, track: Track): String? {
        if (track.isRemoteJam) return null
        return runCatching {
            ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                val head = ByteArray(4)
                if (!readFully(ins, head)) return@use null
                when {
                    head[0] == 0x66.toByte() && head[1] == 0x4C.toByte() && head[2] == 0x61.toByte() && head[3] == 0x43.toByte() ->
                        parseFlacLyrics(ins)
                    head[0] == 0x49.toByte() && head[1] == 0x44.toByte() && head[2] == 0x33.toByte() ->
                        parseId3Lyrics(head[3].toInt() and 0xFF, ins)
                    else -> null
                }
            }
        }.getOrNull()
    }

    private fun parseFlacLyrics(ins: InputStream): String? {
        val hdr = ByteArray(4)
        while (readFully(ins, hdr)) {
            val isLast = (hdr[0].toInt() and 0x80) != 0
            val type = hdr[0].toInt() and 0x7F
            val len = ((hdr[1].toInt() and 0xFF) shl 16) or ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
            if (type == 4 && len in 8..2_000_000) {
                val buf = ByteArray(len)
                if (!readFully(ins, buf)) return null
                return extractVorbisLyrics(buf)
            } else {
                if (!skipFully(ins, len.toLong())) return null
            }
            if (isLast) break
        }
        return null
    }

    private fun extractVorbisLyrics(buf: ByteArray): String? {
        var pos = 0
        fun readLE(): Int {
            if (pos + 4 > buf.size) return -1
            val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4
            return v
        }
        val vLen = readLE(); if (vLen < 0 || pos + vLen > buf.size) return null
        pos += vLen
        val count = readLE(); if (count <= 0) return null
        var bestPlain: String? = null
        for (i in 0 until count.coerceAtMost(512)) {
            val sLen = readLE(); if (sLen < 0 || pos + sLen > buf.size) break
            val entry = String(buf, pos, sLen, Charsets.UTF_8)
            pos += sLen
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).uppercase()
            if (key == "LYRICS" || key == "UNSYNCEDLYRICS" || key == "SYNCEDLYRICS" || key == "LRC") {
                val value = entry.substring(eq + 1).trim()
                if (value.isNotEmpty()) {
                    if (tsRegex.containsMatchIn(value) || value.trimStart().startsWith("<")) return value
                    if (bestPlain == null) bestPlain = value
                }
            }
        }
        return bestPlain
    }

    private fun parseId3Lyrics(verMajor: Int, ins: InputStream): String? {
        val rest = ByteArray(6)
        if (!readFully(ins, rest)) return null
        val flags = rest[1].toInt() and 0xFF
        val tagSize = ((rest[2].toInt() and 0x7F) shl 21) or ((rest[3].toInt() and 0x7F) shl 14) or
            ((rest[4].toInt() and 0x7F) shl 7) or (rest[5].toInt() and 0x7F)
        if (tagSize <= 10 || tagSize > 4_000_000) return null
        val data = ByteArray(tagSize)
        if (!readFully(ins, data)) return null
        var pos = 0
        if ((flags and 0x40) != 0 && data.size >= 4) {
            val extSize = if (verMajor >= 4) {
                ((data[0].toInt() and 0x7F) shl 21) or ((data[1].toInt() and 0x7F) shl 14) or
                    ((data[2].toInt() and 0x7F) shl 7) or (data[3].toInt() and 0x7F)
            } else {
                (((data[0].toInt() and 0xFF) shl 24) or ((data[1].toInt() and 0xFF) shl 16) or
                    ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)) + 4
            }
            if (extSize in 4..data.size) pos = extSize
        }
        while (pos + 10 <= data.size) {
            val id = String(data, pos, 4, Charsets.ISO_8859_1)
            if (id[0] == '\u0000') break
            val fSize = if (verMajor >= 4) {
                ((data[pos + 4].toInt() and 0x7F) shl 21) or ((data[pos + 5].toInt() and 0x7F) shl 14) or
                    ((data[pos + 6].toInt() and 0x7F) shl 7) or (data[pos + 7].toInt() and 0x7F)
            } else {
                ((data[pos + 4].toInt() and 0xFF) shl 24) or ((data[pos + 5].toInt() and 0xFF) shl 16) or
                    ((data[pos + 6].toInt() and 0xFF) shl 8) or (data[pos + 7].toInt() and 0xFF)
            }
            pos += 10
            if (fSize <= 0 || pos + fSize > data.size) break
            if (id == "USLT" && fSize > 5) {
                val enc = data[pos].toInt() and 0xFF
                var p = pos + 4
                val end = pos + fSize
                if (enc == 1 || enc == 2) {
                    while (p + 1 < end && !(data[p] == 0.toByte() && data[p + 1] == 0.toByte())) p += 2
                    p = (p + 2).coerceAtMost(end)
                } else {
                    while (p < end && data[p] != 0.toByte()) p++
                    p = (p + 1).coerceAtMost(end)
                }
                if (p < end) {
                    val cs: Charset = when (enc) {
                        1 -> Charsets.UTF_16
                        2 -> Charsets.UTF_16BE
                        3 -> Charsets.UTF_8
                        else -> Charsets.ISO_8859_1
                    }
                    val txt = String(data, p, end - p, cs).trim('\u0000', ' ', '\r', '\n')
                    if (txt.isNotEmpty()) return txt
                }
            }
            pos += fSize
        }
        return null
    }

    private fun readFully(ins: InputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = ins.read(buf, off, buf.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun skipFully(ins: InputStream, count: Long): Boolean {
        var rem = count
        val trash = ByteArray(4096)
        while (rem > 0) {
            val skipped = ins.skip(rem)
            if (skipped > 0) rem -= skipped
            else {
                val n = ins.read(trash, 0, minOf(rem, trash.size.toLong()).toInt())
                if (n <= 0) return false
                rem -= n
            }
        }
        return true
    }
}
