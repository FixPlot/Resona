package com.aidj.app

import android.content.ContentUris
import androidx.compose.runtime.Immutable
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

@Immutable
data class Track(
    val id: Long,
    val uri: Uri,
    val title: String,
    val artist: String,
    val durationMs: Long,
    val fileName: String,
    val bpm: Float = 0f,
    val key: String = "",
    val energy: Float = 0.5f,
    val lufs: Float = -14f,
    val cueInMs: Long = 0L,
    val cueOutMs: Long = 0L,
    val waveform: String = "",
)

object TrackRepository {
    fun importIndexFromUri(context: Context, uri: Uri): Int {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return 0
        val root = JSONObject(text)
        File(context.filesDir, "dj_index.json").writeText(text)
        return root.length()
    }

    fun scanTracks(context: Context): List<Track> {
        val indexMap = loadIndex(context)
        val spotify = queryAudio(context, onlySpotifyFlac = true, indexMap = indexMap)
        return spotify.ifEmpty { queryAudio(context, onlySpotifyFlac = false, indexMap = indexMap) }
    }

    private fun loadIndex(context: Context): Map<String, JSONObject> {
        val map = HashMap<String, JSONObject>()
        val candidates = listOf(
            File(context.filesDir, "dj_index.json"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "SpotifyFLAC/dj_index.json")
        )
        for (f in candidates) {
            try {
                if (f.exists() && f.canRead()) {
                    val root = JSONObject(f.readText())
                    val keys = root.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        root.optJSONObject(k)?.let { map[k] = it }
                    }
                    if (map.isNotEmpty()) break
                }
            } catch (_: Exception) {}
        }
        return map
    }

    private fun queryAudio(ctx: Context, onlySpotifyFlac: Boolean, indexMap: Map<String, JSONObject>): List<Track> {
        val list = ArrayList<Track>()
        val proj = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        if (Build.VERSION.SDK_INT >= 29) proj.add(MediaStore.Audio.Media.RELATIVE_PATH)
        else @Suppress("DEPRECATION") proj.add(MediaStore.Audio.Media.DATA)

        val sel = if (onlySpotifyFlac) {
            if (Build.VERSION.SDK_INT >= 29) "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Audio.Media.DURATION} > 15000"
            else "${MediaStore.Audio.Media.DATA} LIKE ? AND ${MediaStore.Audio.Media.DURATION} > 15000"
        } else "${MediaStore.Audio.Media.DURATION} > 15000"
        val args = if (onlySpotifyFlac) arrayOf("%SpotifyFLAC%") else null

        ctx.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj.toTypedArray(), sel, args, null
        )?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val fnI = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = c.getLong(idI)
                val fn = c.getString(fnI) ?: ""
                val dur = c.getLong(durI)
                val meta = indexMap[fn]
                val rawArt = c.getString(artI)
                val rawTit = c.getString(titI)
                val artist = if (rawArt.isNullOrBlank() || rawArt == "<unknown>") fn.substringBefore(" - ", "Unknown") else rawArt
                val title = if (rawTit.isNullOrBlank()) fn.substringBeforeLast(".") else rawTit
                list.add(
                    Track(
                        id = id,
                        uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id),
                        title = title, artist = artist, durationMs = dur, fileName = fn,
                        bpm = meta?.optDouble("bpm", 0.0)?.toFloat() ?: 0f,
                        key = meta?.optString("key", "") ?: "",
                        energy = meta?.optDouble("energy", 0.5)?.toFloat() ?: 0.5f,
                        lufs = meta?.optDouble("lufs", -14.0)?.toFloat() ?: -14f,
                        cueInMs = ((meta?.optDouble("cue_in", 0.0) ?: 0.0) * 1000).toLong(),
                        cueOutMs = ((meta?.optDouble("cue_out", 0.0) ?: 0.0) * 1000).toLong(),
                        waveform = meta?.optString("peaks", "") ?: "",
                    )
                )
            }
        }
        return list
    }

    private fun parseCamelot(k: String): Pair<Int, Char>? {
        if (k.length < 2) return null
        val letter = k.last().uppercaseChar()
        if (letter != 'A' && letter != 'B') return null
        val num = k.dropLast(1).toIntOrNull() ?: return null
        return if (num in 1..12) num to letter else null
    }

    private fun camelotScore(k1: String, k2: String): Float {
        val c1 = parseCamelot(k1) ?: return 0f
        val c2 = parseCamelot(k2) ?: return 0f
        val step = (c2.first - c1.first + 12) % 12
        return when {
            c1.first == c2.first && c1.second == c2.second -> 28f
            (step == 1 || step == 11) && c1.second == c2.second -> 24f
            c1.first == c2.first && c1.second != c2.second -> 20f
            step == 2 && c1.second == c2.second -> 11f
            else -> 0f
        }
    }

    fun pickNext(current: Track?, pool: List<Track>, recent: Set<Long>, vibeShift: Boolean): Track? {
        if (pool.isEmpty()) return null
        val fresh = pool.filter { it.id !in recent }.ifEmpty { pool }
        if (current == null || vibeShift) {
            val diff = if (current != null) fresh.filter {
                !it.artist.equals(current.artist, true) && (current.bpm <= 0f || it.bpm <= 0f || abs(it.bpm - current.bpm) > 14f)
            } else fresh
            return (diff.ifEmpty { fresh }).random()
        }
        if (current.bpm > 0f) {
            val topT = arrayOfNulls<Track>(6)
            val topS = FloatArray(6) { Float.NEGATIVE_INFINITY }
            var found = 0
            for (t in fresh) {
                if (t.id == current.id) continue
                var score = (Math.random() * 10.0).toFloat()
                if (t.bpm > 0f) {
                    val ratio = t.bpm / current.bpm
                    val diff = minOf(abs(ratio - 1f), abs(ratio - 0.5f), abs(ratio - 2f))
                    score += (1f - (diff / 0.12f).coerceIn(0f, 1f)) * 70f
                }
                score += camelotScore(current.key, t.key)
                score += (1f - abs(t.energy - current.energy)) * 25f
                if (!t.artist.equals(current.artist, true)) score += 10f
                var minIdx = 0
                for (i in 1 until 6) if (topS[i] < topS[minIdx]) minIdx = i
                if (score > topS[minIdx]) {
                    if (topT[minIdx] == null) found++
                    topS[minIdx] = score; topT[minIdx] = t
                }
            }
            if (found > 0) {
                val cands = topT.filterNotNull()
                if (cands.isNotEmpty()) return cands.random()
            }
        }
        return fresh.filter { !it.artist.equals(current.artist, true) }.ifEmpty { fresh }.random()
    }
}
