package com.aidj.app

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

@Immutable
data class WordGloss(
    val orig: String,
    val tr: String
)

@Immutable
data class TranslatedLine(
    val translation: String,
    val words: List<WordGloss> = emptyList()
)

@Immutable
data class TrackLyricsTranslation(
    val targetLang: String,
    val lines: Map<Int, TranslatedLine> = emptyMap(),
    val lyricsHash: String = ""
)

object LyricsTranslator {
    private val memCache = LruCache<String, TrackLyricsTranslation>(24)
    fun trimMemory(aggressive: Boolean) { memCache.trimToSize(if (aggressive) 0 else 6) }

    private fun trDir(ctx: Context): File = File(ctx.filesDir, "lyrics_tr").apply { mkdirs() }
    private fun trFile(ctx: Context, trackId: Long, lang: String): File = File(trDir(ctx), "${trackId}_${lang}_v1.json")

    fun resolveTargetLang(lyrics: TrackLyrics, pref: LyricsTranslateLang): String = when (pref) {
        LyricsTranslateLang.RU -> "ru"
        LyricsTranslateLang.EN -> "en"
        LyricsTranslateLang.AUTO -> {
            var cyr = 0; var letters = 0
            for (ln in lyrics.lines) {
                if (ln.isInterlude) continue
                for (ch in ln.text) {
                    if (ch.isLetter()) {
                        letters++
                        if (ch in '\u0400'..'\u04FF') cyr++
                    }
                }
                if (letters >= 180) break
            }
            if (letters > 0 && cyr.toFloat() / letters > 0.35f) "en" else "ru"
        }
    }

    fun contentHash(lyrics: TrackLyrics): String {
        var h = -3750763034362895579L
        for (i in lyrics.lines.indices) {
            val ln = lyrics.lines[i]; if (ln.isInterlude || ln.text.isBlank()) continue
            h = (h xor i.toLong()) * 1099511628211L
            for (c in ln.text) h = (h xor c.code.toLong()) * 1099511628211L
        }
        return java.lang.Long.toHexString(h)
    }

    fun hasDiskCache(ctx: Context, trackId: Long, lang: String, expectedHash: String? = null): Boolean {
        if (expectedHash != null) return getCached(ctx, trackId, lang, expectedHash) != null
        val key = "${trackId}_$lang"
        if (memCache.get(key) != null) return true
        val f = trFile(ctx.applicationContext, trackId, lang)
        return f.exists() && f.length() > 16L
    }

    fun getCached(ctx: Context, trackId: Long, lang: String, expectedHash: String? = null): TrackLyricsTranslation? {
        val key = "${trackId}_$lang"
        val c = memCache.get(key) ?: readFromDisk(ctx.applicationContext, trackId, lang)?.also { memCache.put(key, it) }
        if (c != null && expectedHash != null && c.lyricsHash != expectedHash) return null
        return c
    }

    fun invalidate(ctx: Context, trackId: Long, lang: String) {
        memCache.remove("${trackId}_$lang")
        runCatching { trFile(ctx.applicationContext, trackId, lang).delete() }
    }

    suspend fun translate(
        ctx: Context,
        track: Track,
        lyrics: TrackLyrics,
        targetLang: String,
        forceRefresh: Boolean = false
    ): Result<TrackLyricsTranslation> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val key = "${track.id}_$targetLang"
        val lHash = contentHash(lyrics)
        if (!forceRefresh) {
            getCached(app, track.id, targetLang, lHash)?.let { return@withContext Result.success(it) }
        } else {
            invalidate(app, track.id, targetLang)
        }

        val effAi = LibraryAiClient.effectiveConfig()
        val enUi = AppStrings.current().isEn
        if (effAi == null) {
            return@withContext Result.failure(
                IllegalStateException(
                    if (enUi) "Add an API key in Library & Analysis (or AI DJ)"
                    else "Добавь API-ключ в Библиотека и анализ (или AI DJ)"
                )
            )
        }

        val indexedLines = lyrics.lines.mapIndexedNotNull { idx, ln ->
            if (!ln.isInterlude && ln.text.isNotBlank()) idx to ln.text.trim() else null
        }
        if (indexedLines.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException(if (enUi) "No lines to translate" else "Нет строк для перевода")
            )
        }

        val targetName = if (targetLang == "en") "English" else "Russian"
        val merged = LinkedHashMap<Int, TranslatedLine>(indexedLines.size)

        try {
            val chunks = indexedLines.chunked(22)
            for (pair in chunks.chunked(2)) {
                val parts = coroutineScope {
                    pair.map { ch -> async { translateChunk(effAi, track, ch, targetName) } }.awaitAll()
                }
                parts.forEach { merged.putAll(it) }
            }
            if (merged.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(if (enUi) "Empty translation response" else "Пустой ответ от переводчика")
                )
            }
            val result = TrackLyricsTranslation(targetLang, merged, lHash)
            saveToDisk(app, track.id, targetLang, result)
            memCache.put(key, result)
            Result.success(result)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun translateChunk(
        cfg: LibraryAiConfig,
        track: Track,
        chunk: List<Pair<Int, String>>,
        targetName: String
    ): Map<Int, TranslatedLine> {
        val sysText = buildString {
            appendLine("You are an expert song lyrics translator.")
            appendLine("Translate each numbered song lyric line naturally and idiomatically into $targetName, preserving tone and meaning.")
            appendLine("For EVERY line, also provide a compact word/phrase-by-phrase alignment array `w` mapping short original chunks (1-3 words) in order to their contextual $targetName meaning.")
            appendLine("Return ONLY valid raw JSON (no markdown fences) matching this exact schema:")
            appendLine("""{"items":[{"i":0,"t":"Full natural translation of line 0","w":[["orig chunk 1","meaning 1"],["orig chunk 2","meaning 2"]]}]}""")
            appendLine("Rules: keep exact index `i` from input; max 5 pairs in `w` per line; if a line is pure vocalization (e.g. 'Oh-oh', 'Dun, da-da'), keep `t` minimal and `w` empty [].")
        }

        val userText = buildString {
            appendLine("Song: ${track.artist} —${track.title}")
            appendLine("Lines:")
            chunk.forEach { (idx, txt) -> appendLine("$idx:$txt") }
        }

        var lastErr = AppStrings.current().errGeminiGeneric
        for (attempt in 0 until 3) {
            val res = LibraryAiClient.complete(
                systemPrompt = sysText,
                userPrompt = userText,
                expectJson = true,
                temperature = 0.22,
                maxTokens = 8192,
                overrideConfig = cfg
            )
            if (res.isSuccess) return parseChunkJson(res.text.orEmpty())
            lastErr = "Translate (${res.code}):${res.error ?: "error"}"
            if (res.code == 429 || res.code == 503 || res.code == 502 || res.code == 500) {
                delay(2200L * (attempt + 1))
            } else {
                break
            }
        }
        throw IllegalStateException(lastErr)
    }

    private fun extractLineObj(o: JSONObject, out: MutableMap<Int, TranslatedLine>) {
        val idx = o.optInt("i", -1)
        val tr = o.optString("t", "").trim()
        if (idx < 0 || tr.isEmpty()) return
        val wArr = o.optJSONArray("w")
        val words = ArrayList<WordGloss>()
        if (wArr != null) {
            for (j in 0 until wArr.length()) {
                val pair = wArr.optJSONArray(j)
                if (pair != null && pair.length() >= 2) {
                    val a = pair.optString(0).trim()
                    val b = pair.optString(1).trim()
                    if (a.isNotEmpty() && b.isNotEmpty()) words.add(WordGloss(a, b))
                } else {
                    val wo = wArr.optJSONObject(j)
                    if (wo != null) {
                        val a = wo.optString("o", wo.optString("orig", "")).trim()
                        val b = wo.optString("t", wo.optString("tr", "")).trim()
                        if (a.isNotEmpty() && b.isNotEmpty()) words.add(WordGloss(a, b))
                    }
                }
            }
        }
        out[idx] = TranslatedLine(tr, words)
    }

    private fun parseChunkJson(raw: String): Map<Int, TranslatedLine> {
        val cleaned = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        val sIdx = cleaned.indexOf('{')
        val eIdx = cleaned.lastIndexOf('}')
        val out = LinkedHashMap<Int, TranslatedLine>()

        if (sIdx >= 0 && eIdx > sIdx) {
            val root = runCatching { JSONObject(cleaned.substring(sIdx, eIdx + 1)) }.getOrNull()
            val arr = root?.optJSONArray("items")
            if (arr != null) {
                for (k in 0 until arr.length()) {
                    arr.optJSONObject(k)?.let { extractLineObj(it, out) }
                }
                if (out.isNotEmpty()) return out
            }
        }

        val itemsPos = cleaned.indexOf("\"items\"")
        val arrStart = if (itemsPos >= 0) cleaned.indexOf('[', itemsPos) else cleaned.indexOf('[')
        if (arrStart < 0) return out
        var inStr = false; var esc = false; var depth = 0; var objStart = -1
        for (p in (arrStart + 1) until cleaned.length) {
            val ch = cleaned[p]
            if (inStr) {
                if (esc) esc = false
                else if (ch == '\\') esc = true
                else if (ch == '"') inStr = false
                continue
            }
            when (ch) {
                '"' -> inStr = true
                '{' -> { if (depth == 0) objStart = p; depth++ }
                '}' -> {
                    depth--
                    if (depth == 0 && objStart >= 0) {
                        runCatching { JSONObject(cleaned.substring(objStart, p + 1)) }.getOrNull()
                            ?.let { extractLineObj(it, out) }
                        objStart = -1
                    }
                }
            }
        }
        return out
    }

    private fun saveToDisk(ctx: Context, trackId: Long, lang: String, data: TrackLyricsTranslation) {
        runCatching {
            val arr = JSONArray()
            data.lines.forEach { (idx, tl) ->
                val o = JSONObject().put("i", idx).put("t", tl.translation)
                if (tl.words.isNotEmpty()) {
                    o.put("w", JSONArray().apply {
                        tl.words.forEach { wg -> put(JSONArray().put(wg.orig).put(wg.tr)) }
                    })
                }
                arr.put(o)
            }
            val root = JSONObject().put("lang", data.targetLang).put("hash", data.lyricsHash).put("items", arr)
            val f = trFile(ctx, trackId, lang)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(root.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
        }
    }

    private fun readFromDisk(ctx: Context, trackId: Long, lang: String): TrackLyricsTranslation? {
        val f = trFile(ctx, trackId, lang)
        if (!f.exists() || f.length() < 16L) return null
        return runCatching {
            val raw = f.readText(Charsets.UTF_8)
            val root = JSONObject(raw)
            val map = parseChunkJson(raw)
            if (map.isEmpty()) null else TrackLyricsTranslation(root.optString("lang", lang), map, root.optString("hash", ""))
        }.getOrNull()
    }
}
