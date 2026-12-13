package com.aidj.app

import android.util.Xml
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

object LyricsParsers {
    private val lineTsRx = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,4}))?]""")
    private val wordTsRx = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,4}))?>""")
    private val bgTagRx = Regex("""^\[bg:(.*)]$""", RegexOption.IGNORE_CASE)
    private val speakerRx = Regex("""^(v\d+|m|f|male|female)\s*:\s*""", RegexOption.IGNORE_CASE)

    fun parseAuto(raw: String, source: String = "Local"): TrackLyrics {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return TrackLyrics()
        if (trimmed.startsWith("<") && (trimmed.contains("<tt", true) || trimmed.contains("<body", true))) {
            return parseTtml(trimmed, source)
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val spicy = parseSpicyLyricsJson(trimmed, source)
            if (spicy.hasLyrics) return spicy
            val json = parseLyricsPlusJson(trimmed, source)
            if (json.hasLyrics) return json
        }
        return parseLrc(trimmed, source)
    }

    private fun parseClockMs(raw: String?): Long {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty()) return -1L
        if (s.endsWith("ms", true)) return s.dropLast(2).toDoubleOrNull()?.toLong() ?: -1L
        if (s.endsWith("s", true) && !s.contains(":")) {
            return s.dropLast(1).toDoubleOrNull()?.let { (it * 1000.0).toLong() } ?: -1L
        }
        val parts = s.split(':')
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull()?.let { (it * 1000.0).toLong() } ?: -1L
            2 -> {
                val m = parts[0].toLongOrNull() ?: return -1L
                val sec = parts[1].toDoubleOrNull() ?: return -1L
                m * 60_000L + (sec * 1000.0).toLong()
            }
            3 -> {
                val h = parts[0].toLongOrNull() ?: return -1L
                val m = parts[1].toLongOrNull() ?: return -1L
                val sec = parts[2].toDoubleOrNull() ?: return -1L
                h * 3_600_000L + m * 60_000L + (sec * 1000.0).toLong()
            }
            else -> -1L
        }
    }

    private fun tsMatchToMs(m: MatchResult): Long {
        val min = m.groupValues[1].toLongOrNull() ?: 0L
        val sec = m.groupValues[2].toLongOrNull() ?: 0L
        val fracStr = m.groupValues[3]
        val fracMs = when {
            fracStr.length == 1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            fracStr.length == 2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            fracStr.length >= 3 -> fracStr.take(3).toLongOrNull() ?: 0L
            else -> 0L
        }
        return min * 60_000L + sec * 1_000L + fracMs
    }

    private fun alignForAgent(agent: String?, primaryRef: Array<String?>): LyricAlign {
        val a = agent?.trim()?.lowercase().orEmpty()
        if (a.isEmpty()) return LyricAlign.LEFT
        if (a == "v2" || a == "v2000" || a == "f" || a == "female") return LyricAlign.RIGHT
        if (a == "v1" || a == "v1000" || a == "m" || a == "male") {
            if (primaryRef[0] == null) primaryRef[0] = a
            return LyricAlign.LEFT
        }
        val first = primaryRef[0]
        if (first == null) { primaryRef[0] = a; return LyricAlign.LEFT }
        return if (a == first) LyricAlign.LEFT else LyricAlign.RIGHT
    }

    fun parseTtml(xml: String, source: String = "TTML"): TrackLyrics {
        val lines = ArrayList<LyricLine>()
        val writers = LinkedHashSet<String>()
        val primaryAgent = arrayOf<String?>(null)
        var anySyl = false
        var hasSubWordSyl = false

        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(StringReader(xml))

            var isWordTiming = false
            var inP = false
            var pStart = -1L; var pEnd = -1L; var pAlign = LyricAlign.LEFT
            val pPlain = StringBuilder()
            val pSyls = ArrayList<LyricSyllable>()
            val pBgs = ArrayList<LyricLine>()

            var inBg = false
            var bgStart = -1L; var bgEnd = -1L
            val bgPlain = StringBuilder()
            val bgSyls = ArrayList<LyricSyllable>()

            var inWordSpan = false
            var ignoreSpanDepth = 0
            var spStart = -1L; var spEnd = -1L
            val spText = StringBuilder()
            var inWriter = false

            fun attr(name: String): String? {
                for (i in 0 until parser.attributeCount) {
                    val an = parser.getAttributeName(i)
                    if (an.equals(name, true) || an.endsWith(":$name", true)) return parser.getAttributeValue(i)
                }
                return null
            }

            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val tag = parser.name.substringAfter(':').lowercase()
                        when (tag) {
                            "tt" -> {
                                isWordTiming = attr("timing")?.equals("word", ignoreCase = true) == true
                            }
                            "songwriter" -> inWriter = true
                            "p" -> {
                                inP = true
                                pStart = parseClockMs(attr("begin"))
                                pEnd = parseClockMs(attr("end"))
                                pAlign = alignForAgent(attr("agent"), primaryAgent)
                                pPlain.setLength(0); pSyls.clear(); pBgs.clear()
                                inBg = false; inWordSpan = false; ignoreSpanDepth = 0
                            }
                            "span" -> if (inP) {
                                if (ignoreSpanDepth > 0) {
                                    ignoreSpanDepth++
                                } else {
                                    val role = attr("role")?.lowercase().orEmpty()
                                    val b = parseClockMs(attr("begin"))
                                    val e = parseClockMs(attr("end"))
                                    if (role == "x-translation" || role == "x-roman") {
                                        ignoreSpanDepth = 1
                                    } else if (role == "x-bg") {
                                        inBg = true
                                        bgStart = b; bgEnd = e
                                        bgPlain.setLength(0); bgSyls.clear()
                                    } else if (b >= 0L) {
                                        inWordSpan = true
                                        spStart = b; spEnd = e
                                        spText.setLength(0)
                                    }
                                }
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val txt = parser.text.orEmpty()
                        if (inWriter) {
                            val w = txt.trim()
                            if (w.isNotEmpty()) writers.add(w)
                        } else if (ignoreSpanDepth > 0) {
                            // skip translation/romanization spans
                        } else if (inWordSpan) {
                            spText.append(txt)
                        } else if (inBg) {
                            if (txt.any { it.isWhitespace() } && bgSyls.isNotEmpty()) {
                                val last = bgSyls.removeAt(bgSyls.lastIndex)
                                bgSyls.add(last.copy(spaceAfter = true))
                            }
                            bgPlain.append(txt)
                        } else if (inP) {
                            if (txt.any { it.isWhitespace() } && pSyls.isNotEmpty()) {
                                val last = pSyls.removeAt(pSyls.lastIndex)
                                pSyls.add(last.copy(spaceAfter = true))
                            }
                            pPlain.append(txt)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val tag = parser.name.substringAfter(':').lowercase()
                        when (tag) {
                            "songwriter" -> inWriter = false
                            "span" -> if (inP) {
                                if (ignoreSpanDepth > 0) {
                                    ignoreSpanDepth--
                                } else if (inWordSpan) {
                                    val rawS = spText.toString()
                                    val spBefore = rawS.firstOrNull()?.isWhitespace() == true
                                    val spAfter = rawS.lastOrNull()?.isWhitespace() == true
                                    val clean = rawS.trim()
                                    if (spBefore) {
                                        val tgt = if (inBg) bgSyls else pSyls
                                        if (tgt.isNotEmpty()) {
                                            val prev = tgt.removeAt(tgt.lastIndex)
                                            tgt.add(prev.copy(spaceAfter = true))
                                        }
                                    }
                                    if (clean.isNotEmpty()) {
                                        val sItem = LyricSyllable(clean, spStart, spEnd, spAfter)
                                        if (inBg) {
                                            bgSyls.add(sItem)
                                            if (bgPlain.isNotEmpty() && !bgPlain.endsWith(" ")) bgPlain.append(if (bgSyls.size > 1 && bgSyls[bgSyls.lastIndex - 1].spaceAfter) " " else "")
                                            bgPlain.append(clean)
                                        } else {
                                            pSyls.add(sItem)
                                            anySyl = true
                                        }
                                    }
                                    inWordSpan = false
                                } else if (inBg) {
                                    val builtText = if (bgSyls.isNotEmpty()) joinSyllables(bgSyls) else bgPlain.toString().trim()
                                    val cleanText = builtText.trim().removePrefix("(").removeSuffix(")").trim()
                                    if (cleanText.isNotEmpty()) {
                                        val cleanSyls = stripOuterParens(bgSyls)
                                        val st = bgStart.takeIf { it >= 0L } ?: cleanSyls.firstOrNull()?.startMs ?: pStart
                                        val en = bgEnd.takeIf { it >= 0L } ?: cleanSyls.lastOrNull()?.endMs ?: pEnd
                                        pBgs.add(LyricLine(st, en, cleanText, cleanSyls, emptyList(), pAlign, false))
                                    }
                                    inBg = false
                                }
                            }
                            "p" -> if (inP) {
                                if (isWordTiming && pSyls.size >= 2 && pSyls.dropLast(1).none { it.spaceAfter }) {
                                    for (k in pSyls.indices) pSyls[k] = pSyls[k].copy(spaceAfter = true)
                                }
                                val builtText = if (pSyls.isNotEmpty()) joinSyllables(pSyls) else pPlain.toString().replace(Regex("""\s+"""), " ").trim()
                                if (builtText.isNotEmpty()) {
                                    if (pSyls.dropLast(1).any { !it.spaceAfter }) hasSubWordSyl = true
                                    lines.add(LyricLine(pStart, pEnd, builtText, pSyls.toList(), pBgs.toList(), pAlign, false))
                                }
                                inP = false; inBg = false; inWordSpan = false
                            }
                        }
                    }
                }
                ev = parser.next()
            }
        }

        if (lines.isEmpty()) return TrackLyrics()
        val sync = when {
            anySyl && hasSubWordSyl -> LyricSyncType.SYLLABLE
            anySyl -> LyricSyncType.WORD
            TrackLyrics.hasValidSyncTimings(lines) -> LyricSyncType.LINE
            else -> LyricSyncType.UNSYNCED
        }
        return finalizeLyrics(lines, sync, source, writers.joinToString(", "))
    }

    fun parseLyricsPlusJson(raw: String, fallbackSource: String = "LyricsPlus"): TrackLyrics {
        return runCatching {
            val root = JSONObject(raw)
            val meta = root.optJSONObject("metadata")
            val src = meta?.optString("source")?.trim().orEmpty().ifEmpty { fallbackSource }

            // 1. Embedded TTML XML string (Better Lyrics / Unison / KPoe / Paxsenix)
            val embeddedTtml = root.optString("ttmlContent", root.optString("ttml", "")).trim()
                .ifEmpty { root.optString("lyrics", "").trim().takeIf { it.startsWith("<") }.orEmpty() }
            if (embeddedTtml.startsWith("<")) {
                val tRes = parseTtml(embeddedTtml, src)
                if (tRes.hasLyrics) return tRes
            }
            val embeddedLrc = root.optString("syncedLyrics", "").trim()
                .ifEmpty { root.optString("lrc", "").trim() }
                .ifEmpty { root.optString("lyrics", "").trim().takeIf { it.contains("[") && !it.startsWith("[{") }.orEmpty() }
            if (embeddedLrc.contains("[")) {
                val lRes = parseLrc(embeddedLrc, src)
                if (lRes.hasLyrics) return lRes
            }

            // 2. Paxsenix Apple Music structured `content` array
            val contentArr = root.optJSONArray("content")
            if (contentArr != null && contentArr.length() > 0) {
                val pax = parsePaxsenixContent(root, contentArr, src)
                if (pax.hasLyrics) return pax
            }

            // 3. Embedded Enhanced LRC
            val elrc = root.optString("elrc", "").trim()
            if (elrc.contains("<") && elrc.contains("[")) {
                val eRes = parseLrc(elrc, src)
                if (eRes.hasLyrics) return eRes
            }

            // 4. KPoe / LyricsPlus v2 `lyrics` / `lines` array
            val arr = root.optJSONArray("lyrics") ?: root.optJSONArray("lines") ?: return TrackLyrics()
            if (arr.length() == 0) return TrackLyrics()

            val writersArr = meta?.optJSONArray("songWriters") ?: meta?.optJSONArray("writers")
            val credits = if (writersArr != null && writersArr.length() > 0) {
                List(writersArr.length()) { writersArr.optString(it).trim() }.filter { it.isNotEmpty() }.joinToString(", ")
            } else ""

            val primaryAgent = arrayOf<String?>(null)
            val out = ArrayList<LyricLine>(arr.length())
            var anySyl = false
            var hasSubWord = false

            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val start = o.optLong("time", o.optLong("startTimeMs", -1L))
                val dur = o.optLong("duration", -1L)
                val endRaw = o.optLong("endTimeMs", if (start >= 0L && dur > 0L) start + dur else -1L)
                val elem = o.optJSONObject("element")
                val singer = elem?.optString("singer").orEmpty().ifEmpty { o.optString("singer", "") }
                val align = if (o.optBoolean("oppositeTurn", false) || elem?.optBoolean("oppositeTurn", false) == true) {
                    LyricAlign.RIGHT
                } else alignForAgent(singer, primaryAgent)

                val parentText = o.optString("text", o.optString("words", "")).trim()
                val sylArr: JSONArray? = o.optJSONArray("syllabus") ?: o.optJSONArray("syllables") ?: o.optJSONArray("words")
                val mainSyls = ArrayList<LyricSyllable>()
                val bgSyls = ArrayList<LyricSyllable>()
                var hadPartFlag = false
                var hadAnyWhitespace = false

                if (sylArr != null && sylArr.length() > 0) {
                    for (j in 0 until sylArr.length()) {
                        val so = sylArr.optJSONObject(j) ?: continue
                        val rawT = so.optString("text", so.optString("word", ""))
                        val isBg = so.optBoolean("isBackground", false)
                        val targetList = if (isBg) bgSyls else mainSyls
                        if (rawT.isBlank()) {
                            if (rawT.isNotEmpty()) {
                                hadAnyWhitespace = true
                                if (targetList.isNotEmpty()) {
                                    val prev = targetList.removeAt(targetList.lastIndex)
                                    targetList.add(prev.copy(spaceAfter = true))
                                }
                            }
                            continue
                        }
                        val st = so.optLong("time", so.optLong("startTimeMs", start))
                        val sd = so.optLong("duration", -1L)
                        val en = so.optLong("endTimeMs", if (st >= 0L && sd > 0L) st + sd else -1L)

                        if (rawT.first().isWhitespace()) {
                            hadAnyWhitespace = true
                            if (targetList.isNotEmpty()) {
                                val prev = targetList.removeAt(targetList.lastIndex)
                                targetList.add(prev.copy(spaceAfter = true))
                            }
                        }
                        if (rawT.last().isWhitespace()) hadAnyWhitespace = true

                        val hasP = so.has("isPart") || so.has("part")
                        if (hasP) hadPartFlag = true
                        val spAfter = when {
                            so.has("isPart") -> !so.optBoolean("isPart", false)
                            so.has("part") -> !so.optBoolean("part", false)
                            else -> rawT.last().isWhitespace()
                        }
                        val cleanT = rawT.trim()
                        if (cleanT.isEmpty()) continue
                        targetList.add(LyricSyllable(cleanT, st, en, spAfter))
                    }
                }

                // If API returned trimmed words without spaces or part flags, restore word spacing
                if (mainSyls.size >= 2 && !hadPartFlag && !hadAnyWhitespace && (parentText.isEmpty() || parentText.contains(' '))) {
                    for (k in mainSyls.indices) mainSyls[k] = mainSyls[k].copy(spaceAfter = true)
                }
                if (bgSyls.size >= 2 && !hadPartFlag && !hadAnyWhitespace) {
                    for (k in bgSyls.indices) bgSyls[k] = bgSyls[k].copy(spaceAfter = true)
                }

                if (mainSyls.isNotEmpty()) {
                    anySyl = true
                    if (mainSyls.dropLast(1).any { !it.spaceAfter }) hasSubWord = true
                    val last = mainSyls.removeAt(mainSyls.lastIndex)
                    mainSyls.add(last.copy(spaceAfter = true))
                }

                val bgs = ArrayList<LyricLine>()
                if (bgSyls.isNotEmpty()) {
                    val cleanBgSyls = stripOuterParens(bgSyls)
                    val bgText = joinSyllables(cleanBgSyls).trim().removePrefix("(").removeSuffix(")").trim()
                    if (bgText.isNotEmpty()) {
                        bgs.add(
                            LyricLine(
                                startMs = cleanBgSyls.first().startMs,
                                endMs = cleanBgSyls.last().endMs.takeIf { it > 0L } ?: endRaw,
                                text = bgText,
                                syllables = cleanBgSyls,
                                alignment = align
                            )
                        )
                    }
                }

                val lineText = if (mainSyls.isNotEmpty()) joinSyllables(mainSyls) else parentText
                if (lineText.isEmpty() && bgs.isEmpty()) continue

                if (lineText.isEmpty() && bgs.isNotEmpty() && out.isNotEmpty()) {
                    val prev = out.removeAt(out.lastIndex)
                    out.add(prev.copy(bgVocals = prev.bgVocals + bgs))
                } else {
                    val fixedStart = start.takeIf { it >= 0L } ?: mainSyls.firstOrNull()?.startMs ?: bgs.firstOrNull()?.startMs ?: -1L
                    val fixedEnd = endRaw.takeIf { it > fixedStart } ?: mainSyls.lastOrNull()?.endMs ?: -1L
                    out.add(LyricLine(fixedStart, fixedEnd, lineText, mainSyls, bgs, align, false))
                }
            }

            if (out.isEmpty()) return TrackLyrics()
            val typeStr = root.optString("type", "").lowercase()
            val isStaticType = typeStr == "static" || typeStr == "unsynced" || typeStr == "plain" || typeStr == "none"
            val sync = when {
                isStaticType -> LyricSyncType.UNSYNCED
                anySyl && (hasSubWord || typeStr == "syllable") -> LyricSyncType.SYLLABLE
                anySyl -> LyricSyncType.WORD
                TrackLyrics.hasValidSyncTimings(out) -> LyricSyncType.LINE
                else -> LyricSyncType.UNSYNCED
            }
            finalizeLyrics(out, sync, src, credits)
        }.getOrDefault(TrackLyrics())
    }

    private fun parsePaxsenixContent(root: JSONObject, arr: JSONArray, source: String): TrackLyrics {
        val out = ArrayList<LyricLine>(arr.length())
        var anySyl = false
        var hasSubWord = false

        fun parseSylArray(sa: JSONArray, fallbackStart: Long): MutableList<LyricSyllable> {
            val res = ArrayList<LyricSyllable>(sa.length())
            for (j in 0 until sa.length()) {
                val so = sa.optJSONObject(j) ?: continue
                val rawT = so.optString("text", "")
                if (rawT.isBlank()) {
                    if (rawT.isNotEmpty() && res.isNotEmpty()) {
                        val prev = res.removeAt(res.lastIndex)
                        res.add(prev.copy(spaceAfter = true))
                    }
                    continue
                }
                val st = so.optLong("timestamp", so.optLong("time", fallbackStart))
                val en = so.optLong("endtime", so.optLong("endTime", -1L))
                val isPart = so.optBoolean("part", so.optBoolean("isPart", false))
                val spAfter = if (so.has("part") || so.has("isPart")) !isPart else (rawT.last().isWhitespace() || j == sa.length() - 1)
                if (rawT.first().isWhitespace() && res.isNotEmpty()) {
                    val prev = res.removeAt(res.lastIndex)
                    res.add(prev.copy(spaceAfter = true))
                }
                val clean = rawT.trim()
                if (clean.isNotEmpty()) res.add(LyricSyllable(clean, st, en, spAfter))
            }
            if (res.isNotEmpty()) {
                val last = res.removeAt(res.lastIndex)
                res.add(last.copy(spaceAfter = true))
            }
            return res
        }

        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val start = o.optLong("timestamp", o.optLong("time", -1L))
            val end = o.optLong("endtime", o.optLong("endTime", -1L))
            val align = if (o.optBoolean("oppositeTurn", false)) LyricAlign.RIGHT else LyricAlign.LEFT
            val isBgLine = o.optBoolean("background", false)

            val rawTextField = o.opt("text")
            val mainSyls = if (rawTextField is JSONArray) parseSylArray(rawTextField, start) else mutableListOf()
            if (mainSyls.isNotEmpty()) {
                anySyl = true
                if (mainSyls.dropLast(1).any { !it.spaceAfter }) hasSubWord = true
            }
            val lineText = if (mainSyls.isNotEmpty()) joinSyllables(mainSyls)
            else (rawTextField as? String)?.trim().orEmpty()

            val bgs = ArrayList<LyricLine>()
            val bgField = o.opt("backgroundText")
            if (bgField is JSONArray && bgField.length() > 0) {
                val bgSyls = stripOuterParens(parseSylArray(bgField, start))
                val bgTxt = joinSyllables(bgSyls).trim().removePrefix("(").removeSuffix(")").trim()
                if (bgTxt.isNotEmpty()) {
                    bgs.add(
                        LyricLine(
                            startMs = bgSyls.firstOrNull()?.startMs ?: start,
                            endMs = bgSyls.lastOrNull()?.endMs?.takeIf { it > 0L } ?: end,
                            text = bgTxt,
                            syllables = bgSyls,
                            alignment = align
                        )
                    )
                }
            } else if (bgField is String && bgField.isNotBlank()) {
                val bgTxt = bgField.trim().removePrefix("(").removeSuffix(")").trim()
                if (bgTxt.isNotEmpty()) bgs.add(LyricLine(start, end, bgTxt, emptyList(), emptyList(), align, false))
            }

            if (lineText.isEmpty() && bgs.isEmpty()) continue
            if (isBgLine && out.isNotEmpty()) {
                val cleanBgSyls = stripOuterParens(mainSyls)
                val bgTxt = lineText.removePrefix("(").removeSuffix(")").trim()
                if (bgTxt.isNotEmpty()) {
                    val prev = out.removeAt(out.lastIndex)
                    out.add(prev.copy(bgVocals = prev.bgVocals + LyricLine(start, end, bgTxt, cleanBgSyls, emptyList(), align, false)))
                }
            } else {
                out.add(LyricLine(start, end, lineText, mainSyls, bgs, align, false))
            }
        }

        if (out.isEmpty()) return TrackLyrics()
        val typeStr = root.optString("type", "").lowercase()
        val sync = when {
            anySyl && (hasSubWord || typeStr == "syllable") -> LyricSyncType.SYLLABLE
            anySyl -> LyricSyncType.WORD
            out.count { it.startMs >= 0L } >= 2 -> LyricSyncType.LINE
            else -> LyricSyncType.UNSYNCED
        }
        return finalizeLyrics(out, sync, source, "")
    }

    fun parseLrc(raw: String, source: String = "Local .lrc"): TrackLyrics {
        val synced = ArrayList<LyricLine>()
        val plain = ArrayList<LyricLine>()
        val primaryAgent = arrayOf<String?>(null)
        var anyWordSync = false
        var hasSubWord = false

        raw.replace("\r\n", "\n").replace('\r', '\n').split('\n').forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach

            bgTagRx.find(trimmed)?.let { bgM ->
                val inner = bgM.groupValues[1].trim()
                if (inner.isNotEmpty() && synced.isNotEmpty()) {
                    val bgParsed = parseSingleLrcContent(inner, synced.last().startMs)
                    if (bgParsed.text.isNotEmpty()) {
                        val prev = synced.removeAt(synced.lastIndex)
                        val bgLine = LyricLine(
                            startMs = bgParsed.syllables.firstOrNull()?.startMs ?: prev.startMs,
                            endMs = bgParsed.syllables.lastOrNull()?.endMs ?: prev.endMs,
                            text = bgParsed.text,
                            syllables = bgParsed.syllables,
                            alignment = prev.alignment
                        )
                        synced.add(prev.copy(bgVocals = prev.bgVocals + bgLine))
                    }
                }
                return@forEach
            }

            val matches = lineTsRx.findAll(trimmed).toList()
            if (matches.isNotEmpty()) {
                var content = trimmed.substring(matches.last().range.last + 1).trim()
                var align = LyricAlign.LEFT
                speakerRx.find(content)?.let { spM ->
                    align = alignForAgent(spM.groupValues[1], primaryAgent)
                    content = content.substring(spM.range.last + 1).trim()
                }
                if (content.isNotEmpty()) {
                    matches.forEach { m ->
                        val startMs = tsMatchToMs(m)
                        val parsed = parseSingleLrcContent(content, startMs)
                        if (parsed.syllables.isNotEmpty()) {
                            anyWordSync = true
                            if (parsed.syllables.dropLast(1).any { !it.spaceAfter }) hasSubWord = true
                        }
                        if (parsed.text.isNotEmpty()) {
                            synced.add(LyricLine(startMs, -1L, parsed.text, parsed.syllables, emptyList(), align, false))
                        }
                    }
                }
            } else if (!(trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.contains(":"))) {
                plain.add(LyricLine(-1L, -1L, trimmed))
            }
        }

        return if (synced.size >= 2) {
            val sync = when {
                anyWordSync && hasSubWord -> LyricSyncType.SYLLABLE
                anyWordSync -> LyricSyncType.WORD
                else -> LyricSyncType.LINE
            }
            finalizeLyrics(synced.sortedBy { it.startMs }, sync, source, "")
        } else if (plain.isNotEmpty()) {
            TrackLyrics(plain, LyricSyncType.UNSYNCED, source, "")
        } else TrackLyrics()
    }

    private data class ParsedContent(val text: String, val syllables: List<LyricSyllable>)

    private fun parseSingleLrcContent(content: String, lineStartMs: Long): ParsedContent {
        val wMatches = wordTsRx.findAll(content).toList()
        if (wMatches.isEmpty()) return ParsedContent(content.trim(), emptyList())

        val syls = ArrayList<LyricSyllable>()
        val prefix = content.substring(0, wMatches.first().range.first)
        if (prefix.isNotBlank()) {
            syls.add(LyricSyllable(prefix.trim(), lineStartMs, tsMatchToMs(wMatches.first()), prefix.last().isWhitespace()))
        }
        for (i in wMatches.indices) {
            val curM = wMatches[i]
            val st = tsMatchToMs(curM)
            val nextStart = if (i + 1 < wMatches.size) wMatches[i + 1].range.first else content.length
            val seg = content.substring(curM.range.last + 1, nextStart)
            if (seg.isBlank()) {
                if (seg.isNotEmpty() && syls.isNotEmpty()) {
                    val prev = syls.removeAt(syls.lastIndex)
                    syls.add(prev.copy(spaceAfter = true))
                }
                continue
            }
            if (seg.first().isWhitespace() && syls.isNotEmpty()) {
                val prev = syls.removeAt(syls.lastIndex)
                syls.add(prev.copy(spaceAfter = true))
            }
            val en = if (i + 1 < wMatches.size) tsMatchToMs(wMatches[i + 1]) else -1L
            val spAfter = seg.last().isWhitespace() || i == wMatches.lastIndex
            syls.add(LyricSyllable(seg.trim(), st, en, spAfter))
        }
        return ParsedContent(joinSyllables(syls), syls)
    }

    private fun joinSyllables(list: List<LyricSyllable>): String = buildString {
        list.forEachIndexed { idx, s ->
            append(s.text)
            if (s.spaceAfter && idx < list.lastIndex) append(' ')
        }
    }.trim()

    private fun stripOuterParens(list: List<LyricSyllable>): List<LyricSyllable> {
        if (list.isEmpty()) return list
        val m = list.toMutableList()
        m[0] = m[0].copy(text = m[0].text.removePrefix("("))
        val lastIdx = m.lastIndex
        m[lastIdx] = m[lastIdx].copy(text = m[lastIdx].text.removeSuffix(")"))
        return m.filter { it.text.isNotEmpty() }
    }

    private fun extractSpicyDataObject(root: JSONObject): JSONObject? {
        val bodyField = root.opt("Body") ?: root.opt("body")
        val bodyObj = when (bodyField) {
            is JSONObject -> bodyField
            is String -> runCatching { JSONObject(bodyField) }.getOrNull()
            else -> null
        }
        if (bodyObj != null && (bodyObj.has("Content") || bodyObj.has("content"))) return bodyObj

        root.optJSONArray("queries")?.let { qArr ->
            for (i in 0 until qArr.length()) {
                val qo = qArr.optJSONObject(i) ?: continue
                val res = qo.optJSONObject("result") ?: qo
                val rd = res.opt("responseData") ?: res.opt("data")
                val obj = when (rd) {
                    is JSONObject -> rd
                    is String -> runCatching { JSONObject(rd) }.getOrNull()
                    else -> null
                }
                if (obj != null && (obj.has("Content") || obj.has("content"))) return obj
            }
        }
        val directRd = root.opt("responseData") ?: root.opt("data")
        val directObj = when (directRd) {
            is JSONObject -> directRd
            is String -> runCatching { JSONObject(directRd) }.getOrNull()
            else -> null
        }
        if (directObj != null && (directObj.has("Content") || directObj.has("content"))) return directObj
        if (root.has("Content") && root.has("Type")) return root
        return null
    }

    fun parseSpicyLyricsJson(raw: String, source: String = "Spicy Lyrics"): TrackLyrics {
        return runCatching {
            val trimmed = raw.trim()
            val rootObj = when {
                trimmed.startsWith("[") -> JSONArray(trimmed).optJSONObject(0) ?: return TrackLyrics()
                trimmed.startsWith("{") -> JSONObject(trimmed)
                else -> return TrackLyrics()
            }
            val dataObj = extractSpicyDataObject(rootObj) ?: return TrackLyrics()
            val contentArr = dataObj.optJSONArray("Content") ?: dataObj.optJSONArray("content") ?: return TrackLyrics()
            if (contentArr.length() == 0) return TrackLyrics()

            val typeStr = dataObj.optString("Type", dataObj.optString("type", "")).lowercase()
            if (typeStr == "static" || typeStr == "unsynced") {
                val plain = ArrayList<LyricLine>()
                for (i in 0 until contentArr.length()) {
                    val o = contentArr.optJSONObject(i) ?: continue
                    val t = o.optString("Text", o.optString("text", "")).trim()
                    if (t.isNotEmpty()) plain.add(LyricLine(-1L, -1L, t))
                }
                return if (plain.isNotEmpty()) TrackLyrics(plain, LyricSyncType.UNSYNCED, source, "") else TrackLyrics()
            }

            var maxRawTime = 0.0
            var hasFraction = false
            fun inspectTime(v: Double) {
                if (v.isFinite() && v > 0.0) {
                    if (v > maxRawTime) maxRawTime = v
                    if (kotlin.math.abs(v - kotlin.math.floor(v)) > 1e-4) hasFraction = true
                }
            }
            for (i in 0 until contentArr.length()) {
                val o = contentArr.optJSONObject(i) ?: continue
                inspectTime(o.optDouble("StartTime", -1.0))
                inspectTime(o.optDouble("EndTime", -1.0))
                val lead = o.optJSONObject("Lead")
                if (lead != null) {
                    inspectTime(lead.optDouble("StartTime", -1.0))
                    inspectTime(lead.optDouble("EndTime", -1.0))
                    val sy = lead.optJSONArray("Syllables")
                    if (sy != null) {
                        for (j in 0 until minOf(sy.length(), 8)) {
                            val so = sy.optJSONObject(j) ?: continue
                            inspectTime(so.optDouble("StartTime", -1.0))
                            inspectTime(so.optDouble("EndTime", -1.0))
                        }
                    }
                }
            }
            val scaleMs = if (hasFraction || maxRawTime < 7200.0) 1000.0 else 1.0
            fun toMs(o: JSONObject, k1: String, k2: String): Long {
                val v = o.optDouble(k1, o.optDouble(k2, Double.NaN))
                return if (v.isFinite() && v >= 0.0) (v * scaleMs).toLong() else -1L
            }

            fun parseSpicySyls(arr: JSONArray, fallbackStart: Long): MutableList<LyricSyllable> {
                val res = ArrayList<LyricSyllable>(arr.length())
                for (j in 0 until arr.length()) {
                    val so = arr.optJSONObject(j) ?: continue
                    val rawT = so.optString("Text", so.optString("text", ""))
                    if (rawT.isBlank()) {
                        if (rawT.isNotEmpty() && res.isNotEmpty()) {
                            val prev = res.removeAt(res.lastIndex)
                            res.add(prev.copy(spaceAfter = true))
                        }
                        continue
                    }
                    val st = toMs(so, "StartTime", "startTime").takeIf { it >= 0L } ?: fallbackStart
                    val en = toMs(so, "EndTime", "endTime")
                    val isPart = so.optBoolean("IsPartOfWord", so.optBoolean("isPartOfWord", false))
                    val spAfter = if (so.has("IsPartOfWord") || so.has("isPartOfWord")) !isPart else (rawT.last().isWhitespace() || j == arr.length() - 1)
                    if (rawT.first().isWhitespace() && res.isNotEmpty()) {
                        val prev = res.removeAt(res.lastIndex)
                        res.add(prev.copy(spaceAfter = true))
                    }
                    val clean = rawT.trim()
                    if (clean.isNotEmpty()) res.add(LyricSyllable(clean, st, en, spAfter))
                }
                if (res.isNotEmpty()) {
                    val last = res.removeAt(res.lastIndex)
                    res.add(last.copy(spaceAfter = true))
                }
                return res
            }

            val out = ArrayList<LyricLine>(contentArr.length())
            var anySyl = false
            var hasSubWord = false

            for (i in 0 until contentArr.length()) {
                val o = contentArr.optJSONObject(i) ?: continue
                val itemType = o.optString("Type", o.optString("type", "")).lowercase()
                if (itemType == "instrumental" || itemType == "interlude") continue

                val align = if (o.optBoolean("OppositeAligned", o.optBoolean("oppositeAligned", false))) LyricAlign.RIGHT else LyricAlign.LEFT
                val leadObj = o.optJSONObject("Lead") ?: o
                val start = toMs(leadObj, "StartTime", "startTime").takeIf { it >= 0L } ?: toMs(o, "StartTime", "startTime")
                val end = toMs(leadObj, "EndTime", "endTime").takeIf { it >= 0L } ?: toMs(o, "EndTime", "endTime")

                val sylArr = leadObj.optJSONArray("Syllables") ?: leadObj.optJSONArray("syllables")
                val mainSyls = if (sylArr != null && sylArr.length() > 0) parseSpicySyls(sylArr, start) else mutableListOf()
                if (mainSyls.isNotEmpty()) {
                    anySyl = true
                    if (mainSyls.dropLast(1).any { !it.spaceAfter }) hasSubWord = true
                }
                val lineText = if (mainSyls.isNotEmpty()) joinSyllables(mainSyls)
                else leadObj.optString("Text", leadObj.optString("text", "")).trim()

                val bgs = ArrayList<LyricLine>()
                val bgArr = o.optJSONArray("Background") ?: o.optJSONArray("background")
                if (bgArr != null) {
                    for (bi in 0 until bgArr.length()) {
                        val bo = bgArr.optJSONObject(bi) ?: continue
                        val bStart = toMs(bo, "StartTime", "startTime").takeIf { it >= 0L } ?: start
                        val bEnd = toMs(bo, "EndTime", "endTime").takeIf { it >= 0L } ?: end
                        val bSylArr = bo.optJSONArray("Syllables") ?: bo.optJSONArray("syllables")
                        val bSyls = if (bSylArr != null && bSylArr.length() > 0) stripOuterParens(parseSpicySyls(bSylArr, bStart)) else emptyList()
                        val bText = (if (bSyls.isNotEmpty()) joinSyllables(bSyls) else bo.optString("Text", bo.optString("text", "")))
                            .trim().removePrefix("(").removeSuffix(")").trim()
                        if (bText.isNotEmpty()) {
                            bgs.add(
                                LyricLine(
                                    startMs = bSyls.firstOrNull()?.startMs ?: bStart,
                                    endMs = bSyls.lastOrNull()?.endMs?.takeIf { it > 0L } ?: bEnd,
                                    text = bText,
                                    syllables = bSyls,
                                    alignment = align
                                )
                            )
                        }
                    }
                }

                if (lineText.isEmpty() && bgs.isEmpty()) continue
                val fixedStart = start.takeIf { it >= 0L } ?: mainSyls.firstOrNull()?.startMs ?: bgs.firstOrNull()?.startMs ?: -1L
                val fixedEnd = end.takeIf { it > fixedStart } ?: mainSyls.lastOrNull()?.endMs ?: -1L
                out.add(LyricLine(fixedStart, fixedEnd, lineText, mainSyls, bgs, align, false))
            }

            if (out.isEmpty()) return TrackLyrics()
            val rawSrc = dataObj.optString("source", "").lowercase()
            val resolvedSrc = when (rawSrc) {
                "spicy_lyrics" -> "Spicy Lyrics · Community"
                "apple_music" -> "Spicy · Apple Music"
                "spotify" -> "Spicy · Spotify"
                else -> source
            }
            val creditParts = ArrayList<String>(2)
            dataObj.optJSONObject("UploadAttribution")?.let { attr ->
                val maker = attr.optJSONObject("Maker")?.optString("username")?.trim().orEmpty()
                val uploader = attr.optJSONObject("Uploader")?.optString("username")?.trim().orEmpty()
                val who = buildList {
                    if (maker.isNotEmpty()) add("Made by @$maker")
                    if (uploader.isNotEmpty() && !uploader.equals(maker, true)) add("Uploaded by @$uploader")
                }.joinToString(" · ")
                if (who.isNotEmpty()) creditParts.add("Community · $who")
            }
            dataObj.optJSONArray("SongWriters")?.let { sw ->
                val w = List(sw.length()) { sw.optString(it).trim() }.filter { it.isNotEmpty() }.joinToString(", ")
                if (w.isNotEmpty()) creditParts.add("Written by $w")
            }
            val sync = when {
                anySyl && (hasSubWord || typeStr == "syllable") -> LyricSyncType.SYLLABLE
                anySyl -> LyricSyncType.WORD
                TrackLyrics.hasValidSyncTimings(out) -> LyricSyncType.LINE
                else -> LyricSyncType.UNSYNCED
            }
            finalizeLyrics(out, sync, resolvedSrc, creditParts.joinToString("\n"))
        }.getOrDefault(TrackLyrics())
    }

    fun finalizeLyrics(
        rawLines: List<LyricLine>,
        syncType: LyricSyncType,
        source: String,
        credits: String
    ): TrackLyrics {
        if (rawLines.isEmpty()) return TrackLyrics()
        if (syncType == LyricSyncType.UNSYNCED || !TrackLyrics.hasValidSyncTimings(rawLines)) {
            val plain = rawLines.filter { !it.isInterlude && it.text.isNotBlank() }
                .map { it.copy(startMs = -1L, endMs = -1L, syllables = emptyList(), isInterlude = false) }
            return TrackLyrics(plain, LyricSyncType.UNSYNCED, source, credits)
        }

        val sorted = rawLines.sortedBy { it.startMs }
        val normalized = ArrayList<LyricLine>(sorted.size)
        for (i in sorted.indices) {
            val cur = sorted[i]
            val nextStart = sorted.getOrNull(i + 1)?.startMs ?: -1L
            val sylLastEnd = cur.syllables.lastOrNull()?.endMs ?: -1L
            val baseEnd = when {
                cur.endMs > cur.startMs -> cur.endMs
                sylLastEnd > cur.startMs -> sylLastEnd
                nextStart > cur.startMs -> minOf(nextStart, cur.startMs + 6500L)
                else -> cur.startMs + 4200L
            }
            val fixedEnd = maxOf(baseEnd, sylLastEnd)
            val fixedSyls = fixSyllableBounds(cur.syllables, cur.startMs, fixedEnd)
            val fixedBgs = cur.bgVocals.map { bg ->
                val bgS = bg.startMs.takeIf { it >= 0L } ?: cur.startMs
                val bgSylEnd = bg.syllables.lastOrNull()?.endMs ?: -1L
                val bgE = maxOf(bg.endMs.takeIf { it > bgS } ?: fixedEnd, bgSylEnd)
                bg.copy(startMs = bgS, endMs = bgE, syllables = fixSyllableBounds(bg.syllables, bgS, bgE))
            }
            normalized.add(cur.copy(endMs = fixedEnd, syllables = fixedSyls, bgVocals = fixedBgs))
        }

        val withInterludes = ArrayList<LyricLine>(normalized.size + 8)
        val first = normalized.first()
        if (first.startMs >= 4500L) {
            withInterludes.add(
                LyricLine(
                    startMs = 0L,
                    endMs = (first.startMs - 180L).coerceAtLeast(1000L),
                    text = "...",
                    alignment = first.alignment,
                    isInterlude = true
                )
            )
        }
        for (i in normalized.indices) {
            val cur = normalized[i]
            withInterludes.add(cur)
            val next = normalized.getOrNull(i + 1)
            if (next != null) {
                val gapStart = maxOf(cur.endMs, cur.bgVocals.maxOfOrNull { it.endMs } ?: cur.endMs)
                val gap = next.startMs - gapStart
                if (gap >= 5000L) {
                    withInterludes.add(
                        LyricLine(
                            startMs = gapStart + 250L,
                            endMs = (next.startMs - 180L).coerceAtLeast(gapStart + 1000L),
                            text = "...",
                            alignment = next.alignment,
                            isInterlude = true
                        )
                    )
                }
            }
        }
        return TrackLyrics(withInterludes, syncType, source, credits)
    }

    private fun fixSyllableBounds(list: List<LyricSyllable>, lineStart: Long, lineEnd: Long): List<LyricSyllable> {
        if (list.isEmpty()) return emptyList()
        return List(list.size) { idx ->
            val s = list[idx]
            val st = if (s.startMs >= 0L) s.startMs else lineStart
            val nextSt = list.getOrNull(idx + 1)?.startMs?.takeIf { it > st } ?: lineEnd
            val en = if (s.endMs > st) s.endMs else maxOf(st + 120L, nextSt)
            s.copy(startMs = st, endMs = en)
        }
    }
}
