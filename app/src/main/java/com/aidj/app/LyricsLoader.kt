package com.aidj.app

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.LruCache
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class LyricLine(val timeMs: Long, val text: String)

@Immutable
data class TrackLyrics(
    val lines: List<LyricLine> = emptyList(),
    val isSynced: Boolean = false
) {
    val hasLyrics: Boolean get() = lines.isNotEmpty()
}

object LyricsLoader {
    private val cache = LruCache<Long, TrackLyrics>(32)
    private val emptyIds = ConcurrentHashMap.newKeySet<Long>()
    private val tsRegex = Regex("""\[(\d{1,2}):(\d{2})(?:[.:](\d{1,3}))?]""")

    private val _revision = MutableStateFlow(0)
    val revision = _revision.asStateFlow()

    fun loadRawText(ctx: Context, track: Track): String? = (if (track.isRadio) RadioEngine.readRadioLrc(ctx, track.id) else null) ?: readCustomLrc(ctx, track.id) ?: readSidecarLrc(track) ?: readEmbeddedLyrics(ctx, track)

    fun getCached(trackId: Long): TrackLyrics? =
        cache.get(trackId) ?: if (emptyIds.contains(trackId)) TrackLyrics() else null

    suspend fun load(ctx: Context, track: Track): TrackLyrics {
        getCached(track.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            getCached(track.id)?.let { return@withContext it }
            val raw = (if (track.isRadio) RadioEngine.readRadioLrc(ctx, track.id) else null) ?: readCustomLrc(ctx, track.id) ?: readSidecarLrc(track) ?: readEmbeddedLyrics(ctx, track)
            val parsed = if (!raw.isNullOrBlank()) parseLyrics(raw) else TrackLyrics()
            if (parsed.hasLyrics) {
                emptyIds.remove(track.id)
                cache.put(track.id, parsed)
            } else {
                emptyIds.add(track.id)
            }
            parsed
        }
    }

    suspend fun importLrcForTrack(ctx: Context, trackId: Long, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val raw = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val bytes = ins.readBytes()
                if (bytes.size in 3..500_000) String(bytes, Charsets.UTF_8) else null
            }
        }.getOrNull() ?: return@withContext false

        val parsed = parseLyrics(raw)
        if (!parsed.hasLyrics) return@withContext false

        runCatching {
            val dir = File(ctx.filesDir, "lyrics").apply { mkdirs() }
            File(dir, "$trackId.lrc").writeText(raw, Charsets.UTF_8)
        }
        emptyIds.remove(trackId)
        cache.put(trackId, parsed)
        _revision.value += 1
        true
    }

    private fun readCustomLrc(ctx: Context, trackId: Long): String? {
        val f = File(File(ctx.filesDir, "lyrics"), "$trackId.lrc")
        return runCatching { if (f.exists() && f.canRead() && f.length() in 3..500_000) f.readText() else null }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun readSidecarLrc(track: Track): String? {
        val base = track.fileName.substringBeforeLast('.')
        if (base.isBlank()) return null
        val candidates = ArrayList<File>(2)
        if (track.folderPath.isNotBlank()) {
            candidates.add(File(Environment.getExternalStorageDirectory(), "${track.folderPath}/$base.lrc"))
        }
        candidates.add(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "SpotifyFLAC/$base.lrc"))
        for (f in candidates) {
            val txt = runCatching { if (f.exists() && f.canRead() && f.length() in 5..500_000) f.readText() else null }.getOrNull()
            if (!txt.isNullOrBlank()) return txt
        }
        return null
    }

    private fun readEmbeddedLyrics(ctx: Context, track: Track): String? {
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
                    if (tsRegex.containsMatchIn(value)) return value
                    if (bestPlain == null) bestPlain = value
                }
            }
        }
        return bestPlain
    }

    private fun parseId3Lyrics(verMajor: Int, ins: InputStream): String? {
        val rest = ByteArray(6)
        if (!readFully(ins, rest)) return null
        val tagSize = ((rest[2].toInt() and 0x7F) shl 21) or ((rest[3].toInt() and 0x7F) shl 14) or
            ((rest[4].toInt() and 0x7F) shl 7) or (rest[5].toInt() and 0x7F)
        if (tagSize <= 10 || tagSize > 4_000_000) return null
        val data = ByteArray(tagSize)
        if (!readFully(ins, data)) return null
        var pos = 0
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

    private fun parseLyrics(raw: String): TrackLyrics {
        val synced = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        raw.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEach { line ->
            val trimmed = line.trim()
            val matches = tsRegex.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                val text = trimmed.substring(matches.last().range.last + 1).trim()
                if (text.isNotEmpty()) {
                    matches.forEach { m ->
                        val min = m.groupValues[1].toLongOrNull() ?: 0L
                        val sec = m.groupValues[2].toLongOrNull() ?: 0L
                        val fracStr = m.groupValues[3]
                        val fracMs = when (fracStr.length) {
                            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                            3 -> fracStr.toLongOrNull() ?: 0L
                            else -> 0L
                        }
                        synced.add(LyricLine(min * 60_000L + sec * 1_000L + fracMs, text))
                    }
                }
            } else if (trimmed.isNotEmpty() && !(trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.contains(":"))) {
                plain.add(LyricLine(-1L, trimmed))
            }
        }
        return if (synced.size >= 2) {
            TrackLyrics(synced.sortedBy { it.timeMs }, isSynced = true)
        } else {
            TrackLyrics(plain, isSynced = false)
        }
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
            if (skipped > 0) {
                rem -= skipped
            } else {
                val n = ins.read(trash, 0, minOf(rem, trash.size.toLong()).toInt())
                if (n <= 0) return false
                rem -= n
            }
        }
        return true
    }
}
