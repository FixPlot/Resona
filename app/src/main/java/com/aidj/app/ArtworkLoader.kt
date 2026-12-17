package com.aidj.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

@Immutable
data class TrackVisuals(
    val imageBitmap: ImageBitmap? = null,
    val coverBitmap: Bitmap? = null,
    val notifBitmap: Bitmap? = null,
    val bgBitmap: Bitmap? = null,
    val defaultBlurBg: ImageBitmap? = null,
    val bgTop: Color = Color(0xFF1F2A44),
    val bgMid: Color = Color(0xFF101522),
    val accent: Color = Color(0xFF38BDF8),
    val audioSpec: String = "",
    val trackId: Long = 0L
)

object ArtworkLoader {
    private val maxHeapKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt().coerceAtLeast(65_536)
    private val maxCoverDim = if (maxHeapKb <= 196_608) 512 else 720

    private val cache = object : LruCache<Long, TrackVisuals>((maxHeapKb / 12).coerceIn(8_192, 24_576)) {
        override fun sizeOf(key: Long, v: TrackVisuals): Int {
            var bytes = 0
            v.coverBitmap?.let { if (!it.isRecycled) bytes += it.allocationByteCount }
            v.bgBitmap?.let { if (!it.isRecycled && it !== v.coverBitmap) bytes += it.allocationByteCount }
            v.notifBitmap?.let { if (!it.isRecycled && it !== v.coverBitmap && it !== v.bgBitmap) bytes += it.allocationByteCount }
            v.defaultBlurBg?.let { bytes += it.width * it.height * 4 }
            return (bytes / 1024).coerceAtLeast(1)
        }
    }
    private val blurCache = object : LruCache<String, ImageBitmap>(6_144) {
        override fun sizeOf(key: String, v: ImageBitmap): Int = ((v.width * v.height * 4) / 1024).coerceAtLeast(1)
    }
    private val thumbCache = object : LruCache<Long, ImageBitmap>((maxHeapKb / 18).coerceIn(4_096, 12_288)) {
        override fun sizeOf(key: Long, v: ImageBitmap): Int {
            val bpp = if (v.config == ImageBitmapConfig.Rgb565) 2 else 4
            return ((v.width * v.height * bpp) / 1024).coerceAtLeast(1)
        }
    }
    private val noThumb = ConcurrentHashMap.newKeySet<Long>()
    private val thumbGate = Semaphore(4)
    private val preloadGate = Semaphore(2)
    private val thumbInFlight = ConcurrentHashMap<Long, Deferred<ImageBitmap?>>()
    private val inFlight = ConcurrentHashMap.newKeySet<Long>()
    private val preloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jamLanClient by lazy { AppHttp.withTimeouts(4, 8, 8, noProxy = true) }

    private fun fetchRemoteJamArtBytes(url: String): ByteArray? {
        if (!url.startsWith("http://", ignoreCase = true)) return null
        return runCatching {
            val req = Request.Builder().url(url).get().build()
            jamLanClient.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@runCatching null
                r.body?.bytes()?.takeIf { it.size in 64..10_000_000 }
            }
        }.getOrNull()
    }

    fun trimMemory(aggressive: Boolean) {
        blurCache.trimToSize(if (aggressive) 0 else 2_048)
        thumbCache.trimToSize(if (aggressive) 0 else 2_048)
        cache.trimToSize(if (aggressive) 4_096 else 8_192)
    }

    fun invalidate(trackId: Long) {
        cache.remove(trackId)
        thumbCache.remove(trackId)
        noThumb.remove(trackId)
        val pref = "$trackId:"
        blurCache.snapshot().keys.filter { it.startsWith(pref) }.forEach { blurCache.remove(it) }
    }

    fun getCached(trackId: Long): TrackVisuals? = cache.get(trackId)
    fun extractRawArtworkBytes(ctx: Context, track: Track): ByteArray? {
        if (track.isRemoteJam) return fetchRemoteJamArtBytes(track.artworkUrl)
        if (TrackMetaStore.isCoverRemoved(track.id)) return null
        val customF = TrackMetaStore.customCoverFile(ctx, track.id)
        if (customF.exists() && customF.length() > 64L) return runCatching { customF.readBytes() }.getOrNull()
        if (track.isRadio) { val f = RadioEngine.artFileFor(ctx, track.id); if (f.exists() && f.length() > 64L) return runCatching { f.readBytes() }.getOrNull() }
        val mmr = MediaMetadataRetriever()
        val pic = try {
            mmr.setDataSource(ctx, track.uri)
            mmr.embeddedPicture
        } catch (_: Exception) { null } finally { runCatching { mmr.release() } }
        return pic ?: readFlacPictureBytes(ctx, track)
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

    private fun readFlacPictureBytes(ctx: Context, track: Track): ByteArray? {
        if (track.isRadio) return null
        return runCatching {
            ctx.contentResolver.openInputStream(track.uri)?.use { ins ->
                val magic = ByteArray(4)
                if (!readFully(ins, magic)) return@use null
                if (magic[0] != 0x66.toByte() || magic[1] != 0x4C.toByte() || magic[2] != 0x61.toByte() || magic[3] != 0x43.toByte()) return@use null
                val hdr = ByteArray(4)
                var fallback: ByteArray? = null
                while (readFully(ins, hdr)) {
                    val isLast = (hdr[0].toInt() and 0x80) != 0
                    val type = hdr[0].toInt() and 0x7F
                    val len = ((hdr[1].toInt() and 0xFF) shl 16) or ((hdr[2].toInt() and 0xFF) shl 8) or (hdr[3].toInt() and 0xFF)
                    if (type == 6 && len in 32..16_000_000) {
                        val buf = ByteArray(len)
                        if (!readFully(ins, buf)) break
                        fun beInt(p: Int): Int =
                            ((buf[p].toInt() and 0xFF) shl 24) or ((buf[p + 1].toInt() and 0xFF) shl 16) or
                                ((buf[p + 2].toInt() and 0xFF) shl 8) or (buf[p + 3].toInt() and 0xFF)
                        var pos = 0
                        val picType = beInt(pos); pos += 4
                        val mimeLen = beInt(pos); pos += 4
                        if (mimeLen < 0 || pos + mimeLen + 4 > buf.size) { if (isLast) break; continue }
                        pos += mimeLen
                        val descLen = beInt(pos); pos += 4
                        if (descLen < 0 || pos + descLen + 20 > buf.size) { if (isLast) break; continue }
                        pos += descLen + 16
                        val dataLen = beInt(pos); pos += 4
                        if (dataLen in 64..15_000_000 && pos + dataLen <= buf.size) {
                            val img = buf.copyOfRange(pos, pos + dataLen)
                            if (picType == 3) return@use img
                            if (fallback == null) fallback = img
                        }
                    } else if (!skipFully(ins, len.toLong())) {
                        break
                    }
                    if (isLast) break
                }
                fallback
            }
        }.getOrNull()
    }
    fun getCachedThumb(trackId: Long): ImageBitmap? = thumbCache.get(trackId) ?: cache.get(trackId)?.imageBitmap
    fun getCachedBlur(trackId: Long, blurLevel: Int, detailsLevel: Int): ImageBitmap? =
        blurCache.get("$trackId:$blurLevel:$detailsLevel")

    fun getBlurredBg(trackId: Long, src: Bitmap, blurLevel: Int, detailsLevel: Int): ImageBitmap {
        val b = blurLevel.coerceIn(1, 10)
        val d = detailsLevel.coerceIn(1, 10)
        val key = "$trackId:$b:$d"
        blurCache.get(key)?.let { return it }
        val workSz = (18 + d * 17).coerceIn(32, 192)
        val work = if (src.width != workSz || src.height != workSz) Bitmap.createScaledBitmap(src, workSz, workSz, true) else src
        val r = (workSz * (0.010f + (b - 1) * 0.0085f)).roundToInt().coerceIn(1, 24)
        val blurred = fastBlur(work, r).asImageBitmap()
        if (work !== src) work.recycle()
        blurCache.put(key, blurred)
        return blurred
    }

    fun getCachedFluidBg(trackId: Long): ImageBitmap? = blurCache.get("$trackId:fluid")

    fun getFluidLyricsBg(trackId: Long, src: Bitmap): ImageBitmap {
        val key = "$trackId:fluid"
        blurCache.get(key)?.let { return it }
        val sz = 64
        val work = if (src.width != sz || src.height != sz) Bitmap.createScaledBitmap(src, sz, sz, true) else src
        val blurred = fastBlur(work, 7)
        if (work !== src) work.recycle()
        val pix = IntArray(sz * sz)
        blurred.getPixels(pix, 0, sz, 0, 0, sz, sz)
        val sat = 1.42f
        for (i in pix.indices) {
            val c = pix[i]
            val r = ((c ushr 16) and 0xFF).toFloat()
            val g = ((c ushr 8) and 0xFF).toFloat()
            val b = (c and 0xFF).toFloat()
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            val nr = (luma + (r - luma) * sat).toInt().coerceIn(0, 255)
            val ng = (luma + (g - luma) * sat).toInt().coerceIn(0, 255)
            val nb = (luma + (b - luma) * sat).toInt().coerceIn(0, 255)
            pix[i] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
        }
        blurred.setPixels(pix, 0, sz, 0, 0, sz, sz)
        val img = blurred.asImageBitmap()
        blurCache.put(key, img)
        return img
    }

    suspend fun loadThumb(ctx: Context, track: Track): ImageBitmap? {
        getCachedThumb(track.id)?.let { return it }
        if (noThumb.contains(track.id)) return null
        val app = ctx.applicationContext
        val def = thumbInFlight.computeIfAbsent(track.id) {
            preloadScope.async {
                try {
                    getCachedThumb(track.id)?.let { return@async it }
                    thumbGate.withPermit {
                        getCachedThumb(track.id)?.let { return@withPermit it }
                        if (TrackMetaStore.isCoverRemoved(track.id)) { noThumb.add(track.id); return@withPermit null }
                        var bmp: Bitmap? = null
                        val cf = TrackMetaStore.customCoverFile(app, track.id)
                        if (cf.exists() && cf.length() > 64L) bmp = runCatching { decodeSampled(cf.readBytes(), 144, preferRgb565 = true) }.getOrNull()
                        if (bmp == null && track.isRemoteJam) {
                            fetchRemoteJamArtBytes(track.artworkUrl)?.let { bmp = decodeSampled(it, 144, preferRgb565 = true) }
                        }
                        if (bmp == null && track.isRadio) { val f = RadioEngine.artFileFor(app, track.id); if (f.exists() && f.length() > 64L) bmp = runCatching { decodeSampled(f.readBytes(), 144, preferRgb565 = true) }.getOrNull() }
                        if (bmp == null && Build.VERSION.SDK_INT >= 29 && !track.isRadio && !track.isRemoteJam) {
                            bmp = runCatching { app.contentResolver.loadThumbnail(track.uri, Size(144, 144), null) }.getOrNull()
                        }
                        if (bmp == null && !track.isRemoteJam) {
                            val mmr = MediaMetadataRetriever()
                            try {
                                mmr.setDataSource(app, track.uri)
                                mmr.embeddedPicture?.let { bmp = decodeSampled(it, 144, preferRgb565 = true) }
                            } catch (_: Exception) {} finally { runCatching { mmr.release() } }
                        }
                        if (bmp == null && !track.isRemoteJam) readFlacPictureBytes(app, track)?.let { bmp = decodeSampled(it, 144, preferRgb565 = true) }
                        val img = bmp?.asImageBitmap()
                        if (img != null) thumbCache.put(track.id, img) else noThumb.add(track.id)
                        img
                    }
                } finally {
                    thumbInFlight.remove(track.id)
                }
            }
        }
        return def.await()
    }

    fun preload(ctx: Context, tracks: List<Track>) {
        val app = ctx.applicationContext
        tracks.forEach { t ->
            if (cache.get(t.id) == null && inFlight.add(t.id)) {
                preloadScope.launch {
                    try {
                        preloadGate.withPermit {
                            load(app, t)
                            LyricsLoader.load(app, t)
                        }
                    } finally {
                        inFlight.remove(t.id)
                    }
                }
            }
        }
    }

    suspend fun load(ctx: Context, track: Track): TrackVisuals {
        cache.get(track.id)?.let { return it }
        return withContext(Dispatchers.IO) {
            cache.get(track.id)?.let { return@withContext it }
            val res = decodeVisuals(ctx, track)
            cache.put(track.id, res)
            res
        }
    }

    private fun decodeVisuals(ctx: Context, track: Track): TrackVisuals {
        var bmp: Bitmap? = null; var sr: Int? = null; var br: Int? = null
        val removed = TrackMetaStore.isCoverRemoved(track.id)
        if (track.isRemoteJam) {
            fetchRemoteJamArtBytes(track.artworkUrl)?.let { bmp = decodeSampled(it, maxCoverDim, preferRgb565 = true) }
        } else {
            if (!removed) {
                val cf = TrackMetaStore.customCoverFile(ctx, track.id)
                if (cf.exists() && cf.length() > 64L) bmp = runCatching { decodeSampled(cf.readBytes(), maxCoverDim, preferRgb565 = true) }.getOrNull()
                if (bmp == null && track.isRadio) { val f = RadioEngine.artFileFor(ctx, track.id); if (f.exists() && f.length() > 64L) bmp = runCatching { decodeSampled(f.readBytes(), maxCoverDim, preferRgb565 = true) }.getOrNull() }
            }
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, track.uri)
                if (!removed && bmp == null) mmr.embeddedPicture?.let { bmp = decodeSampled(it, maxCoverDim, preferRgb565 = true) }
                br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                if (Build.VERSION.SDK_INT >= 31) {
                    sr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
                }
            } catch (_: Exception) {
            } finally { runCatching { mmr.release() } }

            if (!removed && bmp == null) readFlacPictureBytes(ctx, track)?.let { bmp = decodeSampled(it, maxCoverDim, preferRgb565 = true) }
            if (!removed && bmp == null && Build.VERSION.SDK_INT >= 29) {
                bmp = runCatching {
                    val th = ctx.contentResolver.loadThumbnail(track.uri, Size(maxCoverDim, maxCoverDim), null)
                    if (th.config == Bitmap.Config.HARDWARE) th.copy(Bitmap.Config.ARGB_8888, false).also { th.recycle() } else th
                }.getOrNull()
            }
        }
        val parts = ArrayList<String>()
        if (track.isRemoteJam) parts.add(if (track.jamOwnerName.isNotBlank()) "JAM · ${track.jamOwnerName}" else "JAM")
        if (track.isRadio) parts.add("RADIO")
        if (sr != null && sr > 0) parts.add(if (sr % 1000 == 0) "${sr / 1000} KHZ" else String.format(Locale.US, "%.1f KHZ", sr / 1000f))
        if (br != null && br > 0) parts.add("${br / 1000} KBPS")
        val ext = track.fileName.substringAfterLast('.', "").uppercase(Locale.US)
        if (ext.length in 2..5) parts.add(ext)

        val (top, mid, acc) = extractPalette(bmp)
        val notifBmp = bmp?.let {
            if (max(it.width, it.height) <= 224) it
            else runCatching {
                val scale = 224f / max(it.width, it.height).toFloat()
                Bitmap.createScaledBitmap(it, (it.width * scale).roundToInt().coerceAtLeast(1), (it.height * scale).roundToInt().coerceAtLeast(1), true)
            }.getOrNull() ?: it
        }
        val bgSmall = bmp?.let {
            runCatching {
                val scaled = Bitmap.createScaledBitmap(it, 192, 192, true)
                if (scaled.config == Bitmap.Config.ARGB_8888) scaled
                else scaled.copy(Bitmap.Config.ARGB_8888, false).also { c -> if (scaled !== it) scaled.recycle(); c }
            }.getOrNull()
        }
        val th = ThemeStore.config.value
        val defBlur = if (th.bgStyle == BgStyle.BLUR_COVER) {
            bgSmall?.let { getBlurredBg(track.id, it, th.bgBlurLevel, th.bgDetails) }
        } else null
        return TrackVisuals(bmp?.asImageBitmap(), bmp, notifBmp, bgSmall, defBlur, top, mid, acc, parts.joinToString(" · "), track.id)
    }

    private fun fastBlur(src: Bitmap, radius: Int): Bitmap {
        val r = radius.coerceIn(1, 20)
        val safeSrc = if (Build.VERSION.SDK_INT >= 26 && src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false)
        } else src
        val w = safeSrc.width; val h = safeSrc.height
        val pix = IntArray(w * h); val tmp = IntArray(w * h)
        safeSrc.getPixels(pix, 0, w, 0, 0, w, h)
        if (safeSrc !== src) safeSrc.recycle()
        val div = r * 2 + 1; val half = div / 2
        val divTab = IntArray(256 * div) { (it + half) / div }
        val xMin = IntArray(w) { (it - r).coerceIn(0, w - 1) }
        val xMax = IntArray(w) { (it + r + 1).coerceIn(0, w - 1) }
        val yMin = IntArray(h) { (it - r).coerceIn(0, h - 1) * w }
        val yMax = IntArray(h) { (it + r + 1).coerceIn(0, h - 1) * w }
        repeat(3) {
            for (y in 0 until h) {
                val rowOff = y * w
                var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val p = pix[rowOff + k.coerceIn(0, w - 1)]
                    sr += (p ushr 16) and 0xFF; sg += (p ushr 8) and 0xFF; sb += p and 0xFF
                }
                for (x in 0 until w) {
                    tmp[rowOff + x] = (0xFF shl 24) or (divTab[sr] shl 16) or (divTab[sg] shl 8) or divTab[sb]
                    val pOut = pix[rowOff + xMin[x]]
                    val pIn = pix[rowOff + xMax[x]]
                    sr += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    sg += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    sb += (pIn and 0xFF) - (pOut and 0xFF)
                }
            }
            for (x in 0 until w) {
                var sr = 0; var sg = 0; var sb = 0
                for (k in -r..r) {
                    val p = tmp[k.coerceIn(0, h - 1) * w + x]
                    sr += (p ushr 16) and 0xFF; sg += (p ushr 8) and 0xFF; sb += p and 0xFF
                }
                var idx = x
                for (y in 0 until h) {
                    pix[idx] = (0xFF shl 24) or (divTab[sr] shl 16) or (divTab[sg] shl 8) or divTab[sb]
                    val pOut = tmp[yMin[y] + x]
                    val pIn = tmp[yMax[y] + x]
                    sr += ((pIn ushr 16) and 0xFF) - ((pOut ushr 16) and 0xFF)
                    sg += ((pIn ushr 8) and 0xFF) - ((pOut ushr 8) and 0xFF)
                    sb += (pIn and 0xFF) - (pOut and 0xFF)
                    idx += w
                }
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(pix, 0, w, 0, 0, w, h) }
    }

    private fun decodeSampled(bytes: ByteArray, req: Int, preferRgb565: Boolean = false): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var s = 1; val m = max(opts.outWidth, opts.outHeight)
        while (m / (s * 2) >= req) s *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = s
            if (preferRgb565) inPreferredConfig = Bitmap.Config.RGB_565
        }) ?: return null
        val curMax = max(raw.width, raw.height)
        if (curMax > (req * 1.25f).toInt()) {
            val scale = req.toFloat() / curMax.toFloat()
            val nw = (raw.width * scale).roundToInt().coerceAtLeast(1)
            val nh = (raw.height * scale).roundToInt().coerceAtLeast(1)
            val scaled = runCatching { Bitmap.createScaledBitmap(raw, nw, nh, true) }.getOrNull()
            if (scaled != null && scaled !== raw) { raw.recycle(); return scaled }
        }
        return raw
    }

    internal fun extractPalette(bmp: Bitmap?): Triple<Color, Color, Color> {
        if (bmp == null) return Triple(Color(0xFF1F2A44), Color(0xFF101522), Color(0xFF38BDF8))
        val rawSm = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        val sm = if (Build.VERSION.SDK_INT >= 26 && rawSm.config == Bitmap.Config.HARDWARE) {
            rawSm.copy(Bitmap.Config.ARGB_8888, false).also { if (rawSm !== bmp) rawSm.recycle() }
        } else rawSm
        val hsv = FloatArray(3); var sSin = 0.0; var sCos = 0.0; var sSat = 0.0; var wSum = 0.0
        val smW = sm.width; val smH = sm.height
        val px = IntArray(smW * smH)
        sm.getPixels(px, 0, smW, 0, 0, smW, smH)
        for (c in px) {
            AndroidColor.colorToHSV(c, hsv)
            val s = hsv[1]; val v = hsv[2]
            if (v < 0.12f || (v > 0.98f && s < 0.1f)) continue
            val w = (s * s + 0.05f) * (if (v in 0.2f..0.92f) 1.0 else 0.3)
            val rad = hsv[0] * PI / 180.0
            sSin += sin(rad) * w; sCos += cos(rad) * w; sSat += s * w; wSum += w
        }
        if (sm !== bmp) sm.recycle()
        if (wSum < 0.25) return Triple(Color(0xFF282D38), Color(0xFF14171E), Color(0xFFE2E8F0))
        val sat = (sSat / wSum).toFloat()
        if (sat < 0.14f) return Triple(Color(0xFF2A2F3A), Color(0xFF151820), Color(0xFFE2E8F0))
        val hue = (((atan2(sSin, sCos) * 180.0 / PI) + 360.0) % 360.0).toFloat().coerceIn(0f, 359.9f)
        return Triple(Color.hsv(hue, sat.coerceIn(0.38f, 0.78f), 0.48f), Color.hsv(hue, sat.coerceIn(0.32f, 0.68f), 0.18f), Color.hsv(hue, sat.coerceIn(0.55f, 0.90f), 0.95f))
    }
}
