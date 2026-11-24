package com.aidj.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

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
)

object TrackRepository {
    fun scanTracks(context: Context): List<Track> {
        val indexMap = loadIndex()
        val spotify = queryAudio(context, onlySpotifyFlac = true, indexMap = indexMap)
        return spotify.ifEmpty { queryAudio(context, onlySpotifyFlac = false, indexMap = indexMap) }
    }

    private fun loadIndex(): Map<String, JSONObject> {
        val map = HashMap<String, JSONObject>()
        try {
            val f = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "SpotifyFLAC/dj_index.json")
            if (f.exists() && f.canRead()) {
                val root = JSONObject(f.readText())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    root.optJSONObject(k)?.let { map[k] = it }
                }
            }
        } catch (_: Exception) {}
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
                    )
                )
            }
        }
        return list
    }

    fun pickNext(current: Track?, pool: List<Track>, recent: Set<Long>, vibeShift: Boolean): Track? {
        if (pool.isEmpty()) return null
        val fresh = pool.filter { it.id !in recent }.ifEmpty { pool }
        if (current == null || vibeShift) {
            val diff = if (current != null) fresh.filter {
                !it.artist.equals(current.artist, true) && (current.bpm <= 0f || it.bpm <= 0f || abs(it.bpm - current.bpm) > 12f)
            } else fresh
            return (diff.ifEmpty { fresh }).random()
        }
        if (current.bpm > 0f) {
            val scored = fresh.filter { it.id != current.id }.map { t ->
                var score = 0f
                if (t.bpm > 0f) {
                    val ratio = t.bpm / current.bpm
                    val diff = minOf(abs(ratio - 1f), abs(ratio - 0.5f), abs(ratio - 2f))
                    score += (1f - (diff / 0.12f).coerceIn(0f, 1f)) * 70f
                }
                score += (1f - abs(t.energy - current.energy)) * 25f
                if (!t.artist.equals(current.artist, true)) score += 10f
                if (current.key.isNotEmpty() && t.key == current.key) score += 15f
                t to (score + (Math.random() * 12.0).toFloat())
            }.sortedByDescending { it.second }
            if (scored.isNotEmpty()) return scored.take(5).random().first
        }
        return fresh.filter { !it.artist.equals(current.artist, true) }.ifEmpty { fresh }.random()
    }
}
