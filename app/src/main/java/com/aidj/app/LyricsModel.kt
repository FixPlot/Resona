package com.aidj.app

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

enum class LyricSyncType { SYLLABLE, WORD, LINE, UNSYNCED }
enum class LyricAlign { LEFT, RIGHT }

@Immutable
data class LyricSyllable(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val spaceAfter: Boolean = true
)

@Immutable
data class LyricLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val syllables: List<LyricSyllable> = emptyList(),
    val bgVocals: List<LyricLine> = emptyList(),
    val alignment: LyricAlign = LyricAlign.LEFT,
    val isInterlude: Boolean = false
) {
    val timeMs: Long get() = startMs
}

@Immutable
data class TrackLyrics(
    val lines: List<LyricLine> = emptyList(),
    val syncType: LyricSyncType = LyricSyncType.UNSYNCED,
    val source: String = "",
    val credits: String = ""
) {
    val isSynced: Boolean get() = syncType != LyricSyncType.UNSYNCED
    val isRichSynced: Boolean get() = syncType == LyricSyncType.SYLLABLE || syncType == LyricSyncType.WORD
    val hasLyrics: Boolean get() = lines.any { !it.isInterlude && it.text.isNotBlank() }

    fun toJson(): JSONObject = JSONObject().apply {
        put("sync", syncType.name)
        put("src", source)
        put("cred", credits)
        put("lines", JSONArray().apply { lines.forEach { put(lineToJson(it)) } })
    }

    companion object {
        private fun sylToJson(s: LyricSyllable) = JSONObject()
            .put("t", s.text).put("s", s.startMs).put("e", s.endMs).put("sp", s.spaceAfter)

        private fun lineToJson(l: LyricLine): JSONObject = JSONObject().apply {
            put("s", l.startMs); put("e", l.endMs); put("t", l.text)
            if (l.alignment == LyricAlign.RIGHT) put("al", "R")
            if (l.isInterlude) put("il", true)
            if (l.syllables.isNotEmpty()) put("sy", JSONArray().apply { l.syllables.forEach { put(sylToJson(it)) } })
            if (l.bgVocals.isNotEmpty()) put("bg", JSONArray().apply { l.bgVocals.forEach { put(lineToJson(it)) } })
        }

        private fun lineFromJson(o: JSONObject): LyricLine {
            val sylArr = o.optJSONArray("sy")
            val syls = if (sylArr != null) List(sylArr.length()) { i ->
                val so = sylArr.getJSONObject(i)
                LyricSyllable(so.optString("t"), so.optLong("s"), so.optLong("e"), so.optBoolean("sp", true))
            } else emptyList()
            val bgArr = o.optJSONArray("bg")
            val bgs = if (bgArr != null) List(bgArr.length()) { i ->
                lineFromJson(bgArr.getJSONObject(i))
            } else emptyList()
            return LyricLine(
                startMs = o.optLong("s", -1L),
                endMs = o.optLong("e", -1L),
                text = o.optString("t", ""),
                syllables = syls,
                bgVocals = bgs,
                alignment = if (o.optString("al") == "R") LyricAlign.RIGHT else LyricAlign.LEFT,
                isInterlude = o.optBoolean("il", false)
            )
        }

        fun fromJson(raw: String): TrackLyrics? = runCatching {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("lines") ?: return null
            val list = List(arr.length()) { i -> lineFromJson(arr.getJSONObject(i)) }
            val sync = runCatching { LyricSyncType.valueOf(o.optString("sync", "UNSYNCED")) }.getOrDefault(LyricSyncType.UNSYNCED)
            TrackLyrics(list, sync, o.optString("src", ""), o.optString("cred", ""))
        }.getOrNull()
    }
}
