package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LibraryAiProvider(
    val shortLabel: String,
    val defaultModel: String,
    val presetModels: List<String>,
    val keyHint: String
) {
    GEMINI(
        shortLabel = "Gemini",
        defaultModel = "gemini-2.5-flash",
        presetModels = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-pro",
            "gemini-2.5-flash-lite",
            "gemini-2.0-flash"
        ),
        keyHint = "AIza..."
    ),
    OPENAI(
        shortLabel = "GPT",
        defaultModel = "gpt-4.1-mini",
        presetModels = listOf(
            "gpt-4.1-mini",
            "gpt-4.1",
            "gpt-4o-mini",
            "gpt-4o",
            "gpt-5-mini"
        ),
        keyHint = "sk-..."
    ),
    CLAUDE(
        shortLabel = "Claude",
        defaultModel = "claude-sonnet-4-20250514",
        presetModels = listOf(
            "claude-sonnet-4-20250514",
            "claude-3-5-haiku-latest",
            "claude-3-7-sonnet-latest",
            "claude-opus-4-20250514"
        ),
        keyHint = "sk-ant-..."
    ),
    OPENAI_COMPAT(
        shortLabel = "Multi",
        defaultModel = "openai/gpt-4.1-mini",
        presetModels = listOf(
            "openai/gpt-4.1-mini",
            "anthropic/claude-sonnet-4",
            "google/gemini-2.5-flash",
            "deepseek/deepseek-chat-v3-0324",
            "gpt-4o-mini",
            "claude-sonnet-4-20250514"
        ),
        keyHint = "sk-or-... / API key"
    );

    fun defaultBaseUrl(): String {
        val h = "https" + "://"
        return when (this) {
            GEMINI -> h + "generativelanguage." + "googleapis.com"
            OPENAI -> h + "api." + "openai.com/v1"
            CLAUDE -> h + "api." + "anthropic.com/v1"
            OPENAI_COMPAT -> h + "openrouter." + "ai/api/v1"
        }
    }
}

data class CompatProxyPreset(val label: String, val baseUrl: String, val sampleModel: String)

object LibraryAiPresets {
    private const val H = "https" + "://"
    val compatProxies: List<CompatProxyPreset> = listOf(
        CompatProxyPreset("OpenRouter", H + "openrouter." + "ai/api/v1", "openai/gpt-4.1-mini"),
        CompatProxyPreset("ProxyAPI", H + "api." + "proxyapi.ru/openai/v1", "gpt-4.1-mini"),
        CompatProxyPreset("VseGPT", H + "api." + "vsegpt.ru/v1", "openai/gpt-4o-mini"),
        CompatProxyPreset("DeepSeek", H + "api." + "deepseek.com/v1", "deepseek-chat"),
        CompatProxyPreset("Groq", H + "api." + "groq.com/openai/v1", "llama-3.3-70b-versatile")
    )
}

@Immutable
data class LibraryAiConfig(
    val provider: LibraryAiProvider = LibraryAiProvider.GEMINI,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = ""
) {
    val hasOwnKey: Boolean get() = apiKey.trim().isNotEmpty()
    val effectiveModel: String get() = model.trim().ifEmpty { provider.defaultModel }
    val effectiveBaseUrl: String
        get() = baseUrl.trim().trimEnd('/').ifEmpty { provider.defaultBaseUrl() }
}

data class LibraryAiResponse(
    val code: Int,
    val text: String?,
    val error: String? = null
) {
    val isSuccess: Boolean get() = !text.isNullOrBlank() && code in 200..299
}

object LibraryAiStore {
    private val _config = MutableStateFlow(LibraryAiConfig())
    val config = _config.asStateFlow()

    private val _fetchedModels = MutableStateFlow<List<String>>(emptyList())
    val fetchedModels = _fetchedModels.asStateFlow()

    private var prefs: SharedPreferences? = null
    private val modelCache = ConcurrentHashMap<String, List<String>>()

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_library_ai", Context.MODE_PRIVATE)
        prefs = p
        val prov = runCatching {
            LibraryAiProvider.valueOf(p.getString("provider", LibraryAiProvider.GEMINI.name)!!)
        }.getOrDefault(LibraryAiProvider.GEMINI)
        val k = prov.name
        _config.value = LibraryAiConfig(
            provider = prov,
            apiKey = p.getString("prov_${k}_key", null) ?: (p.getString("apiKey", "") ?: ""),
            baseUrl = p.getString("prov_${k}_url", null) ?: (p.getString("baseUrl", "") ?: ""),
            model = p.getString("prov_${k}_model", null) ?: (p.getString("model", "") ?: "")
        )
        loadCachedModelsFor(_config.value)
    }

    fun update(block: (LibraryAiConfig) -> LibraryAiConfig) {
        val prev = _config.value
        val next = block(prev)
        if (next == prev) return
        _config.value = next
        val k = next.provider.name
        prefs?.edit()
            ?.putString("provider", k)
            ?.putString("apiKey", next.apiKey.trim())
            ?.putString("baseUrl", next.baseUrl.trim())
            ?.putString("model", next.model.trim())
            ?.putString("prov_${k}_key", next.apiKey.trim())
            ?.putString("prov_${k}_url", next.baseUrl.trim())
            ?.putString("prov_${k}_model", next.model.trim())
            ?.apply()
        if (prev.provider != next.provider || prev.effectiveBaseUrl != next.effectiveBaseUrl) {
            loadCachedModelsFor(next)
        }
    }

    fun switchProvider(target: LibraryAiProvider) {
        update { cur ->
            if (cur.provider == target) return@update cur
            val ok = cur.provider.name
            prefs?.edit()
                ?.putString("prov_${ok}_key", cur.apiKey.trim())
                ?.putString("prov_${ok}_url", cur.baseUrl.trim())
                ?.putString("prov_${ok}_model", cur.model.trim())
                ?.apply()
            val nk = target.name
            val nextKey = prefs?.getString("prov_${nk}_key", "") ?: ""
            val nextUrl = prefs?.getString("prov_${nk}_url", "") ?: ""
            val nextModel = prefs?.getString("prov_${nk}_model", "")?.takeIf { it.isNotBlank() } ?: target.defaultModel
            cur.copy(provider = target, apiKey = nextKey, baseUrl = nextUrl, model = nextModel)
        }
    }

    fun cacheFetchedModels(cfg: LibraryAiConfig, models: List<String>) {
        val k = cacheKey(cfg)
        modelCache[k] = models
        if (cacheKey(_config.value) == k) _fetchedModels.value = models
        prefs?.edit()?.putString("models_" + k, JSONArray(models).toString())?.apply()
    }

    private fun cacheKey(cfg: LibraryAiConfig): String =
        cfg.provider.name + ":" + cfg.effectiveBaseUrl.lowercase(Locale.ROOT)

    private fun loadCachedModelsFor(cfg: LibraryAiConfig) {
        val k = cacheKey(cfg)
        modelCache[k]?.let { _fetchedModels.value = it; return }
        val raw = prefs?.getString("models_" + k, null)
        val loaded = if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                List(arr.length()) { arr.optString(it).trim() }.filter { it.isNotEmpty() }
            }.getOrDefault(emptyList())
        } else emptyList()
        modelCache[k] = loaded
        _fetchedModels.value = loaded
    }
}

object LibraryAiClient {
    private const val HTTPS = "https" + "://"
    private const val HTTP = "http" + "://"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val THINK_RX = Regex("""<think>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
    private val client by lazy { AppHttp.withTimeouts(15, 65, 15) }
    private val fastClient by lazy { AppHttp.withTimeouts(12, 35, 12) }
    private val slowClient by lazy { AppHttp.withTimeouts(15, 95, 15) }
    private val streamOnlyEndpoints = ConcurrentHashMap.newKeySet<String>()

    private fun httpFor(timeoutSec: Int) = when {
        timeoutSec <= 40 -> fastClient
        timeoutSec >= 80 -> slowClient
        else -> client
    }

    fun effectiveConfig(): LibraryAiConfig? {
        val lib = LibraryAiStore.config.value
        if (lib.hasOwnKey) return lib
        val dj = AiDjStore.config.value
        if (dj.effectiveDjKey.isNotBlank()) {
            return LibraryAiConfig(
                provider = LibraryAiProvider.GEMINI,
                apiKey = dj.effectiveDjKey,
                baseUrl = dj.effectiveBaseUrl,
                model = dj.effectiveTextModelId
            )
        }
        return null
    }

    fun hasActiveConfig(): Boolean = effectiveConfig() != null

    fun activeBadge(en: Boolean): String {
        val lib = LibraryAiStore.config.value
        if (lib.hasOwnKey) return lib.provider.shortLabel + " · " + lib.effectiveModel
        val dj = AiDjStore.config.value
        if (dj.effectiveDjKey.isNotBlank()) {
            return if (en) ("AI DJ key · " + dj.effectiveTextModelId) else ("Ключ AI DJ · " + dj.effectiveTextModelId)
        }
        return if (en) "Not configured" else "Не настроено"
    }

    private fun cleanBaseUrl(raw: String, provider: LibraryAiProvider): String {
        var u = raw.trim().ifEmpty { provider.defaultBaseUrl() }
        if (!u.startsWith(HTTPS, true) && !u.startsWith(HTTP, true)) u = HTTPS + u
        u = u.trimEnd('/')
        for (suf in listOf("/chat/completions", "/completions", "/messages", "/models")) {
            if (u.endsWith(suf, ignoreCase = true)) {
                u = u.dropLast(suf.length).trimEnd('/')
            }
        }
        return u
    }

    private fun stripThink(raw: String): String =
        THINK_RX.replace(raw, "").trim()

    private fun parseOpenAiSse(body: String): String {
        val sb = StringBuilder()
        body.lineSequence().forEach { line ->
            val t = line.trim()
            if (!t.startsWith("data:")) return@forEach
            val payload = t.removePrefix("data:").trim()
            if (payload.isEmpty() || payload == "[DONE]") return@forEach
            runCatching {
                val obj = JSONObject(payload)
                val ch0 = obj.optJSONArray("choices")?.optJSONObject(0) ?: return@runCatching
                val delta = ch0.optJSONObject("delta") ?: ch0.optJSONObject("message") ?: return@runCatching
                val txt = if (delta.isNull("content")) "" else delta.optString("content", "")
                if (txt.isNotEmpty()) sb.append(txt)
            }
        }
        return sb.toString()
    }

    fun complete(
        systemPrompt: String,
        userPrompt: String,
        expectJson: Boolean = true,
        temperature: Double = 0.15,
        maxTokens: Int = 4096,
        overrideConfig: LibraryAiConfig? = null,
        timeoutSec: Int = 65
    ): LibraryAiResponse {
        val cfg = overrideConfig ?: effectiveConfig()
            ?: return LibraryAiResponse(-1, null, "No API key configured")
        if (cfg.apiKey.isBlank()) return LibraryAiResponse(-1, null, "API key is empty")
        val http = httpFor(timeoutSec)
        return when (cfg.provider) {
            LibraryAiProvider.GEMINI -> callGemini(http, cfg, systemPrompt, userPrompt, expectJson, temperature, maxTokens)
            LibraryAiProvider.CLAUDE -> callClaude(http, cfg, systemPrompt, userPrompt, temperature, maxTokens)
            LibraryAiProvider.OPENAI, LibraryAiProvider.OPENAI_COMPAT ->
                callOpenAiCompat(http, cfg, systemPrompt, userPrompt, expectJson, temperature, maxTokens)
        }
    }

    private fun callGemini(
        http: okhttp3.OkHttpClient,
        cfg: LibraryAiConfig,
        sys: String,
        user: String,
        expectJson: Boolean,
        temp: Double,
        maxTokens: Int
    ): LibraryAiResponse {
        val base = cleanBaseUrl(cfg.baseUrl, LibraryAiProvider.GEMINI)
        val model = cfg.effectiveModel.removePrefix("models/")
        val url = base + "/v1beta/models/" + model + ":generateContent"

        fun makeBody(withJsonMime: Boolean): JSONObject {
            val gen = JSONObject()
                .put("temperature", temp)
                .put("maxOutputTokens", maxTokens)
            if (withJsonMime) gen.put("responseMimeType", "application/json")
            val root = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", user)))))
                .put("generationConfig", gen)
            if (sys.isNotBlank()) {
                root.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sys))))
            }
            return root
        }

        fun exec(withJsonMime: Boolean): LibraryAiResponse = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", cfg.apiKey.trim())
                .post(makeBody(withJsonMime).toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(req).execute().use { r ->
                val txt = r.body?.string().orEmpty()
                val json = runCatching { JSONObject(txt) }.getOrNull()
                if (!r.isSuccessful) {
                    val msg = json?.optJSONObject("error")?.optString("message")?.take(160) ?: ("HTTP " + r.code)
                    return@use LibraryAiResponse(r.code, null, msg)
                }
                val out = json?.optJSONArray("candidates")?.optJSONObject(0)
                    ?.optJSONObject("content")?.optJSONArray("parts")
                    ?.let { pts ->
                        buildString {
                            for (i in 0 until pts.length()) {
                                val po = pts.optJSONObject(i) ?: continue
                                if (po.optBoolean("thought", false)) continue
                                po.optString("text").takeIf { it.isNotEmpty() }?.let { append(it) }
                            }
                        }
                    }.orEmpty().let { stripThink(it) }
                if (out.isBlank()) LibraryAiResponse(r.code, null, "Empty response")
                else LibraryAiResponse(r.code, out, null)
            }
        }.getOrElse { LibraryAiResponse(-1, null, it.message?.take(140) ?: "Network error") }

        val first = exec(expectJson)
        if (first.isSuccess || !expectJson || (first.code != 400 && first.code != 422)) return first
        return exec(false)
    }

    private fun callClaude(
        http: okhttp3.OkHttpClient,
        cfg: LibraryAiConfig,
        sys: String,
        user: String,
        temp: Double,
        maxTokens: Int
    ): LibraryAiResponse {
        val base = cleanBaseUrl(cfg.baseUrl, LibraryAiProvider.CLAUDE)
        val model = cfg.effectiveModel

        fun buildBody(withTemp: Boolean): JSONObject = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            if (withTemp) put("temperature", temp.coerceIn(0.0, 1.0))
            if (sys.isNotBlank()) put("system", sys)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", user)))
        }

        fun exec(endpoint: String, withTemp: Boolean): LibraryAiResponse = runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("x-api-key", cfg.apiKey.trim())
                .header("anthropic-version", "2023-06-01")
                .post(buildBody(withTemp).toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(req).execute().use { r ->
                val txt = r.body?.string().orEmpty()
                val json = runCatching { JSONObject(txt) }.getOrNull()
                if (!r.isSuccessful) {
                    val msg = json?.optJSONObject("error")?.optString("message")?.take(160) ?: ("HTTP " + r.code)
                    return@use LibraryAiResponse(r.code, null, msg)
                }
                val content = json?.optJSONArray("content")
                val out = buildString {
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val blk = content.optJSONObject(i) ?: continue
                            if (blk.optString("type") == "text") append(blk.optString("text"))
                        }
                    }
                }.let { stripThink(it) }
                if (out.isBlank()) LibraryAiResponse(r.code, null, "Empty response")
                else LibraryAiResponse(r.code, out, null)
            }
        }.getOrElse { LibraryAiResponse(-1, null, it.message?.take(140) ?: "Network error") }

        var ep = base + "/messages"
        var res = exec(ep, true)
        if (res.code == 404 && !base.endsWith("/v1", true)) {
            ep = base + "/v1/messages"
            res = exec(ep, true)
        }
        if (res.code == 400 || res.code == 422) {
            res = exec(ep, false)
        }
        return res
    }

    private fun callOpenAiCompat(
        http: okhttp3.OkHttpClient,
        cfg: LibraryAiConfig,
        sys: String,
        user: String,
        expectJson: Boolean,
        temp: Double,
        maxTokens: Int
    ): LibraryAiResponse {
        val base = cleanBaseUrl(cfg.baseUrl, cfg.provider)
        val model = cfg.effectiveModel
        val modelLow = model.lowercase(Locale.ROOT)
        // Claude / thinking models on OpenAI-compatible proxies often reject response_format or temperature
        val safeJsonFormat = expectJson &&
            "claude" !in modelLow &&
            "anthropic" !in modelLow &&
            "thinking" !in modelLow &&
            "reasoner" !in modelLow
        val initialUseTemp = "thinking" !in modelLow && !modelLow.startsWith("o1") && !modelLow.startsWith("o3")

        fun buildBody(
            useJsonFormat: Boolean,
            useTemp: Boolean,
            useMaxCompletion: Boolean,
            useStream: Boolean = false,
            includeMaxTokens: Boolean = true
        ): JSONObject {
            val msgs = JSONArray()
            if (sys.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", sys))
            msgs.put(JSONObject().put("role", "user").put("content", user))
            return JSONObject().apply {
                put("model", model)
                put("messages", msgs)
                put("stream", useStream)
                if (useTemp) put("temperature", temp)
                if (includeMaxTokens) {
                    if (useMaxCompletion) put("max_completion_tokens", maxTokens) else put("max_tokens", maxTokens)
                }
                if (useJsonFormat) put("response_format", JSONObject().put("type", "json_object"))
            }
        }

        fun exec(endpoint: String, body: JSONObject): LibraryAiResponse = runCatching {
            val req = Request.Builder()
                .url(endpoint)
                .header("Authorization", "Bearer " + cfg.apiKey.trim())
                .header("X-Title", "Resona")
                .header("HTTP-Referer", HTTPS + "github." + "com/FixPlot/Resona")
                .post(body.toString().toRequestBody(JSON_MEDIA))
                .build()
            http.newCall(req).execute().use { r ->
                val txt = r.body?.string().orEmpty()
                val trimmed = txt.trim()
                if (!r.isSuccessful) {
                    val json = runCatching { JSONObject(trimmed) }.getOrNull()
                    val errObj = json?.optJSONObject("error")
                    val msg = errObj?.optString("message")?.takeIf { it.isNotBlank() }?.take(160)
                        ?: json?.optString("message")?.takeIf { it.isNotBlank() }?.take(160)
                        ?: json?.optString("detail")?.takeIf { it.isNotBlank() }?.take(160)
                        ?: ("HTTP " + r.code + (if (trimmed.isNotBlank() && !trimmed.startsWith("<")) (": " + trimmed.take(90)) else ""))
                    return@use LibraryAiResponse(r.code, null, msg)
                }
                val rawContent = if (trimmed.startsWith("data:") || trimmed.contains("\ndata:")) {
                    parseOpenAiSse(trimmed)
                } else {
                    val json = runCatching { JSONObject(trimmed) }.getOrNull()
                    val msgObj = json?.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
                    when (val c = msgObj?.opt("content")) {
                        is String -> c
                        is JSONArray -> buildString {
                            for (i in 0 until c.length()) {
                                val part = c.optJSONObject(i) ?: continue
                                if (part.optString("type", "text") == "text") append(part.optString("text"))
                            }
                        }
                        else -> {
                            // Anthropic-style passthrough fallback
                            val ca = json?.optJSONArray("content")
                            if (ca != null) buildString {
                                for (i in 0 until ca.length()) {
                                    val blk = ca.optJSONObject(i) ?: continue
                                    if (blk.optString("type") == "text") append(blk.optString("text"))
                                }
                            } else ""
                        }
                    }
                }
                val out = stripThink(rawContent)
                if (out.isBlank()) LibraryAiResponse(r.code, null, "Empty response")
                else LibraryAiResponse(r.code, out, null)
            }
        }.getOrElse { LibraryAiResponse(-1, null, it.message?.take(140) ?: "Network error") }

        fun initialBodyFor(endpoint: String): JSONObject = if (endpoint in streamOnlyEndpoints) {
            buildBody(useJsonFormat = false, useTemp = false, useMaxCompletion = false, useStream = true, includeMaxTokens = false)
        } else {
            buildBody(useJsonFormat = safeJsonFormat, useTemp = initialUseTemp, useMaxCompletion = false)
        }

        var ep = base + "/chat/completions"
        var res = exec(ep, initialBodyFor(ep))
        if (res.code == 404) {
            val altEp = if (base.endsWith("/v1", true)) (base.dropLast(3) + "/chat/completions") else (base + "/v1/chat/completions")
            val altRes = exec(altEp, initialBodyFor(altEp))
            if (altRes.code != 404) {
                ep = altEp
                res = altRes
            }
        }
        if (res.isSuccess) return res

        // Retry with stripped optional params on 400 / 422 / 500 (proxies rejecting response_format / temperature / max_tokens)
        if (ep !in streamOnlyEndpoints && (res.code == 400 || res.code == 422 || (safeJsonFormat && res.code == 500))) {
            val errLow = res.error.orEmpty().lowercase(Locale.ROOT)
            val wantMaxComp = "max_completion_tokens" in errLow
            val dropTemp = "temperature" in errLow || wantMaxComp || !initialUseTemp
            val retry1 = exec(ep, buildBody(useJsonFormat = false, useTemp = !dropTemp, useMaxCompletion = wantMaxComp))
            if (retry1.isSuccess) return retry1
            res = retry1
            if (retry1.code == 400 || retry1.code == 422) {
                val retry2 = exec(ep, buildBody(useJsonFormat = false, useTemp = false, useMaxCompletion = !wantMaxComp))
                if (retry2.isSuccess) return retry2
                res = retry2
            }
        }

        // Fallback to SSE streaming for proxies that only accept stream: true or timeout on stream: false
        val errLowNow = res.error.orEmpty().lowercase(Locale.ROOT)
        val isTimeoutErr = res.code == -1 && ("timeout" in errLowNow || "timed out" in errLowNow)
        if (ep !in streamOnlyEndpoints && (res.code in setOf(400, 422, 500, 502, 504) || isTimeoutErr)) {
            val streamRes = exec(ep, buildBody(useJsonFormat = false, useTemp = false, useMaxCompletion = false, useStream = true, includeMaxTokens = false))
            if (streamRes.isSuccess) {
                streamOnlyEndpoints.add(ep)
                return streamRes
            }
        }
        return res
    }

    suspend fun fetchModels(cfg: LibraryAiConfig): Result<List<String>> = withContext(Dispatchers.IO) {
        if (cfg.apiKey.isBlank()) {
            val en = AppStrings.current().isEn
            return@withContext Result.failure(IllegalStateException(if (en) "Enter API key first" else "Сначала введи API-ключ"))
        }
        runCatching {
            val list = when (cfg.provider) {
                LibraryAiProvider.GEMINI -> fetchGeminiModels(cfg)
                LibraryAiProvider.CLAUDE -> fetchClaudeModels(cfg)
                LibraryAiProvider.OPENAI, LibraryAiProvider.OPENAI_COMPAT -> fetchOpenAiModels(cfg)
            }
            if (list.isEmpty()) error("No models returned")
            LibraryAiStore.cacheFetchedModels(cfg, list)
            list
        }
    }

    private fun fetchGeminiModels(cfg: LibraryAiConfig): List<String> {
        val base = cleanBaseUrl(cfg.baseUrl, LibraryAiProvider.GEMINI)
        val req = Request.Builder()
            .url(base + "/v1beta/models?pageSize=100")
            .header("x-goog-api-key", cfg.apiKey.trim())
            .get().build()
        val body = client.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(t).optJSONObject("error")?.optString("message") }.getOrNull()?.take(120)
                error(msg?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code))
            }
            t
        }
        val arr = JSONObject(body).optJSONArray("models") ?: return emptyList()
        val out = ArrayList<String>(arr.length())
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
            if (id.isEmpty() || "embedding" in low || "imagen" in low || "veo" in low || "tts" in low || "aqa" in low) continue
            out.add(id)
        }
        return out.distinct().sortedDescending()
    }

    private fun fetchClaudeModels(cfg: LibraryAiConfig): List<String> {
        val base = cleanBaseUrl(cfg.baseUrl, LibraryAiProvider.CLAUDE)
        val req = Request.Builder()
            .url(base + "/models?limit=100")
            .header("x-api-key", cfg.apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .get().build()
        val body = client.newCall(req).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) {
                val msg = runCatching { JSONObject(t).optJSONObject("error")?.optString("message") }.getOrNull()?.take(120)
                error(msg?.takeIf { it.isNotBlank() } ?: ("HTTP " + r.code))
            }
            t
        }
        val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct().sortedDescending()
    }

    private fun fetchOpenAiModels(cfg: LibraryAiConfig): List<String> {
        val base = cleanBaseUrl(cfg.baseUrl, cfg.provider)
        fun tryGet(url: String): Pair<Int, String> {
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + cfg.apiKey.trim())
                .header("X-Title", "Resona")
                .get().build()
            return client.newCall(req).execute().use { r -> r.code to r.body?.string().orEmpty() }
        }
        var pair = tryGet(base + "/models")
        if (pair.first == 404) {
            val alt = if (base.endsWith("/v1", true)) (base.dropLast(3) + "/models") else (base + "/v1/models")
            pair = tryGet(alt)
        }
        val code = pair.first
        val body = pair.second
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
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            val id = when (item) {
                is JSONObject -> item.optString("id", item.optString("name", "")).trim()
                is String -> item.trim()
                else -> ""
            }
            if (id.isNotEmpty()) out.add(id)
        }
        return out.distinct().sorted()
    }

    suspend fun testConnection(cfg: LibraryAiConfig): Result<String> = withContext(Dispatchers.IO) {
        val eff = if (cfg.hasOwnKey) cfg else effectiveConfig()
            ?: return@withContext Result.failure(IllegalStateException("No API key"))
        val t0 = System.currentTimeMillis()
        val res = complete(
            systemPrompt = "Return ONLY raw JSON: {\"ok\":true}",
            userPrompt = "Ping",
            expectJson = true,
            temperature = 0.0,
            maxTokens = 32,
            overrideConfig = eff
        )
        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
        if (res.isSuccess) Result.success(eff.provider.shortLabel + " · " + eff.effectiveModel + " (" + dt + " ms)")
        else Result.failure(IllegalStateException(res.error ?: ("HTTP " + res.code)))
    }
}
