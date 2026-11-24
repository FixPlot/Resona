package com.aidj.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.Size
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

data class TrackVisuals(
    val bitmap: Bitmap? = null,
    val bgTop: Color = Color(0xFF1F2A44),
    val bgMid: Color = Color(0xFF101522),
    val accent: Color = Color(0xFF38BDF8),
    val audioSpec: String = ""
)

object ArtworkLoader {
    suspend fun load(ctx: Context, track: Track): TrackVisuals = withContext(Dispatchers.IO) {
        var bmp: Bitmap? = null
        var sr: Int? = null
        var br: Int? = null
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(ctx, track.uri)
            mmr.embeddedPicture?.let { bytes -> bmp = decodeSampled(bytes, 720) }
            br = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
            if (Build.VERSION.SDK_INT >= 31) {
                sr = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull()
            }
        } catch (_: Exception) {
        } finally {
            runCatching { mmr.release() }
        }

        if (bmp == null && Build.VERSION.SDK_INT >= 29) {
            bmp = runCatching { ctx.contentResolver.loadThumbnail(track.uri, Size(640, 640), null) }.getOrNull()
        }

        val parts = ArrayList<String>()
        if (sr != null && sr > 0) {
            parts.add(if (sr % 1000 == 0) "${sr / 1000} KHZ" else String.format(Locale.US, "%.1f KHZ", sr / 1000f))
        }
        if (br != null && br > 0) parts.add("${br / 1000} KBPS")
        val ext = track.fileName.substringAfterLast('.', "").uppercase(Locale.US)
        if (ext.length in 2..5) parts.add(ext)
        if (track.bpm > 0f) parts.add("${track.bpm.toInt()} BPM")
        val spec = parts.joinToString(" · ")

        val (top, mid, acc) = extractPalette(bmp)
        TrackVisuals(bmp, top, mid, acc, spec)
    }

    private fun decodeSampled(bytes: ByteArray, reqSize: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        var sample = 1
        val maxDim = max(opts.outWidth, opts.outHeight)
        while (maxDim / sample > reqSize * 2) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun extractPalette(bmp: Bitmap?): Triple<Color, Color, Color> {
        if (bmp == null) return Triple(Color(0xFF1F2A44), Color(0xFF101522), Color(0xFF38BDF8))
        val small = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        val hsv = FloatArray(3)
        var sumSin = 0.0
        var sumCos = 0.0
        var sumSat = 0.0
        var wSum = 0.0
        for (y in 0 until small.height) {
            for (x in 0 until small.width) {
                AndroidColor.colorToHSV(small.getPixel(x, y), hsv)
                val s = hsv[1]
                val v = hsv[2]
                if (v < 0.12f || v > 0.98f && s < 0.1f) continue
                val w = (s * s + 0.05f) * (if (v in 0.2f..0.92f) 1.0 else 0.3)
                val rad = hsv[0] * PI / 180.0
                sumSin += sin(rad) * w
                sumCos += cos(rad) * w
                sumSat += s * w
                wSum += w
            }
        }
        if (small !== bmp) small.recycle()
        if (wSum < 0.25) return Triple(Color(0xFF282D38), Color(0xFF14171E), Color(0xFFE2E8F0))
        val avgSat = (sumSat / wSum).toFloat()
        if (avgSat < 0.14f) return Triple(Color(0xFF2A2F3A), Color(0xFF151820), Color(0xFFE2E8F0))
        val hue = (((atan2(sumSin, sumCos) * 180.0 / PI) + 360.0) % 360.0).toFloat().coerceIn(0f, 359.9f)
        val top = Color.hsv(hue, avgSat.coerceIn(0.38f, 0.78f), 0.48f)
        val mid = Color.hsv(hue, avgSat.coerceIn(0.32f, 0.68f), 0.18f)
        val acc = Color.hsv(hue, avgSat.coerceIn(0.55f, 0.90f), 0.95f)
        return Triple(top, mid, acc)
    }
}
