package com.aidj.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

sealed class CoverWriteAction {
    object Keep : CoverWriteAction()
    object Remove : CoverWriteAction()
    data class Replace(val jpegBytes: ByteArray, val width: Int, val height: Int) : CoverWriteAction()
}

@Immutable
data class TrackTagDetails(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val year: String,
    val trackNumber: String,
    val discNumber: String,
    val composer: String,
    val comment: String,
    val filePathDisplay: String,
    val codec: String,
    val durationMs: Long,
    val sampleRateHz: Int,
    val bitsPerSample: Int,
    val channels: Int,
    val bitrateKbps: Int,
    val fileSizeBytes: Long,
    val artWidth: Int,
    val artHeight: Int,
    val artSizeBytes: Int,
    val artMime: String,
    val supportsFileWrite: Boolean
)

@Immutable
data class TrackTagEdit(
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String,
    val year: String,
    val trackNumber: String,
    val discNumber: String,
    val composer: String,
    val comment: String
)

@Immutable
data class OnlineTagCandidate(
    val title: String,
    val artist: String,
    val album: String,
    val genre: String,
    val year: String,
    val trackNumber: String,
    val coverUrl: String,
    val source: String
)

@Immutable
data class OnlineCoverCandidate(
    val id: String,
    val previewUrl: String,
    val fullUrl: String,
    val label: String,
    val source: String
)

object TrackFileTagger {
    private val httpClient by lazy { AppHttp.withTimeouts(6, 10, 10) }

    fun supportsDirectFileWrite(track: Track): Boolean {
        if (track.isRadio || track.isRemoteJam) return false
        val ext = track.fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext == "flac" || ext == "mp3"
    }

    suspend fun readTrackTagDetails(ctx: Context, track: Track): TrackTagDetails = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        var title = track.title
        var artist = track.artist
        var album = track.album
        var albumArtist = ""
        var genre = track.genre
        var year = ""
        var trackNum = ""
        var discNum = ""
        var composer = ""
        var comment = ""
        var sampleRate = 0
        var bitsPerSample = 0
        var channels = 2
        var bitrateKbps = 0
        var codec = track.fileName.substringAfterLast('.', "").uppercase(Locale.US).ifBlank { "AUDIO" }
        var fileSize = 0L

        runCatching {
            app.contentResolver.openAssetFileDescriptor(track.uri, "r")?.use { afd ->
                if (afd.length > 0L) fileSize = afd.length
            }
        }

        val mmr = MediaMetadataRetriever()
        runCatching {
            mmr.setDataSource(app, track.uri)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() }?.let { artist = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.takeIf { it.isNotBlank() }?.let { album = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.takeIf { it.isNotBlank() }?.let { albumArtist = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.takeIf { it.isNotBlank() }?.let { genre = GenreStore.normalizeGenre(it).ifBlank { it } }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.takeIf { it.isNotBlank() }?.let { year = it.take(4) }
            if (year.isEmpty()) mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.takeIf { it.length >= 4 }?.let { year = it.take(4) }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)?.takeIf { it.isNotBlank() }?.let { trackNum = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER)?.takeIf { it.isNotBlank() }?.let { discNum = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)?.takeIf { it.isNotBlank() }?.let { composer = it }
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()?.let { bitrateKbps = it / 1000 }
            if (Build.VERSION.SDK_INT >= 31) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()?.let { sampleRate = it }
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE)?.toIntOrNull()?.let { bitsPerSample = it }
            }
        }
        runCatching { mmr.release() }

        val ext = MediaExtractor()
        runCatching {
            ext.setDataSource(app, track.uri, null)
            for (i in 0 until ext.trackCount) {
                val f = ext.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                if (sampleRate <= 0 && f.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                if (f.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (bitrateKbps <= 0 && f.containsKey(MediaFormat.KEY_BIT_RATE)) bitrateKbps = f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000
                codec = when {
                    mime.contains("flac") -> "FLAC"
                    mime.contains("mpeg") -> "MP3"
                    mime.contains("mp4a") -> "AAC / M4A"
                    mime.contains("opus") -> "OPUS"
                    mime.contains("vorbis") -> "OGG Vorbis"
                    mime.contains("raw") -> "WAV / PCM"
                    else -> codec
                }
                break
            }
        }
        runCatching { ext.release() }

        // Parse deep container metadata (FLAC STREAMINFO + Vorbis Comments, or MP3 ID3v2)
        readDeepContainerTags(app, track)?.let { deep ->
            if (deep.sampleRate > 0) sampleRate = deep.sampleRate
            if (deep.bitsPerSample > 0) bitsPerSample = deep.bitsPerSample
            if (deep.channels > 0) channels = deep.channels
            deep.tags["TITLE"]?.let { title = it }
            deep.tags["ARTIST"]?.let { artist = it }
            deep.tags["ALBUM"]?.let { album = it }
            (deep.tags["ALBUMARTIST"] ?: deep.tags["ALBUM ARTIST"])?.let { albumArtist = it }
            deep.tags["GENRE"]?.let { genre = it }
            (deep.tags["DATE"] ?: deep.tags["YEAR"])?.let { year = it.take(10) }
            deep.tags["TRACKNUMBER"]?.let { trackNum = it }
            deep.tags["DISCNUMBER"]?.let { discNum = it }
            deep.tags["COMPOSER"]?.let { composer = it }
            (deep.tags["COMMENT"] ?: deep.tags["DESCRIPTION"])?.let { comment = it }
        }

        if (bitrateKbps <= 0 && fileSize > 0L && track.durationMs > 1000L) {
            bitrateKbps = ((fileSize * 8L) / track.durationMs).toInt()
        }

        // Apply TrackMetaStore overrides on top
        TrackMetaStore.getOverride(track.id)?.let { ov ->
            ov.title?.takeIf { it.isNotBlank() }?.let { title = it }
            ov.artist?.takeIf { it.isNotBlank() }?.let { artist = it }
            ov.album?.let { album = it }
            ov.albumArtist?.let { albumArtist = it }
            ov.genre?.let { genre = it }
            ov.year?.let { year = it }
            ov.trackNumber?.let { trackNum = it }
            ov.discNumber?.let { discNum = it }
            ov.composer?.let { composer = it }
            ov.comment?.let { comment = it }
        }

        if (genre.isBlank()) genre = GenreStore.genreFor(track)

        val artBytes = ArtworkLoader.extractRawArtworkBytes(app, track)
        var artW = 0; var artH = 0; var artMime = ""
        if (artBytes != null && artBytes.size > 32) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(artBytes, 0, artBytes.size, opts)
            artW = opts.outWidth.coerceAtLeast(0)
            artH = opts.outHeight.coerceAtLeast(0)
            artMime = opts.outMimeType?.substringAfter('/')?.uppercase(Locale.US) ?: "JPG"
        }

        val fullPath = if (track.folderPath.isNotBlank()) "${track.folderPath}/${track.fileName}" else track.fileName
        TrackTagDetails(
            title = title, artist = artist, album = album, albumArtist = albumArtist,
            genre = genre, year = year, trackNumber = trackNum, discNumber = discNum,
            composer = composer, comment = comment,
            filePathDisplay = fullPath, codec = codec, durationMs = track.durationMs,
            sampleRateHz = sampleRate, bitsPerSample = bitsPerSample, channels = channels,
            bitrateKbps = bitrateKbps, fileSizeBytes = fileSize,
            artWidth = artW, artHeight = artH, artSizeBytes = artBytes?.size ?: 0, artMime = artMime,
            supportsFileWrite = supportsDirectFileWrite(track)
        )
    }

    private data class DeepTags(
        val sampleRate: Int = 0,
        val bitsPerSample: Int = 0,
        val channels: Int = 0,
        val tags: Map<String, String> = emptyMap()
    )

    private fun readDeepContainerTags(ctx: Context, track: Track): DeepTags? = runCatching {
        ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
            val head = ByteArray(4)
            if (!readFully(ins, head)) return@use null
            when {
                isFlacMagic(head) -> readFlacDeepTags(ins)
                isId3Magic(head) -> readId3DeepTags(head[3].toInt() and 0xFF, ins)
                else -> null
            }
        }
    }.getOrNull()

    private fun readFlacDeepTags(ins: InputStream): DeepTags {
        var sr = 0; var bps = 0; var ch = 0
        val tags = LinkedHashMap<String, String>()
        val hdr = ByteArray(4)
        while (readFully(ins, hdr)) {
            val isLast = (hdr[0].toInt() and 0x80) != 0
            val type = hdr[0].toInt() and 0x7F
            val len = be24(hdr, 1)
            when {
                type == 0 && len >= 18 -> {
                    val b = ByteArray(len)
                    if (!readFully(ins, b)) break
                    sr = ((b[10].toInt() and 0xFF) shl 12) or ((b[11].toInt() and 0xFF) shl 4) or ((b[12].toInt() and 0xF0) ushr 4)
                    ch = ((b[12].toInt() and 0x0E) ushr 1) + 1
                    bps = (((b[12].toInt() and 0x01) shl 4) or ((b[13].toInt() and 0xF0) ushr 4)) + 1
                }
                type == 4 && len in 8..2_000_000 -> {
                    val b = ByteArray(len)
                    if (!readFully(ins, b)) break
                    val (_, list) = parseVorbisComments(b)
                    for ((k, v) in list) {
                        val ku = k.uppercase(Locale.US)
                        if (v.isNotBlank() && !tags.containsKey(ku)) tags[ku] = v.trim()
                    }
                }
                else -> if (!skipFully(ins, len.toLong())) break
            }
            if (isLast) break
        }
        return DeepTags(sr, bps, ch, tags)
    }

    private fun readId3DeepTags(verMajor: Int, ins: InputStream): DeepTags? {
        val rest = ByteArray(6)
        if (!readFully(ins, rest)) return null
        val flags = rest[1].toInt() and 0xFF
        val tagSize = readSyncSafe(rest, 2)
        if (tagSize <= 10 || tagSize > 12_000_000) return null
        val data = ByteArray(tagSize)
        if (!readFully(ins, data)) return null
        val tags = LinkedHashMap<String, String>()
        var pos = 0
        if ((flags and 0x40) != 0 && data.size >= 4) {
            val extSize = if (verMajor >= 4) readSyncSafe(data, 0) else (be32(data, 0) + 4)
            if (extSize in 4..data.size) pos = extSize
        }
        while (pos + 10 <= data.size) {
            if (data[pos] == 0.toByte()) break
            val id = String(data, pos, 4, Charsets.ISO_8859_1)
            val fSize = if (verMajor >= 4) readSyncSafe(data, pos + 4) else be32(data, pos + 4)
            pos += 10
            if (fSize <= 0 || pos + fSize > data.size) break
            when (id) {
                "TIT2" -> decodeId3Text(data, pos, fSize)?.let { tags["TITLE"] = it }
                "TPE1" -> decodeId3Text(data, pos, fSize)?.let { tags["ARTIST"] = it }
                "TALB" -> decodeId3Text(data, pos, fSize)?.let { tags["ALBUM"] = it }
                "TPE2" -> decodeId3Text(data, pos, fSize)?.let { tags["ALBUMARTIST"] = it }
                "TCON" -> decodeId3Text(data, pos, fSize)?.let { tags["GENRE"] = GenreStore.normalizeGenre(it).ifBlank { it } }
                "TYER", "TDRC" -> decodeId3Text(data, pos, fSize)?.let { tags["DATE"] = it }
                "TRCK" -> decodeId3Text(data, pos, fSize)?.let { tags["TRACKNUMBER"] = it }
                "TPOS" -> decodeId3Text(data, pos, fSize)?.let { tags["DISCNUMBER"] = it }
                "TCOM" -> decodeId3Text(data, pos, fSize)?.let { tags["COMPOSER"] = it }
                "COMM" -> decodeId3Comment(data, pos, fSize)?.let { tags["COMMENT"] = it }
            }
            pos += fSize
        }
        return DeepTags(tags = tags)
    }

    private fun decodeId3Text(buf: ByteArray, off: Int, len: Int): String? {
        if (len <= 1) return null
        val enc = buf[off].toInt() and 0xFF
        val cs: Charset = when (enc) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(buf, off + 1, len - 1, cs).trim('\u0000', ' ', '\r', '\n').takeIf { it.isNotEmpty() }
    }

    private fun decodeId3Comment(buf: ByteArray, off: Int, len: Int): String? {
        if (len <= 5) return null
        val enc = buf[off].toInt() and 0xFF
        var p = off + 4
        val end = off + len
        if (enc == 1 || enc == 2) {
            while (p + 1 < end && !(buf[p] == 0.toByte() && buf[p + 1] == 0.toByte())) p += 2
            p = (p + 2).coerceAtMost(end)
        } else {
            while (p < end && buf[p] != 0.toByte()) p++
            p = (p + 1).coerceAtMost(end)
        }
        if (p >= end) return null
        val cs: Charset = when (enc) {
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.ISO_8859_1
        }
        return String(buf, p, end - p, cs).trim('\u0000', ' ', '\r', '\n').takeIf { it.isNotEmpty() }
    }

    suspend fun extractEmbeddedTagCoverOnly(ctx: Context, track: Track): Triple<ByteArray, Int, Int>? = withContext(Dispatchers.IO) {
        val mmr = MediaMetadataRetriever()
        val raw = runCatching {
            mmr.setDataSource(ctx, track.uri)
            mmr.embeddedPicture
        }.getOrNull()
        runCatching { mmr.release() }
        val bytes = raw ?: readFlacPictureBlock(ctx, track) ?: return@withContext null
        if (bytes.size < 64) return@withContext null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        Triple(bytes, opts.outWidth.coerceAtLeast(0), opts.outHeight.coerceAtLeast(0))
    }

    private fun readFlacPictureBlock(ctx: Context, track: Track): ByteArray? = runCatching {
        ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
            val head = ByteArray(4)
            if (!readFully(ins, head) || !isFlacMagic(head)) return@use null
            val hdr = ByteArray(4)
            while (readFully(ins, hdr)) {
                val isLast = (hdr[0].toInt() and 0x80) != 0
                val type = hdr[0].toInt() and 0x7F
                val len = be24(hdr, 1)
                if (type == 6 && len in 32..16_000_000) {
                    val b = ByteArray(len)
                    if (!readFully(ins, b)) break
                    var p = 4
                    if (p + 4 > b.size) { if (isLast) break; continue }
                    val mLen = be32(b, p); p += 4
                    if (mLen < 0 || p + mLen + 4 > b.size) { if (isLast) break; continue }
                    p += mLen
                    val dLen = be32(b, p); p += 4
                    if (dLen < 0 || p + dLen + 20 > b.size) { if (isLast) break; continue }
                    p += dLen + 16
                    val imgLen = be32(b, p); p += 4
                    if (imgLen in 64..15_000_000 && p + imgLen <= b.size) return@use b.copyOfRange(p, p + imgLen)
                } else if (!skipFully(ins, len.toLong())) break
                if (isLast) break
            }
            null
        }
    }.getOrNull()

    suspend fun writeTagsToFile(
        ctx: Context,
        track: Track,
        edit: TrackTagEdit?,
        coverAction: CoverWriteAction
    ): Boolean = DjEngine.withSafeFileWrite(track.id) {
        withContext(Dispatchers.IO) {
            if (!supportsDirectFileWrite(track)) return@withContext false
            val app = ctx.applicationContext
            val head = ByteArray(4)
            val okRead = runCatching {
                app.contentResolver.openInputStream(track.uri)?.use { readFully(it, head) } ?: false
            }.getOrDefault(false)
            if (!okRead) return@withContext false

            val isFlacExt = track.fileName.endsWith(".flac", true)
            val isMp3Ext = track.fileName.endsWith(".mp3", true)
            val wrote = when {
                isFlacMagic(head) -> writeFlacFile(app, track, edit, coverAction)
                isMp3Ext && !isFlacExt -> writeMp3File(app, track, edit, coverAction)
                else -> false
            }
            if (wrote) notifyMediaStoreUpdated(app, track)
            wrote
        }
    }

    private fun writeFlacFile(ctx: Context, track: Track, edit: TrackTagEdit?, coverAction: CoverWriteAction): Boolean = runCatching {
        val blocks = ArrayList<Pair<Int, ByteArray>>()
        var audioOffset = 4L
        ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
            val magic = ByteArray(4)
            if (!readFully(ins, magic) || !isFlacMagic(magic)) return false
            val hdr = ByteArray(4)
            while (readFully(ins, hdr)) {
                val isLast = (hdr[0].toInt() and 0x80) != 0
                val type = hdr[0].toInt() and 0x7F
                val len = be24(hdr, 1)
                if (len < 0 || len > 20_000_000) return false
                val data = ByteArray(len)
                if (len > 0 && !readFully(ins, data)) return false
                audioOffset += 4L + len
                if (type != 1) blocks.add(type to data)
                if (isLast) break
            }
        } ?: return false

        if (blocks.isEmpty() || blocks[0].first != 0) return false

        val outBlocks = ArrayList<Pair<Int, ByteArray>>()
        outBlocks.add(blocks[0]) // STREAMINFO always first
        var existingVorbis: ByteArray? = null
        val keptPictures = ArrayList<ByteArray>()

        for (i in 1 until blocks.size) {
            val (t, d) = blocks[i]
            when (t) {
                4 -> if (existingVorbis == null) existingVorbis = d
                6 -> if (coverAction is CoverWriteAction.Keep) keptPictures.add(d)
                else -> outBlocks.add(t to d)
            }
        }

        if (edit != null) {
            outBlocks.add(4 to buildUpdatedVorbisBlock(existingVorbis, edit))
        } else if (existingVorbis != null) {
            outBlocks.add(4 to existingVorbis)
        }

        when (coverAction) {
            is CoverWriteAction.Keep -> keptPictures.forEach { outBlocks.add(6 to it) }
            is CoverWriteAction.Remove -> {}
            is CoverWriteAction.Replace -> outBlocks.add(6 to buildFlacPictureBlock(coverAction.jpegBytes, coverAction.width, coverAction.height))
        }

        val rawMetaSize = 4L + outBlocks.sumOf { 4L + it.second.size }
        if (rawMetaSize == audioOffset || rawMetaSize + 4L <= audioOffset) {
            val padLen = (audioOffset - rawMetaSize - 4L).toInt()
            val headerBytes = buildFlacHeaderBytes(outBlocks, if (rawMetaSize < audioOffset) padLen else -1)
            if (headerBytes.size.toLong() == audioOffset) {
                val pfd = ctx.contentResolver.openFileDescriptor(track.uri, "rw")
                if (pfd != null) {
                    pfd.use { d ->
                        FileOutputStream(d.fileDescriptor).channel.use { ch ->
                            ch.position(0L)
                            var written = 0
                            val bb = ByteBuffer.wrap(headerBytes)
                            while (bb.hasRemaining()) written += ch.write(bb)
                            runCatching { ch.force(true) }
                            if (written == headerBytes.size) return true
                        }
                    }
                }
            }
        }

        val tmp = File(ctx.cacheDir, "tag_rw_${track.id}.flac")
        try {
            val headerBytes = buildFlacHeaderBytes(outBlocks, 4096)
            var copiedAudio = 0L
            FileOutputStream(tmp).use { fos ->
                fos.write(headerBytes)
                ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                    if (!skipFully(ins, audioOffset)) return false
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        copiedAudio += n
                    }
                } ?: return false
            }
            if (copiedAudio < 1024L) return false
            safeOverwriteUriWithBackup(ctx, track, tmp)
        } finally {
            runCatching { tmp.delete() }
        }
    }.getOrDefault(false)

    private fun buildFlacHeaderBytes(blocks: List<Pair<Int, ByteArray>>, paddingLen: Int): ByteArray {
        val baos = ByteArrayOutputStream(8192)
        baos.write(byteArrayOf(0x66, 0x4C, 0x61, 0x43))
        val hasPad = paddingLen >= 0
        blocks.forEachIndexed { idx, (type, data) ->
            val isLast = !hasPad && idx == blocks.lastIndex
            baos.write((if (isLast) 0x80 else 0x00) or (type and 0x7F))
            baos.write((data.size ushr 16) and 0xFF)
            baos.write((data.size ushr 8) and 0xFF)
            baos.write(data.size and 0xFF)
            baos.write(data)
        }
        if (hasPad) {
            baos.write(0x81) // isLast=1, type=1 (PADDING)
            baos.write((paddingLen ushr 16) and 0xFF)
            baos.write((paddingLen ushr 8) and 0xFF)
            baos.write(paddingLen and 0xFF)
            if (paddingLen > 0) baos.write(ByteArray(paddingLen))
        }
        return baos.toByteArray()
    }

    private fun parseVorbisComments(buf: ByteArray): Pair<String, List<Pair<String, String>>> {
        var pos = 0
        fun le32(): Int {
            if (pos + 4 > buf.size) return -1
            val v = (buf[pos].toInt() and 0xFF) or ((buf[pos + 1].toInt() and 0xFF) shl 8) or
                ((buf[pos + 2].toInt() and 0xFF) shl 16) or ((buf[pos + 3].toInt() and 0xFF) shl 24)
            pos += 4; return v
        }
        val vLen = le32(); if (vLen < 0 || pos + vLen > buf.size) return "Resona" to emptyList()
        val vendor = String(buf, pos, vLen, Charsets.UTF_8); pos += vLen
        val cnt = le32(); if (cnt <= 0) return vendor to emptyList()
        val list = ArrayList<Pair<String, String>>(cnt.coerceAtMost(512))
        for (i in 0 until cnt.coerceAtMost(512)) {
            val sLen = le32(); if (sLen < 0 || pos + sLen > buf.size) break
            val entry = String(buf, pos, sLen, Charsets.UTF_8); pos += sLen
            val eq = entry.indexOf('=')
            if (eq > 0) list.add(entry.substring(0, eq) to entry.substring(eq + 1))
        }
        return vendor to list
    }

    private fun buildUpdatedVorbisBlock(existing: ByteArray?, edit: TrackTagEdit): ByteArray {
        val (vendor, oldList) = if (existing != null) parseVorbisComments(existing) else ("Resona" to emptyList())
        val managed = setOf("TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "ALBUM ARTIST", "GENRE", "DATE", "YEAR", "TRACKNUMBER", "DISCNUMBER", "COMPOSER", "COMMENT", "DESCRIPTION")
        val kept = oldList.filter { it.first.uppercase(Locale.US) !in managed }.toMutableList()
        fun putIfSet(k: String, v: String) { val c = v.trim(); if (c.isNotEmpty()) kept.add(k to c) }
        putIfSet("TITLE", edit.title)
        putIfSet("ARTIST", edit.artist)
        putIfSet("ALBUM", edit.album)
        putIfSet("ALBUMARTIST", edit.albumArtist)
        putIfSet("GENRE", edit.genre)
        putIfSet("DATE", edit.year)
        putIfSet("TRACKNUMBER", edit.trackNumber)
        putIfSet("DISCNUMBER", edit.discNumber)
        putIfSet("COMPOSER", edit.composer)
        putIfSet("COMMENT", edit.comment)

        val baos = ByteArrayOutputStream(1024)
        fun writeLe32(v: Int) {
            baos.write(v and 0xFF); baos.write((v ushr 8) and 0xFF)
            baos.write((v ushr 16) and 0xFF); baos.write((v ushr 24) and 0xFF)
        }
        val vb = vendor.toByteArray(Charsets.UTF_8)
        writeLe32(vb.size); baos.write(vb)
        writeLe32(kept.size)
        for ((k, v) in kept) {
            val eb = "$k=$v".toByteArray(Charsets.UTF_8)
            writeLe32(eb.size); baos.write(eb)
        }
        return baos.toByteArray()
    }

    private fun buildFlacPictureBlock(jpeg: ByteArray, w: Int, h: Int): ByteArray {
        val mime = "image/jpeg".toByteArray(Charsets.ISO_8859_1)
        val baos = ByteArrayOutputStream(32 + mime.size + jpeg.size)
        fun writeBe32(v: Int) {
            baos.write((v ushr 24) and 0xFF); baos.write((v ushr 16) and 0xFF)
            baos.write((v ushr 8) and 0xFF); baos.write(v and 0xFF)
        }
        writeBe32(3) // Front Cover
        writeBe32(mime.size); baos.write(mime)
        writeBe32(0) // description
        writeBe32(w.coerceAtLeast(0))
        writeBe32(h.coerceAtLeast(0))
        writeBe32(24) // color depth
        writeBe32(0) // indexed colors
        writeBe32(jpeg.size); baos.write(jpeg)
        return baos.toByteArray()
    }

    private fun writeMp3File(ctx: Context, track: Track, edit: TrackTagEdit?, coverAction: CoverWriteAction): Boolean = runCatching {
        var audioOffset = 0L
        var outVerMajor = 3
        val preserved = ArrayList<Triple<String, ByteArray, ByteArray>>()
        val managedText = if (edit != null) setOf("TIT2", "TPE1", "TALB", "TPE2", "TCON", "TYER", "TDRC", "TRCK", "TPOS", "TCOM", "COMM") else emptySet()
        val dropApic = coverAction !is CoverWriteAction.Keep

        ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
            val hdr = ByteArray(10)
            if (!readFully(ins, hdr)) return false
            if (isId3Magic(hdr)) {
                val verMajor = hdr[3].toInt() and 0xFF
                val flags = hdr[5].toInt() and 0xFF
                val tagSize = readSyncSafe(hdr, 6)
                if (verMajor !in 3..4 || (flags and 0xC0) != 0 || tagSize !in 0..16_000_000) return false
                outVerMajor = verMajor
                audioOffset = 10L + tagSize + (if ((flags and 0x10) != 0) 10L else 0L)
                val body = ByteArray(tagSize)
                if (!readFully(ins, body)) return false
                var p = 0
                while (p + 10 <= body.size) {
                    if (body[p] == 0.toByte()) break
                    val id = String(body, p, 4, Charsets.ISO_8859_1)
                    if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) break
                    val fSz = if (verMajor >= 4) readSyncSafe(body, p + 4) else be32(body, p + 4)
                    val fFlags = byteArrayOf(body[p + 8], body[p + 9])
                    p += 10
                    if (fSz <= 0 || p + fSz > body.size) break
                    val skip = id in managedText || (id == "APIC" && dropApic)
                    if (!skip) preserved.add(Triple(id, fFlags, body.copyOfRange(p, p + fSz)))
                    p += fSz
                }
            } else if (!(hdr[0] == 0xFF.toByte() && (hdr[1].toInt() and 0xE0) == 0xE0)) {
                return false
            }
        } ?: return false

        val framesBaos = ByteArrayOutputStream(8192)
        fun writeFrame(id: String, payload: ByteArray, fFlags: ByteArray = byteArrayOf(0, 0)) {
            framesBaos.write(id.toByteArray(Charsets.ISO_8859_1))
            if (outVerMajor >= 4) {
                framesBaos.write((payload.size ushr 21) and 0x7F); framesBaos.write((payload.size ushr 14) and 0x7F)
                framesBaos.write((payload.size ushr 7) and 0x7F); framesBaos.write(payload.size and 0x7F)
            } else {
                framesBaos.write((payload.size ushr 24) and 0xFF); framesBaos.write((payload.size ushr 16) and 0xFF)
                framesBaos.write((payload.size ushr 8) and 0xFF); framesBaos.write(payload.size and 0xFF)
            }
            framesBaos.write(fFlags[0].toInt() and 0xFF); framesBaos.write(fFlags[1].toInt() and 0xFF)
            framesBaos.write(payload)
        }
        fun writeUtf16TextFrame(id: String, value: String) {
            val c = value.trim(); if (c.isEmpty()) return
            val utf = c.toByteArray(Charsets.UTF_16LE)
            val payload = ByteArray(3 + utf.size)
            payload[0] = 0x01; payload[1] = 0xFF.toByte(); payload[2] = 0xFE.toByte()
            System.arraycopy(utf, 0, payload, 3, utf.size)
            writeFrame(id, payload)
        }

        for ((id, fl, pl) in preserved) writeFrame(id, pl, fl)
        if (edit != null) {
            writeUtf16TextFrame("TIT2", edit.title)
            writeUtf16TextFrame("TPE1", edit.artist)
            writeUtf16TextFrame("TALB", edit.album)
            writeUtf16TextFrame("TPE2", edit.albumArtist)
            writeUtf16TextFrame("TCON", edit.genre)
            writeUtf16TextFrame(if (outVerMajor >= 4) "TDRC" else "TYER", edit.year.take(4))
            writeUtf16TextFrame("TRCK", edit.trackNumber)
            writeUtf16TextFrame("TPOS", edit.discNumber)
            writeUtf16TextFrame("TCOM", edit.composer)
            val cm = edit.comment.trim()
            if (cm.isNotEmpty()) {
                val utf = cm.toByteArray(Charsets.UTF_16LE)
                val p = ByteArrayOutputStream(10 + utf.size)
                p.write(0x01); p.write("eng".toByteArray(Charsets.ISO_8859_1))
                p.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00))
                p.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
                p.write(utf)
                writeFrame("COMM", p.toByteArray())
            }
        }
        if (coverAction is CoverWriteAction.Replace) {
            val p = ByteArrayOutputStream(32 + coverAction.jpegBytes.size)
            p.write(0x00)
            p.write("image/jpeg".toByteArray(Charsets.ISO_8859_1)); p.write(0x00)
            p.write(0x03) // Front Cover
            p.write(0x00)
            p.write(coverAction.jpegBytes)
            writeFrame("APIC", p.toByteArray())
        }

        val framesBytes = framesBaos.toByteArray()
        fun buildId3Tag(totalBodyLen: Int): ByteArray {
            val out = ByteArray(10 + totalBodyLen)
            out[0] = 0x49; out[1] = 0x44; out[2] = 0x33; out[3] = outVerMajor.toByte(); out[4] = 0x00; out[5] = 0x00
            out[6] = ((totalBodyLen ushr 21) and 0x7F).toByte()
            out[7] = ((totalBodyLen ushr 14) and 0x7F).toByte()
            out[8] = ((totalBodyLen ushr 7) and 0x7F).toByte()
            out[9] = (totalBodyLen and 0x7F).toByte()
            System.arraycopy(framesBytes, 0, out, 10, framesBytes.size)
            return out
        }

        if (audioOffset >= 10L && 10L + framesBytes.size <= audioOffset) {
            val tagBytes = buildId3Tag((audioOffset - 10L).toInt())
            val pfd = ctx.contentResolver.openFileDescriptor(track.uri, "rw")
            if (pfd != null) {
                pfd.use { d ->
                    FileOutputStream(d.fileDescriptor).channel.use { ch ->
                        ch.position(0L)
                        val bb = ByteBuffer.wrap(tagBytes)
                        while (bb.hasRemaining()) ch.write(bb)
                        runCatching { ch.force(true) }
                        return true
                    }
                }
            }
        }

        val tmp = File(ctx.cacheDir, "tag_rw_${track.id}.mp3")
        try {
            val tagBytes = buildId3Tag(framesBytes.size + 1024)
            var copiedAudio = 0L
            FileOutputStream(tmp).use { fos ->
                fos.write(tagBytes)
                ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                    if (audioOffset > 0L && !skipFully(ins, audioOffset)) return false
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = ins.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        copiedAudio += n
                    }
                } ?: return false
            }
            if (copiedAudio < 1024L) return false
            safeOverwriteUriWithBackup(ctx, track, tmp)
        } finally {
            runCatching { tmp.delete() }
        }
    }.getOrDefault(false)

    private fun hasValidAudioTrack(ctx: Context, file: File?, uri: Uri?): Boolean {
        val ex = MediaExtractor()
        return try {
            when {
                file != null -> ex.setDataSource(file.absolutePath)
                uri != null -> ex.setDataSource(ctx, uri, null)
                else -> return false
            }
            var found = false
            for (i in 0 until ex.trackCount) {
                val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (m.startsWith("audio/")) { found = true; break }
            }
            found
        } catch (_: Exception) {
            false
        } finally {
            runCatching { ex.release() }
        }
    }

    private fun writeFileToUriTruncated(ctx: Context, uri: Uri, src: File): Boolean {
        val expected = src.length()
        if (expected < 1024L) return false
        val pfdOk = runCatching {
            val pfd = ctx.contentResolver.openFileDescriptor(uri, "rw") ?: return@runCatching false
            pfd.use { d ->
                FileOutputStream(d.fileDescriptor).channel.use { outCh ->
                    outCh.truncate(0L)
                    outCh.position(0L)
                    var written = 0L
                    src.inputStream().use { ins ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            val bb = ByteBuffer.wrap(buf, 0, n)
                            while (bb.hasRemaining()) written += outCh.write(bb)
                        }
                    }
                    outCh.truncate(written)
                    runCatching { outCh.force(true) }
                    written == expected
                }
            }
        }.getOrDefault(false)
        if (pfdOk) return true
        return runCatching {
            val os = ctx.contentResolver.openOutputStream(uri, "wt") ?: return@runCatching false
            var copied = 0L
            os.use { out ->
                copied = src.inputStream().use { it.copyTo(out, 65536) }
                out.flush()
            }
            copied == expected
        }.getOrDefault(false)
    }

    private fun safeOverwriteUriWithBackup(ctx: Context, track: Track, preparedFile: File): Boolean {
        if (!hasValidAudioTrack(ctx, preparedFile, null)) return false
        val bakDir = File(ctx.filesDir, "tag_backups").apply { mkdirs() }
        runCatching {
            val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            bakDir.listFiles()?.forEach { f -> if (f.isFile && f.lastModified() < cutoff) f.delete() }
        }
        val bak = File(bakDir, "bak_${track.id}.orig")
        val backedUp = runCatching {
            ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                FileOutputStream(bak).use { fos -> ins.copyTo(fos, 65536) }
            }
            bak.exists() && bak.length() >= 1024L
        }.getOrDefault(false)
        if (!backedUp) {
            runCatching { bak.delete() }
            return false
        }
        val wrote = writeFileToUriTruncated(ctx, track.uri, preparedFile)
        val intact = wrote && hasValidAudioTrack(ctx, null, track.uri)
        if (intact) {
            runCatching { bak.delete() }
            return true
        }
        // Roll back original audio file if write failed or produced invalid container
        val restored = writeFileToUriTruncated(ctx, track.uri, bak) && hasValidAudioTrack(ctx, null, track.uri)
        if (restored) {
            runCatching { bak.delete() }
        } else {
            android.util.Log.e("ResonaTagger", "Rollback failed for track ${track.id}; backup kept at ${bak.absolutePath}")
        }
        return false
    }

    private fun notifyMediaStoreUpdated(ctx: Context, track: Track) {
        runCatching {
            val path = ctx.contentResolver.query(track.uri, arrayOf(MediaStore.Audio.Media.DATA), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            if (!path.isNullOrBlank()) {
                android.media.MediaScannerConnection.scanFile(ctx, arrayOf(path), null, null)
            }
        }
    }

    suspend fun searchOnlineTags(track: Track): List<OnlineTagCandidate> = withContext(Dispatchers.IO) {
        val out = ArrayList<OnlineTagCandidate>()
        val q = "${splitTrackArtists(track.artist).firstOrNull().orEmpty()} ${track.title}".trim()
        if (q.isBlank()) return@withContext emptyList()
        runCatching {
            val body = httpGet("https://itunes.apple.com/search?term=${enc(q)}&media=music&entity=song&limit=6") ?: return@runCatching
            val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("trackName").trim(); val a = o.optString("artistName").trim()
                if (t.isEmpty() || a.isEmpty()) continue
                val alb = o.optString("collectionName").trim()
                val g = GenreStore.normalizeGenre(o.optString("primaryGenreName")).ifBlank { o.optString("primaryGenreName").trim() }
                val y = o.optString("releaseDate").take(4)
                val tn = o.optInt("trackNumber", 0).takeIf { it > 0 }?.toString().orEmpty()
                val cov = o.optString("artworkUrl100").replace("100x100bb", "1000x1000bb")
                out.add(OnlineTagCandidate(t, a, alb, g, y, tn, cov, "iTunes"))
            }
        }
        if (out.size < 4) {
            runCatching {
                val body = httpGet("https://api.deezer.com/search?q=${enc(q)}&limit=5") ?: return@runCatching
                val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optString("title").trim()
                    val a = o.optJSONObject("artist")?.optString("name")?.trim().orEmpty()
                    val alb = o.optJSONObject("album")?.optString("title")?.trim().orEmpty()
                    val cov = o.optJSONObject("album")?.optString("cover_xl").orEmpty().ifBlank { o.optJSONObject("album")?.optString("cover_big").orEmpty() }
                    if (t.isNotEmpty() && a.isNotEmpty()) out.add(OnlineTagCandidate(t, a, alb, "", "", "", cov, "Deezer"))
                }
            }
        }
        out.distinctBy { "${it.artist.lowercase()}::${it.title.lowercase()}::${it.album.lowercase()}" }.take(8)
    }

    suspend fun searchOnlineCovers(query: String, highRes: Boolean): List<OnlineCoverCandidate> = withContext(Dispatchers.IO) {
        val q = query.trim(); if (q.isEmpty()) return@withContext emptyList()
        val out = ArrayList<OnlineCoverCandidate>()
        val seen = HashSet<String>()
        val dimTag = if (highRes) "1200x1200bb" else "600x600bb"
        val dimLbl = if (highRes) "1200×1200" else "600×600"

        runCatching {
            val body = httpGet("https://itunes.apple.com/search?term=${enc(q)}&media=music&entity=song&limit=10") ?: return@runCatching
            val arr = JSONObject(body).optJSONArray("results") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val base = o.optString("artworkUrl100").trim(); if (base.isEmpty()) continue
                val full = base.replace("100x100bb", dimTag)
                val prev = base.replace("100x100bb", "320x320bb")
                if (seen.add(full)) out.add(OnlineCoverCandidate("it_$i", prev, full, dimLbl, "iTunes"))
            }
        }
        runCatching {
            val body = httpGet("https://api.deezer.com/search?q=${enc(q)}&limit=8") ?: return@runCatching
            val arr = JSONObject(body).optJSONArray("data") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val alb = arr.optJSONObject(i)?.optJSONObject("album") ?: continue
                val full = if (highRes) alb.optString("cover_xl").ifBlank { alb.optString("cover_big") } else alb.optString("cover_big").ifBlank { alb.optString("cover_medium") }
                val prev = alb.optString("cover_medium").ifBlank { full }
                if (full.startsWith("http") && seen.add(full)) {
                    out.add(OnlineCoverCandidate("dz_$i", prev, full, if (highRes) "1000×1000" else "500×500", "Deezer"))
                }
            }
        }
        out.take(12)
    }

    suspend fun downloadCoverBytes(url: String, maxDim: Int = 1200): Triple<ByteArray, Int, Int>? = withContext(Dispatchers.IO) {
        val raw = runCatching {
            val req = Request.Builder().url(url).header("User-Agent", "Resona/5.7").build()
            httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
        }.getOrNull() ?: return@withContext null
        normalizeBitmapToJpeg(raw, maxDim)
    }

    suspend fun decodeUriToCoverBytes(ctx: Context, uri: Uri, maxDim: Int = 1200): Triple<ByteArray, Int, Int>? = withContext(Dispatchers.IO) {
        val raw = runCatching {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull() ?: return@withContext null
        normalizeBitmapToJpeg(raw, maxDim)
    }

    private fun normalizeBitmapToJpeg(raw: ByteArray, maxDim: Int): Triple<ByteArray, Int, Int>? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, opts)
        var s = 1; val m = max(opts.outWidth, opts.outHeight)
        while (m / (s * 2) >= maxDim) s *= 2
        val bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return@runCatching null
        val side = min(bmp.width, bmp.height).coerceAtLeast(1)
        val cropped = if (bmp.width != bmp.height) {
            Bitmap.createBitmap(bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side).also { bmp.recycle() }
        } else bmp
        val finalBmp = if (cropped.width > maxDim) {
            Bitmap.createScaledBitmap(cropped, maxDim, maxDim, true).also { if (it !== cropped) cropped.recycle() }
        } else cropped
        val w = finalBmp.width; val h = finalBmp.height
        val baos = ByteArrayOutputStream(65536)
        finalBmp.compress(Bitmap.CompressFormat.JPEG, 92, baos)
        finalBmp.recycle()
        Triple(baos.toByteArray(), w, h)
    }.getOrNull()

    private fun httpGet(url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Resona/5.7").build()
        httpClient.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }.getOrNull()

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun isFlacMagic(b: ByteArray) = b.size >= 4 && b[0] == 0x66.toByte() && b[1] == 0x4C.toByte() && b[2] == 0x61.toByte() && b[3] == 0x43.toByte()
    private fun isId3Magic(b: ByteArray) = b.size >= 3 && b[0] == 0x49.toByte() && b[1] == 0x44.toByte() && b[2] == 0x33.toByte()
    private fun be24(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 16) or ((b[o + 1].toInt() and 0xFF) shl 8) or (b[o + 2].toInt() and 0xFF)
    private fun be32(b: ByteArray, o: Int) = ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
    private fun readSyncSafe(b: ByteArray, o: Int) = ((b[o].toInt() and 0x7F) shl 21) or ((b[o + 1].toInt() and 0x7F) shl 14) or ((b[o + 2].toInt() and 0x7F) shl 7) or (b[o + 3].toInt() and 0x7F)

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
        while (rem > 0L) {
            val sk = ins.skip(rem)
            if (sk > 0L) rem -= sk
            else {
                val n = ins.read(trash, 0, minOf(rem, trash.size.toLong()).toInt())
                if (n <= 0) return false
                rem -= n
            }
        }
        return true
    }
}
