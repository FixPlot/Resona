package com.aidj.app

import android.content.Context
import android.util.LruCache
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Locale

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
    val lyricsHash: String = "",
    val providerLabel: String = ""
)

@Immutable
data class CachedTranslationInfo(
    val fileName: String,
    val trackId: Long,
    val title: String,
    val artist: String,
    val targetLang: String,
    val providerLabel: String,
    val lineCount: Int,
    val sizeBytes: Long,
    val savedAtMs: Long
)

object LyricsTranslator {
    private const val HTTPS = "https" + "://"
    private const val HTTP = "http" + "://"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val THINK_RX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val httpClient by lazy { AppHttp.withTimeouts(15, 55, 15) }

    private val memCache = LruCache<String, TrackLyricsTranslation>(24)
    fun trimMemory(aggressive: Boolean) { memCache.trimToSize(if (aggressive) 0 else 6) }

    private fun trDir(ctx: Context): File = File(ctx.filesDir, "lyrics_tr").apply { mkdirs() }
    private fun trFile(ctx: Context, trackId: Long, lang: String): File = File(trDir(ctx), trackId.toString() + "_" + lang + "_v1.json")

    fun resolveTargetLang(lyrics: TrackLyrics, pref: LyricsTranslateLang): String =
        resolveTargetLang(lyrics, when (pref) {
            LyricsTranslateLang.RU -> "ru"
            LyricsTranslateLang.EN -> "en"
            LyricsTranslateLang.AUTO -> "auto"
        })

    fun resolveTargetLang(lyrics: TrackLyrics, prefCode: String): String {
        val code = prefCode.trim().lowercase(Locale.ROOT)
        if (code.isNotEmpty() && code != "auto") return code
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
        return if (letters > 0 && cyr.toFloat() / letters > 0.35f) "en" else "ru"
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
        val key = trackId.toString() + "_" + lang
        if (memCache.get(key) != null) return true
        val f = trFile(ctx.applicationContext, trackId, lang)
        return f.exists() && f.length() > 16L
    }

    fun getMemCached(trackId: Long, lang: String, expectedHash: String? = null): TrackLyricsTranslation? {
        val c = memCache.get(trackId.toString() + "_" + lang)
        return if (c != null && (expectedHash == null || c.lyricsHash == expectedHash)) c else null
    }

    fun getCached(ctx: Context, trackId: Long, lang: String, expectedHash: String? = null): TrackLyricsTranslation? {
        val key = trackId.toString() + "_" + lang
        val c = memCache.get(key) ?: readFromDisk(ctx.applicationContext, trackId, lang)?.also { memCache.put(key, it) }
        if (c != null && expectedHash != null && c.lyricsHash != expectedHash) return null
        return c
    }

    fun invalidate(ctx: Context, trackId: Long, lang: String) {
        memCache.remove(trackId.toString() + "_" + lang)
        runCatching { trFile(ctx.applicationContext, trackId, lang).delete() }
    }

    fun cacheStats(ctx: Context): Pair<Int, Long> {
        val files = trDir(ctx.applicationContext).listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return 0 to 0L
        return files.size to files.sumOf { it.length() }
    }

    fun listCachedEntries(ctx: Context): List<CachedTranslationInfo> {
        val dir = trDir(ctx.applicationContext)
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return emptyList()
        return files.mapNotNull { f ->
            runCatching {
                val root = JSONObject(f.readText(Charsets.UTF_8))
                val nameParts = f.nameWithoutExtension.split('_')
                val parsedTid = root.optLong("trackId", nameParts.firstOrNull()?.toLongOrNull() ?: 0L)
                val lang = root.optString("lang", nameParts.getOrNull(1) ?: "ru")
                val itemsLen = root.optJSONArray("items")?.length() ?: 0
                CachedTranslationInfo(
                    fileName = f.name,
                    trackId = parsedTid,
                    title = root.optString("title", ""),
                    artist = root.optString("artist", ""),
                    targetLang = lang,
                    providerLabel = root.optString("provider", "AI"),
                    lineCount = itemsLen,
                    sizeBytes = f.length(),
                    savedAtMs = root.optLong("savedAt", f.lastModified())
                )
            }.getOrNull()
        }.sortedByDescending { it.savedAtMs }
    }

    fun deleteCachedFile(ctx: Context, fileName: String) {
        val f = File(trDir(ctx.applicationContext), fileName)
        runCatching {
            val parts = f.nameWithoutExtension.split('_')
            if (parts.size >= 2) memCache.remove(parts[0] + "_" + parts[1])
            f.delete()
        }
    }

    fun clearAllCache(ctx: Context): Int {
        memCache.evictAll()
        var removed = 0
        trDir(ctx.applicationContext).listFiles()?.forEach { f ->
            if (f.isFile && f.delete()) removed++
        }
        return removed
    }

    suspend fun translate(
        ctx: Context,
        track: Track,
        lyrics: TrackLyrics,
        targetLang: String,
        forceRefresh: Boolean = false
    ): Result<TrackLyricsTranslation> = withContext(Dispatchers.IO) {
        val app = ctx.applicationContext
        val key = track.id.toString() + "_" + targetLang
        val lHash = contentHash(lyrics)
        if (!forceRefresh) {
            getCached(app, track.id, targetLang, lHash)?.let { return@withContext Result.success(it) }
        } else {
            invalidate(app, track.id, targetLang)
        }

        val cfg = LyricsTranslateStore.config.value
        val slot = LyricsTranslateStore.resolveSlot(cfg.provider)
        val enUi = AppStrings.current().isEn
        if (!slot.isReady) {
            return@withContext Result.failure(
                IllegalStateException(
                    if (enUi) ("Add " + slot.provider.title + " API key in Settings → Lyrics → Providers")
                    else ("Добавь API-ключ " + slot.provider.title + " в Настройки → Тексты → Провайдеры")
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

        val parallel = cfg.parallelRequests.coerceIn(1, 6)
        val chunks = buildChunks(indexedLines, slot.provider, parallel)
        val merged = LinkedHashMap<Int, TranslatedLine>(indexedLines.size)

        suspend fun translateChunkRetry(ch: List<Pair<Int, String>>): Map<Int, TranslatedLine> {
            var lastErr: Exception? = null
            for (attempt in 0 until 3) {
                currentCoroutineContext().ensureActive()
                try {
                    return translateChunk(cfg, slot, track, ch, targetLang)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastErr = e
                    val m = e.message.orEmpty().lowercase(Locale.ROOT)
                    val transient = "429" in m || "502" in m || "503" in m || "504" in m || "timeout" in m || "timed out" in m || "rate" in m
                    if (!transient || attempt == 2) throw e
                    delay(900L * (attempt + 1))
                }
            }
            throw (lastErr ?: IllegalStateException("Translation failed"))
        }

        try {
            if (parallel <= 1 || chunks.size <= 1) {
                for (ch in chunks) {
                    currentCoroutineContext().ensureActive()
                    merged.putAll(translateChunkRetry(ch))
                }
            } else {
                val gate = Semaphore(parallel)
                val parts = coroutineScope {
                    chunks.map { ch ->
                        async {
                            gate.withPermit { translateChunkRetry(ch) }
                        }
                    }.awaitAll()
                }
                parts.forEach { merged.putAll(it) }
            }
            if (merged.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(if (enUi) "Empty translation response" else "Пустой ответ от переводчика")
                )
            }
            val result = TrackLyricsTranslation(targetLang, merged, lHash, slot.provider.shortLabel)
            saveToDisk(app, track, targetLang, result)
            memCache.put(key, result)
            Result.success(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildChunks(
        lines: List<Pair<Int, String>>,
        provider: LyricsTranslateProvider,
        parallel: Int
    ): List<List<Pair<Int, String>>> {
        if (lines.isEmpty()) return emptyList()
        if (provider == LyricsTranslateProvider.GOOGLE_TRANSLATE) {
            val out = ArrayList<List<Pair<Int, String>>>()
            var cur = ArrayList<Pair<Int, String>>()
            var chars = 0
            val maxChars = if (parallel <= 1) 3200 else 1400
            for (item in lines) {
                if (cur.isNotEmpty() && (chars + item.second.length > maxChars || cur.size >= 28)) {
                    out.add(cur)
                    cur = ArrayList()
                    chars = 0
                }
                cur.add(item)
                chars += item.second.length + 2
            }
            if (cur.isNotEmpty()) out.add(cur)
            return out
        }
        if (parallel <= 1) {
            val maxPer = if (provider.isAi) 55 else 45
            return lines.chunked(maxPer)
        }
        val targetChunks = minOf(parallel, ((lines.size + 9) / 10).coerceAtLeast(1))
        val chunkSize = ((lines.size + targetChunks - 1) / targetChunks).coerceIn(10, 26)
        return lines.chunked(chunkSize)
    }

    private suspend fun translateChunk(
        cfg: LyricsTranslateConfig,
        slot: ResolvedProviderSlot,
        track: Track,
        chunk: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, TranslatedLine> = when (slot.provider) {
        LyricsTranslateProvider.GOOGLE_TRANSLATE -> translateGoogleChunk(chunk, targetLang)
        LyricsTranslateProvider.LIBRE_TRANSLATE -> translateLibreChunk(slot, chunk, targetLang)
        LyricsTranslateProvider.DEEPL -> translateDeepLChunk(slot, chunk, targetLang)
        else -> translateAiChunk(cfg, slot, track, chunk, targetLang)
    }

    private suspend fun translateGoogleChunk(
        chunk: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, TranslatedLine> {
        val host = "translate." + "googleapis.com"
        val joined = chunk.joinToString("\n") { it.second.replace("\n", " ") }

        fun callSingle(text: String): String {
            val url = HTTPS + host + "/translate_a/single?client=gtx&sl=auto&tl=" +
                URLEncoder.encode(targetLang, "UTF-8") + "&dt=t&q=" + URLEncoder.encode(text, "UTF-8")
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                .get().build()
            return httpClient.newCall(req).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IllegalStateException("Google Translate HTTP " + r.code)
                val root = JSONArray(body)
                val segs = root.optJSONArray(0) ?: return@use ""
                buildString {
                    for (i in 0 until segs.length()) {
                        val s = segs.optJSONArray(i)?.optString(0).orEmpty()
                        append(s)
                    }
                }
            }
        }

        val translatedBlock = callSingle(joined)
        val splitLines = translatedBlock.replace("\r\n", "\n").split('\n')
        val out = LinkedHashMap<Int, TranslatedLine>(chunk.size)
        if (splitLines.size == chunk.size) {
            chunk.forEachIndexed { i, (idx, _) ->
                val t = splitLines[i].trim()
                if (t.isNotEmpty()) out[idx] = TranslatedLine(t, emptyList())
            }
            return out
        }
        // Fallback if Google merged/split newlines: translate in small safe sub-batches
        for (sub in chunk.chunked(4)) {
            val subJoined = sub.joinToString("\n") { it.second }
            val subOut = runCatching { callSingle(subJoined) }.getOrNull().orEmpty().replace("\r\n", "\n").split('\n')
            if (subOut.size == sub.size) {
                sub.forEachIndexed { i, (idx, _) ->
                    val t = subOut[i].trim()
                    if (t.isNotEmpty()) out[idx] = TranslatedLine(t, emptyList())
                }
            } else {
                for ((idx, orig) in sub) {
                    val one = runCatching { callSingle(orig).trim() }.getOrNull().orEmpty()
                    if (one.isNotEmpty()) out[idx] = TranslatedLine(one, emptyList())
                }
            }
        }
        return out
    }

    private fun cleanBaseUrl(raw: String, provider: LyricsTranslateProvider): String {
        var u = raw.trim().ifEmpty { provider.defaultBaseUrl() }
        if (!u.startsWith(HTTPS, true) && !u.startsWith(HTTP, true)) u = HTTPS + u
        u = u.trimEnd('/')
        for (suf in listOf("/chat/completions", "/completions", "/messages", "/models", "/translate")) {
            if (u.endsWith(suf, ignoreCase = true)) u = u.dropLast(suf.length).trimEnd('/')
        }
        return u
    }

    private suspend fun translateLibreChunk(
        slot: ResolvedProviderSlot,
        chunk: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, TranslatedLine> {
        val base = cleanBaseUrl(slot.baseUrl, LyricsTranslateProvider.LIBRE_TRANSLATE)
        val endpoint = base + "/translate"
        val arr = JSONArray().apply { chunk.forEach { put(it.second) } }
        val payload = JSONObject()
            .put("q", arr)
            .put("source", "auto")
            .put("target", targetLang)
            .put("format", "text")
        if (slot.apiKey.isNotBlank()) payload.put("api_key", slot.apiKey.trim())

        val req = Request.Builder()
            .url(endpoint)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        val out = LinkedHashMap<Int, TranslatedLine>(chunk.size)
        httpClient.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
            if (!r.isSuccessful) {
                val msg = json?.optString("error")?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code)
                throw IllegalStateException("LibreTranslate: " + msg)
            }
            val trField = json?.opt("translatedText")
            when (trField) {
                is JSONArray -> {
                    for (i in 0 until minOf(trField.length(), chunk.size)) {
                        val t = trField.optString(i).trim()
                        if (t.isNotEmpty()) out[chunk[i].first] = TranslatedLine(t, emptyList())
                    }
                }
                is String -> {
                    val parts = trField.replace("\r\n", "\n").split('\n')
                    for (i in 0 until minOf(parts.size, chunk.size)) {
                        val t = parts[i].trim()
                        if (t.isNotEmpty()) out[chunk[i].first] = TranslatedLine(t, emptyList())
                    }
                }
            }
        }
        return out
    }

    private suspend fun translateDeepLChunk(
        slot: ResolvedProviderSlot,
        chunk: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, TranslatedLine> {
        val key = slot.apiKey.trim()
        val defaultHost = if (key.endsWith(":fx", ignoreCase = true)) {
            HTTPS + "api-free." + "deepl.com/v2"
        } else {
            HTTPS + "api." + "deepl.com/v2"
        }
        val customBase = slot.baseUrl.trim().takeIf {
            it.isNotEmpty() && !it.equals(LyricsTranslateProvider.DEEPL.defaultBaseUrl(), true)
        }
        val base = cleanBaseUrl(customBase ?: defaultHost, LyricsTranslateProvider.DEEPL)
        val endpoint = if (base.endsWith("/v2", true)) (base + "/translate") else (base + "/v2/translate")
        val dlLang = TranslateLangCatalog.byCode(targetLang).deeplCode

        val payload = JSONObject()
            .put("text", JSONArray().apply { chunk.forEach { put(it.second) } })
            .put("target_lang", dlLang)

        val req = Request.Builder()
            .url(endpoint)
            .header("Authorization", "DeepL-Auth-Key " + key)
            .post(payload.toString().toRequestBody(JSON_MEDIA))
            .build()
        val out = LinkedHashMap<Int, TranslatedLine>(chunk.size)
        httpClient.newCall(req).execute().use { r ->
            val body = r.body?.string().orEmpty()
            val json = runCatching { JSONObject(body) }.getOrNull()
            if (!r.isSuccessful) {
                val msg = json?.optString("message")?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code)
                throw IllegalStateException("DeepL: " + msg)
            }
            val arr = json?.optJSONArray("translations") ?: return@use
            for (i in 0 until minOf(arr.length(), chunk.size)) {
                val t = arr.optJSONObject(i)?.optString("text").orEmpty().trim()
                if (t.isNotEmpty()) out[chunk[i].first] = TranslatedLine(t, emptyList())
            }
        }
        return out
    }

    private suspend fun translateAiChunk(
        cfg: LyricsTranslateConfig,
        slot: ResolvedProviderSlot,
        track: Track,
        chunk: List<Pair<Int, String>>,
        targetLang: String
    ): Map<Int, TranslatedLine> {
        val targetName = TranslateLangCatalog.byCode(targetLang).englishName
        val wantWords = cfg.wordBreakdown
        val styleNote = when (cfg.style) {
            TranslateStyle.NATURAL -> "Translate naturally and idiomatically, preserving tone, slang, and meaning."
            TranslateStyle.POETIC -> "Translate poetically and lyrically, keeping flow, rhythm, and emotional weight."
            TranslateStyle.LITERAL -> "Translate closely and accurately to the literal wording so the listener can follow the original language."
        }
        val genderNote = when (cfg.voiceGender) {
            TranslateGender.AUTO ->
                "Grammatical gender is CRITICAL for gendered target languages (like Russian, Ukrainian, French, Spanish): " +
                    "infer the gender of the singer(s) AND the addressee ('you') from the artist name(s), known persona/VTuber/character lore, and duet context. " +
                    "Do NOT default to masculine forms when the singer or character is female. " +
                    "In a duet between two female singers/characters (e.g., Neuro-sama & Evil Neuro), use feminine grammatical forms for both the speaker and the person being addressed unless lyrics clearly indicate otherwise."
            TranslateGender.FEMALE ->
                "Grammatical gender rule: ALWAYS use feminine grammatical forms for the singer/narrator ('I') in gendered target languages (and feminine for the addressee if it is a female duet/context)."
            TranslateGender.MALE ->
                "Grammatical gender rule: use masculine grammatical forms for the singer/narrator ('I') in gendered target languages."
        }
        val sysText = buildString {
            appendLine("You are an expert song lyrics translator.")
            appendLine("Translate each numbered song lyric line into " + targetName + ".")
            appendLine(styleNote)
            appendLine(genderNote)
            if (cfg.customPrompt.isNotBlank()) {
                appendLine("Extra user instruction: " + cfg.customPrompt.trim())
            }
            if (wantWords) {
                appendLine("For EVERY line, also provide a compact phrase-by-phrase alignment array `w` mapping short original chunks (1-3 words) in order to their contextual " + targetName + " meaning.")
                appendLine("Return ONLY valid raw JSON (no markdown fences) matching this exact schema:")
                appendLine("""{"items":[{"i":0,"t":"Full translation of line 0","w":[["orig chunk 1","meaning 1"],["orig chunk 2","meaning 2"]]}]}""")
                appendLine("Rules: keep exact index `i` from input; max 5 pairs in `w` per line; if a line is pure vocalization (e.g. 'Oh-oh'), keep `t` minimal and `w` empty [].")
            } else {
                appendLine("Return ONLY valid raw JSON (no markdown fences) matching this exact schema:")
                appendLine("""{"items":[{"i":0,"t":"Full translation of line 0"}]}""")
                appendLine("Rules: keep exact index `i` from input; preserve every line.")
            }
        }

        val userText = buildString {
            appendLine("Song: " + track.artist + " — " + track.title)
            appendLine("Lines:")
            chunk.forEach { (idx, txt) -> appendLine(idx.toString() + ": " + txt) }
        }

        val libProvider = when (slot.provider) {
            LyricsTranslateProvider.GEMINI -> LibraryAiProvider.GEMINI
            LyricsTranslateProvider.CLAUDE -> LibraryAiProvider.CLAUDE
            LyricsTranslateProvider.OPENAI -> LibraryAiProvider.OPENAI
            else -> LibraryAiProvider.OPENAI_COMPAT
        }
        val aiCfg = LibraryAiConfig(
            provider = libProvider,
            apiKey = slot.apiKey,
            baseUrl = slot.baseUrl,
            model = slot.model
        )

        var lastErr = AppStrings.current().errGeminiGeneric
        for (attempt in 0 until 3) {
            val res = LibraryAiClient.complete(
                systemPrompt = sysText,
                userPrompt = userText,
                expectJson = true,
                temperature = slot.temperature.toDouble(),
                maxTokens = 8192,
                overrideConfig = aiCfg,
                timeoutSec = 95
            )
            if (res.isSuccess) return parseChunkJson(res.text.orEmpty())
            lastErr = slot.provider.shortLabel + " (" + res.code + "): " + (res.error ?: "error")
            if (res.code == 429 || res.code == 503 || res.code == 502 || res.code == 500) {
                delay(2200L * (attempt + 1))
            } else {
                break
            }
        }
        throw IllegalStateException(lastErr)
    }

    suspend fun fetchModels(provider: LyricsTranslateProvider, slot: ResolvedProviderSlot): Result<List<FetchedModelItem>> =
        withContext(Dispatchers.IO) {
            if (!provider.isAi) return@withContext Result.success(emptyList())
            val en = AppStrings.current().isEn
            if (slot.apiKey.isBlank()) {
                return@withContext Result.failure(
                    IllegalStateException(if (en) "Enter API key first" else "Сначала введи API-ключ")
                )
            }
            runCatching {
                val list = when (provider) {
                    LyricsTranslateProvider.GEMINI -> fetchGeminiModels(slot)
                    LyricsTranslateProvider.CLAUDE -> fetchClaudeModels(slot)
                    else -> fetchOpenAiModels(provider, slot)
                }
                if (list.isEmpty()) error("No models returned")
                LyricsTranslateStore.cacheFetchedModels(provider, slot.baseUrl, list)
                list
            }
        }

    private fun fetchGeminiModels(slot: ResolvedProviderSlot): List<FetchedModelItem> {
        val base = cleanBaseUrl(slot.baseUrl, LyricsTranslateProvider.GEMINI)
        val req = Request.Builder()
            .url(base + "/v1beta/models?pageSize=100")
            .header("x-goog-api-key", slot.apiKey.trim())
            .get().build()
        val body = httpClient.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(t).optJSONObject("error")?.optString("message") }.getOrNull()?.take(120)
                error(msg?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code))
            }
            t
        }
        val arr = JSONObject(body).optJSONArray("models") ?: return emptyList()
        val out = ArrayList<FetchedModelItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val methods = o.optJSONArray("supportedGenerationMethods")
            var canGen = methods == null
            if (methods != null) {
                for (j in 0 until methods.length()) if (methods.optString(j) == "generateContent") canGen = true
            }
            if (!canGen) continue
            val id = o.optString("name").removePrefix("models/").trim()
            val low = id.lowercase(Locale.ROOT)
            if (id.isEmpty() || "embedding" in low || "imagen" in low || "veo" in low || "tts" in low || "aqa" in low || "robotics" in low) continue
            val dn = o.optString("displayName", "").trim()
            out.add(FetchedModelItem(id, dn))
        }
        return out.distinctBy { it.id }.sortedByDescending { it.id }
    }

    private fun fetchClaudeModels(slot: ResolvedProviderSlot): List<FetchedModelItem> {
        val base = cleanBaseUrl(slot.baseUrl, LyricsTranslateProvider.CLAUDE)
        val req = Request.Builder()
            .url(base + "/models?limit=100")
            .header("x-api-key", slot.apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .get().build()
        val body = httpClient.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(t).optJSONObject("error")?.optString("message") }.getOrNull()?.take(120)
                error(msg?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code))
            }
            t
        }
        val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<FetchedModelItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val dn = o.optString("display_name", "").trim()
            if (id.isNotEmpty()) out.add(FetchedModelItem(id, dn))
        }
        return out.distinctBy { it.id }.sortedByDescending { it.id }
    }

    private fun fetchOpenAiModels(provider: LyricsTranslateProvider, slot: ResolvedProviderSlot): List<FetchedModelItem> {
        val base = cleanBaseUrl(slot.baseUrl, provider)
        fun tryGet(url: String): Pair<Int, String> {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + slot.apiKey.trim())
                .header("X-Title", "Resona")
                .get().build()
            return httpClient.newCall(req).execute().use { r -> r.code to r.body?.string().orEmpty() }
        }
        var resPair = tryGet(base + "/models")
        if (resPair.first == 404) {
            val alt = if (base.endsWith("/v1", true)) (base.dropLast(3) + "/models") else (base + "/v1/models")
            resPair = tryGet(alt)
        }
        val code = resPair.first
        val body = resPair.second
        if (code !in 200..299) {
            val msg = runCatching { JSONObject(body).optJSONObject("error")?.optString("message") }.getOrNull()?.take(120)
            error(msg?.takeIf { it.isNotBlank() } ?: ("HTTP " + code))
        }
        val trimmed = body.trim()
        val arr = when {
            trimmed.startsWith("[") -> JSONArray(trimmed)
            trimmed.startsWith("{") -> {
                val root = JSONObject(trimmed)
                root.optJSONArray("data") ?: root.optJSONArray("models")
            }
            else -> null
        } ?: return emptyList()
        val out = ArrayList<FetchedModelItem>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            val id = when (item) {
                is JSONObject -> item.optString("id", item.optString("name", "")).trim()
                is String -> item.trim()
                else -> ""
            }
            val dn = if (item is JSONObject) item.optString("name", "").trim() else ""
            val low = id.lowercase(Locale.ROOT)
            if (id.isEmpty() || "embedding" in low || "whisper" in low || "dall-e" in low || "tts-" in low || "moderation" in low) continue
            out.add(FetchedModelItem(id, if (dn != id) dn else ""))
        }
        return out.distinctBy { it.id }.sortedBy { it.id }
    }

    suspend fun testProvider(cfg: LyricsTranslateConfig): Result<String> = withContext(Dispatchers.IO) {
        val slot = LyricsTranslateStore.resolveSlot(cfg.provider)
        if (!slot.isReady) {
            return@withContext Result.failure(IllegalStateException("API key is empty"))
        }
        val lang = if (cfg.targetLang == "auto") "ru" else cfg.targetLang
        val dummyTrack = Track(
            id = -1L, uri = android.net.Uri.EMPTY, title = "Test", artist = "Resona",
            durationMs = 0L, fileName = ""
        )
        val sample = listOf(0 to "Feel the rhythm tonight")
        val t0 = System.currentTimeMillis()
        runCatching {
            val res = translateChunk(cfg.copy(wordBreakdown = false), slot, dummyTrack, sample, lang)
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            val got = res[0]?.translation?.trim().orEmpty()
            if (got.isEmpty()) error("Empty response")
            "«" + got + "» (" + dt + " ms)"
        }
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
        val cleaned = THINK_RX.replace(raw, "").trim()
            .removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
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

    private fun saveToDisk(ctx: Context, track: Track, lang: String, data: TrackLyricsTranslation) {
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
            val root = JSONObject()
                .put("trackId", track.id)
                .put("title", track.title)
                .put("artist", track.artist)
                .put("provider", data.providerLabel)
                .put("savedAt", System.currentTimeMillis())
                .put("lang", data.targetLang)
                .put("hash", data.lyricsHash)
                .put("items", arr)
            val f = trFile(ctx, track.id, lang)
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
            if (map.isEmpty()) null
            else TrackLyricsTranslation(
                targetLang = root.optString("lang", lang),
                lines = map,
                lyricsHash = root.optString("hash", ""),
                providerLabel = root.optString("provider", "AI")
            )
        }.getOrNull()
    }
}
