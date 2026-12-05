package com.aidj.app

import androidx.compose.runtime.Immutable
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

@Immutable
data class EditSyl(
    val text: String,
    val startMs: Long = -1L,
    val endMs: Long = -1L,
    val spaceAfter: Boolean = true
)

@Immutable
data class EditBg(
    val text: String,
    val startMs: Long = -1L,
    val endMs: Long = -1L,
    val syllables: List<EditSyl> = emptyList()
)

@Immutable
data class EditLine(
    val id: Long,
    val text: String,
    val startMs: Long = -1L,
    val endMs: Long = -1L,
    val isRight: Boolean = false,
    val syllables: List<EditSyl> = emptyList(),
    val bgVocals: List<EditBg> = emptyList()
)

@Immutable
data class EditDraft(
    val lines: List<EditLine> = emptyList(),
    val songwriters: String = ""
)

object LyricsEditorCodec {
    private val idGen = AtomicLong(1L)
    fun nextId(): Long = idGen.getAndIncrement()

    private val RU_VOWELS = setOf('а','е','ё','и','о','у','ы','э','ю','я','А','Е','Ё','И','О','У','Ы','Э','Ю','Я')
    private val EN_VOWELS = setOf('a','e','i','o','u','y','A','E','I','O','U','Y')

    fun isVowel(c: Char): Boolean = c in RU_VOWELS || c in EN_VOWELS

    fun fmtMs(ms: Long): String {
        if (ms < 0L) return "--:--.--"
        val m = ms / 60_000L
        val s = (ms % 60_000L) / 1000L
        val cs = (ms % 1000L) / 10L
        return String.format(Locale.US, "%02d:%02d.%02d", m, s, cs)
    }

    fun joinSylText(syls: List<EditSyl>): String = buildString {
        syls.forEachIndexed { idx, s ->
            append(s.text)
            if (s.spaceAfter && idx < syls.lastIndex) append(' ')
        }
    }.trim()

    fun joinSylWithSlashes(syls: List<EditSyl>): String = buildString {
        syls.forEachIndexed { idx, s ->
            append(s.text)
            if (idx < syls.lastIndex) append(if (s.spaceAfter) ' ' else '/')
        }
    }.trim()

    fun splitWordAuto(word: String): List<String> {
        val w = word.trim()
        if (w.length <= 2) return listOf(w)
        if ('/' in w) return w.split('/').filter { it.isNotEmpty() }.ifEmpty { listOf(w) }

        // Split on explicit hyphens first (e.g. "do-o-o-o" -> "do-", "o-", "o-", "o")
        if ('-' in w) {
            val parts = ArrayList<String>()
            var cur = StringBuilder()
            for (c in w) {
                cur.append(c)
                if (c == '-') { parts.add(cur.toString()); cur = StringBuilder() }
            }
            if (cur.isNotEmpty()) parts.add(cur.toString())
            if (parts.size > 1) return parts.flatMap { p ->
                if (p.length > 4 && !p.endsWith("-")) splitSimpleWord(p) else listOf(p)
            }
        }
        return splitSimpleWord(w)
    }

    private fun splitSimpleWord(word: String): List<String> {
        val w = word
        if (w.length <= 3) return listOf(w)
        val vPos = ArrayList<Int>()
        var inV = false
        for (i in w.indices) {
            val v = isVowel(w[i])
            if (v && !inV) vPos.add(i)
            inV = v
        }
        // Handle silent English trailing 'e' & contractions (e.g. "time", "while", "there's", "you're")
        val hasCyrillic = w.any { it in '\u0400'..'\u04FF' }
        if (!hasCyrillic && vPos.size >= 2) {
            val apos = w.indexOf('\'').takeIf { it > 0 } ?: w.indexOf('’').takeIf { it > 0 }
            if (apos != null) vPos.removeAll { it > apos }
            val stemEnd = if (apos != null) apos - 1 else w.indexOfLast { it.isLetter() }
            if (vPos.size >= 2 && stemEnd > 1 && w[stemEnd].lowercaseChar() == 'e' && vPos.last() == stemEnd) {
                val prevCh = w[stemEnd - 1].lowercaseChar()
                val isSyllabicLe = prevCh == 'l' && stemEnd >= 2 && !isVowel(w[stemEnd - 2])
                if (!isSyllabicLe) vPos.removeAt(vPos.lastIndex)
            }
        }
        if (vPos.size <= 1) return listOf(w)

        val cuts = ArrayList<Int>()
        for (k in 0 until vPos.lastIndex) {
            var vEnd = vPos[k]
            while (vEnd + 1 < vPos[k + 1] && isVowel(w[vEnd + 1])) vEnd++
            val gap = vPos[k + 1] - vEnd - 1
            val cut = when {
                gap <= 0 -> vEnd + 1
                gap == 1 -> vEnd + 1
                else -> vEnd + 1 + (gap / 2)
            }
            if (cut in 1 until w.length && (cuts.isEmpty() || cut > cuts.last())) cuts.add(cut)
        }
        if (cuts.isEmpty()) return listOf(w)
        val out = ArrayList<String>(cuts.size + 1)
        var prev = 0
        for (c in cuts) {
            out.add(w.substring(prev, c))
            prev = c
        }
        if (prev < w.length) out.add(w.substring(prev))
        return out.filter { it.isNotEmpty() }
    }

    fun splitTextToSyllables(text: String): List<EditSyl> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val out = ArrayList<EditSyl>()
        words.forEachIndexed { wIdx, word ->
            val parts = splitWordAuto(word)
            parts.forEachIndexed { pIdx, part ->
                val isLastPart = pIdx == parts.lastIndex
                val isLastWord = wIdx == words.lastIndex
                out.add(EditSyl(text = part, spaceAfter = isLastPart && !isLastWord))
            }
        }
        return out
    }

    fun splitTextToWords(text: String): List<EditSyl> {
        val words = text.trim().replace("/", "").split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.mapIndexed { idx, w -> EditSyl(text = w, spaceAfter = idx < words.lastIndex) }
    }

    fun draftToPlainText(draft: EditDraft): String = buildString {
        draft.lines.forEachIndexed { idx, line ->
            val main = if (line.syllables.isNotEmpty()) joinSylWithSlashes(line.syllables) else line.text
            if (line.isRight) append("> ")
            append(main)
            for (bg in line.bgVocals) {
                append('\n')
                val bgText = if (bg.syllables.isNotEmpty()) joinSylWithSlashes(bg.syllables) else bg.text
                append("bg: ").append(bgText)
            }
            if (idx < draft.lines.lastIndex) append('\n')
        }
    }

    private fun mergeSyllableTimings(parsed: List<EditSyl>, oldSyls: List<EditSyl>?): List<EditSyl> {
        if (parsed.isEmpty() || oldSyls.isNullOrEmpty()) return parsed
        if (parsed.size == oldSyls.size && parsed.indices.all { parsed[it].text.equals(oldSyls[it].text, true) }) {
            return parsed.mapIndexed { i, ns -> ns.copy(startMs = oldSyls[i].startMs, endMs = oldSyls[i].endMs) }
        }
        return parsed
    }

    fun plainTextToDraft(raw: String, existing: EditDraft): EditDraft {
        val out = ArrayList<EditLine>()
        val rawLines = raw.replace("\r\n", "\n").split('\n')
        var prevIdx = 0
        var lastMatchedOld: EditLine? = null

        for (rawLine in rawLines) {
            var s = rawLine.trim()
            if (s.isEmpty()) continue
            val isBg = s.startsWith("bg:", true) || (s.startsWith("(") && s.endsWith(")") && s.length > 2 && out.isNotEmpty())
            if (isBg && out.isNotEmpty()) {
                val bgBody = if (s.startsWith("bg:", true)) s.drop(3).trim() else s.removePrefix("(").removeSuffix(")").trim()
                if (bgBody.isEmpty()) continue
                val hasSlashes = '/' in bgBody
                val syls = if (hasSlashes) splitTextToSyllables(bgBody) else emptyList()
                val clean = if (hasSlashes) joinSylText(syls) else bgBody
                val last = out.last()
                val bgIdxNow = last.bgVocals.size
                val matchedBg = lastMatchedOld?.bgVocals?.getOrNull(bgIdxNow)?.takeIf { it.text.equals(clean, true) }
                    ?: lastMatchedOld?.bgVocals?.firstOrNull { it.text.equals(clean, true) }
                val newBg = if (matchedBg != null && !hasSlashes) {
                    matchedBg
                } else {
                    EditBg(clean, matchedBg?.startMs ?: -1L, matchedBg?.endMs ?: -1L, mergeSyllableTimings(syls, matchedBg?.syllables))
                }
                out[out.lastIndex] = last.copy(bgVocals = last.bgVocals + newBg)
                continue
            }

            var isRight = false
            if (s.startsWith(">")) { isRight = true; s = s.drop(1).trim() }
            if (s.isEmpty()) continue

            val hasSlashes = '/' in s
            val parsedSyls = if (hasSlashes) splitTextToSyllables(s) else emptyList()
            val cleanText = if (hasSlashes) joinSylText(parsedSyls) else s

            val old = existing.lines.getOrNull(prevIdx)?.takeIf { it.text.equals(cleanText, true) }
                ?: existing.lines.firstOrNull { it.text.equals(cleanText, true) }
            lastMatchedOld = old
            prevIdx++

            if (old != null && !hasSlashes) {
                out.add(old.copy(isRight = isRight, bgVocals = emptyList()))
            } else {
                out.add(
                    EditLine(
                        id = old?.id ?: nextId(),
                        text = cleanText,
                        startMs = old?.startMs ?: -1L,
                        endMs = old?.endMs ?: -1L,
                        isRight = isRight,
                        syllables = mergeSyllableTimings(parsedSyls, old?.syllables)
                    )
                )
            }
        }
        return existing.copy(lines = out)
    }

    private val swRegex = Regex("""<(?:\w+:)?songwriter[^>]*>(.*?)</(?:\w+:)?songwriter>""", RegexOption.IGNORE_CASE)

    fun fromTrackLyrics(lyrics: TrackLyrics?, rawText: String? = null): EditDraft {
        val swXml = rawText?.let { raw ->
            swRegex.findAll(raw).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        }.orEmpty()
        val sw = swXml.ifEmpty {
            val cr = lyrics?.credits?.trim().orEmpty()
            when {
                cr.isEmpty() -> ""
                cr.contains("Written by ", true) -> cr.lines().firstOrNull { it.startsWith("Written by ", true) }?.substringAfter("Written by ", "")?.trim().orEmpty()
                !cr.startsWith("Community", true) && !cr.contains("Made by @") -> cr
                else -> ""
            }
        }
        if (lyrics == null || !lyrics.hasLyrics) return EditDraft(emptyList(), sw)
        val lines = lyrics.lines.mapNotNull { l ->
            if (l.text.isBlank() && l.syllables.isEmpty()) return@mapNotNull null
            val syls = l.syllables.map { s -> EditSyl(s.text, s.startMs, s.endMs, s.spaceAfter) }
            val bgs = l.bgVocals.mapNotNull { b ->
                if (b.text.isBlank() && b.syllables.isEmpty()) return@mapNotNull null
                EditBg(
                    text = b.text.ifBlank { joinSylText(b.syllables.map { EditSyl(it.text, it.startMs, it.endMs, it.spaceAfter) }) },
                    startMs = b.startMs,
                    endMs = b.endMs,
                    syllables = b.syllables.map { EditSyl(it.text, it.startMs, it.endMs, it.spaceAfter) }
                )
            }
            EditLine(
                id = nextId(),
                text = l.text.ifBlank { joinSylText(syls) },
                startMs = l.startMs,
                endMs = l.endMs,
                isRight = l.alignment == LyricAlign.RIGHT,
                syllables = syls,
                bgVocals = bgs
            )
        }
        return EditDraft(lines, sw)
    }

    fun shiftAll(draft: EditDraft, deltaMs: Long): EditDraft {
        if (deltaMs == 0L) return draft
        fun sh(t: Long) = if (t < 0L) -1L else (t + deltaMs).coerceAtLeast(0L)
        return draft.copy(
            lines = draft.lines.map { l ->
                l.copy(
                    startMs = sh(l.startMs),
                    endMs = sh(l.endMs),
                    syllables = l.syllables.map { s -> s.copy(startMs = sh(s.startMs), endMs = sh(s.endMs)) },
                    bgVocals = l.bgVocals.map { b ->
                        b.copy(
                            startMs = sh(b.startMs),
                            endMs = sh(b.endMs),
                            syllables = b.syllables.map { s -> s.copy(startMs = sh(s.startMs), endMs = sh(s.endMs)) }
                        )
                    }
                )
            }
        )
    }

    private fun xmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun ttmlClock(ms: Long): String {
        val c = ms.coerceAtLeast(0L)
        val m = c / 60_000L
        val s = (c % 60_000L) / 1000L
        val rem = c % 1000L
        return String.format(Locale.US, "%02d:%02d.%03d", m, s, rem)
    }

    private fun lrcClock(ms: Long): String {
        val c = ms.coerceAtLeast(0L)
        val m = c / 60_000L
        val s = (c % 60_000L) / 1000L
        val cs = (c % 1000L) / 10L
        return String.format(Locale.US, "%02d:%02d.%02d", m, s, cs)
    }

    fun hasAnySync(draft: EditDraft): Boolean = draft.lines.any { l ->
        l.startMs >= 0L || l.syllables.any { it.startMs >= 0L } || l.bgVocals.any { it.startMs >= 0L }
    }

    fun toTtml(draft: EditDraft, durationMs: Long = 0L): String {
        val hasSylSync = draft.lines.any { l -> l.syllables.any { it.startMs >= 0L } }
        val hasAny = hasAnySync(draft)
        val timingAttr = when {
            hasSylSync -> "Syllable"
            hasAny -> "Line"
            else -> "None"
        }
        val hasDuet = draft.lines.any { it.isRight }
        val sb = StringBuilder(4096)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<tt xmlns=\"http://www.w3.org/ns/ttml\" ")
        sb.append("xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" ")
        sb.append("xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" ")
        sb.append("itunes:timing=\"").append(timingAttr).append("\">\n")
        sb.append("  <head>\n    <metadata>\n")
        sb.append("      <ttm:agent type=\"person\" xml:id=\"v1\"/>\n")
        if (hasDuet) sb.append("      <ttm:agent type=\"person\" xml:id=\"v2\"/>\n")
        val writers = draft.songwriters.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }
        if (writers.isNotEmpty()) {
            sb.append("      <iTunesMetadata xmlns=\"http://music.apple.com/lyric-ttml-internal\">\n")
            sb.append("        <songwriters>\n")
            for (w in writers) sb.append("          <songwriter>").append(xmlEsc(w)).append("</songwriter>\n")
            sb.append("        </songwriters>\n      </iTunesMetadata>\n")
        }
        sb.append("    </metadata>\n  </head>\n")
        val durAttr = if (durationMs > 0L) " dur=\"${ttmlClock(durationMs)}\"" else ""
        sb.append("  <body").append(durAttr).append(">\n    <div>\n")

        draft.lines.forEachIndexed { idx, line ->
            val agent = if (line.isRight) "v2" else "v1"
            val timedSyls = line.syllables.filter { it.startMs >= 0L }
            val start = when {
                line.startMs >= 0L -> line.startMs
                timedSyls.isNotEmpty() -> timedSyls.first().startMs
                else -> -1L
            }
            val nextStart = draft.lines.getOrNull(idx + 1)?.let { nl ->
                if (nl.startMs >= 0L) nl.startMs else nl.syllables.firstOrNull { it.startMs >= 0L }?.startMs ?: -1L
            } ?: -1L
            val sylLastEnd = timedSyls.lastOrNull()?.let { maxOf(it.startMs + 120L, it.endMs) } ?: -1L
            val end = if (start >= 0L) {
                val base = when {
                    line.endMs > start -> line.endMs
                    sylLastEnd > start -> sylLastEnd
                    nextStart > start -> minOf(nextStart, start + 6000L)
                    else -> start + 3500L
                }
                maxOf(base, sylLastEnd)
            } else -1L

            sb.append("      <p")
            if (start >= 0L) sb.append(" begin=\"").append(ttmlClock(start)).append("\" end=\"").append(ttmlClock(end)).append("\"")
            sb.append(" ttm:agent=\"").append(agent).append("\">")

            if (line.syllables.isNotEmpty() && timedSyls.isNotEmpty()) {
                line.syllables.forEachIndexed { sIdx, syl ->
                    val sS = if (syl.startMs >= 0L) syl.startMs else maxOf(start, 0L)
                    val sE = if (syl.endMs > sS) syl.endMs else (line.syllables.getOrNull(sIdx + 1)?.startMs?.takeIf { it > sS } ?: maxOf(sS + 180L, end))
                    sb.append("<span begin=\"").append(ttmlClock(sS)).append("\" end=\"").append(ttmlClock(sE)).append("\">")
                    sb.append(xmlEsc(syl.text)).append("</span>")
                    if (syl.spaceAfter && sIdx < line.syllables.lastIndex) sb.append(' ')
                }
            } else {
                sb.append(xmlEsc(line.text))
            }

            for (bg in line.bgVocals) {
                val bgTimedSyls = bg.syllables.filter { it.startMs >= 0L }
                val bS = when {
                    bg.startMs >= 0L -> bg.startMs
                    bgTimedSyls.isNotEmpty() -> bgTimedSyls.first().startMs
                    else -> start
                }
                val bSylEnd = bgTimedSyls.lastOrNull()?.let { maxOf(it.startMs + 120L, it.endMs) } ?: -1L
                val bE = if (bS >= 0L) maxOf(if (bg.endMs > bS) bg.endMs else (bS + 2500L), bSylEnd) else -1L
                sb.append("<span ttm:role=\"x-bg\"")
                if (bS >= 0L) sb.append(" begin=\"").append(ttmlClock(bS)).append("\" end=\"").append(ttmlClock(bE)).append("\"")
                sb.append(">")
                if (bg.syllables.isNotEmpty() && bgTimedSyls.isNotEmpty()) {
                    bg.syllables.forEachIndexed { bsIdx, bs ->
                        val sS = if (bs.startMs >= 0L) bs.startMs else maxOf(bS, 0L)
                        val sE = if (bs.endMs > sS) bs.endMs else (bg.syllables.getOrNull(bsIdx + 1)?.startMs?.takeIf { it > sS } ?: maxOf(sS + 160L, bE))
                        sb.append("<span begin=\"").append(ttmlClock(sS)).append("\" end=\"").append(ttmlClock(sE)).append("\">")
                        sb.append(xmlEsc(bs.text)).append("</span>")
                        if (bs.spaceAfter && bsIdx < bg.syllables.lastIndex) sb.append(' ')
                    }
                } else {
                    sb.append(xmlEsc(bg.text))
                }
                sb.append("</span>")
            }
            sb.append("</p>\n")
        }

        sb.append("    </div>\n  </body>\n</tt>\n")
        return sb.toString()
    }

    fun toLrc(draft: EditDraft, track: Track? = null): String = buildString {
        if (track != null) {
            append("[ti:").append(track.title).append("]\n")
            append("[ar:").append(track.artist).append("]\n")
            if (track.album.isNotBlank()) append("[al:").append(track.album).append("]\n")
        }
        if (draft.songwriters.isNotBlank()) append("[au:").append(draft.songwriters).append("]\n")
        for (line in draft.lines) {
            val timedSyls = line.syllables.filter { it.startMs >= 0L }
            val start = if (line.startMs >= 0L) line.startMs else timedSyls.firstOrNull()?.startMs ?: -1L
            if (start >= 0L) append('[').append(lrcClock(start)).append("] ")
            if (line.isRight) append("v2: ")
            if (timedSyls.isNotEmpty()) {
                line.syllables.forEachIndexed { idx, s ->
                    val ts = if (s.startMs >= 0L) s.startMs else maxOf(start, 0L)
                    append('<').append(lrcClock(ts)).append('>').append(s.text)
                    if (s.spaceAfter && idx < line.syllables.lastIndex) append(' ')
                }
            } else {
                append(line.text)
            }
            append('\n')
            for (bg in line.bgVocals) {
                val bS = if (bg.startMs >= 0L) bg.startMs else bg.syllables.firstOrNull { it.startMs >= 0L }?.startMs ?: start
                if (bS >= 0L) append('[').append(lrcClock(bS)).append("] ")
                append("[bg:").append(bg.text).append("]\n")
            }
        }
    }

    fun toPreviewLyrics(draft: EditDraft, durationMs: Long): TrackLyrics {
        if (draft.lines.isEmpty()) return TrackLyrics()
        val ttml = toTtml(draft, durationMs)
        val parsed = LyricsParsers.parseAuto(ttml, "Lyrics Studio")
        if (parsed.hasLyrics) return parsed
        return LyricsParsers.parseLrc(toLrc(draft), "Lyrics Studio")
    }
}
