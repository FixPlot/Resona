package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class LyricsTranslateProvider(
    val title: String,
    val shortLabel: String,
    val isAi: Boolean,
    val needsKey: Boolean,
    val defaultModel: String,
    val presetModels: List<String>,
    val keyHint: String,
    val maxTemp: Float = 2.0f
) {
    GOOGLE_TRANSLATE(
        title = "Google Translate",
        shortLabel = "Google",
        isAi = false,
        needsKey = false,
        defaultModel = "",
        presetModels = emptyList(),
        keyHint = ""
    ),
    LIBRE_TRANSLATE(
        title = "LibreTranslate",
        shortLabel = "Libre",
        isAi = false,
        needsKey = false,
        defaultModel = "",
        presetModels = emptyList(),
        keyHint = "Optional API key"
    ),
    DEEPL(
        title = "DeepL",
        shortLabel = "DeepL",
        isAi = false,
        needsKey = true,
        defaultModel = "",
        presetModels = emptyList(),
        keyHint = "xxxxxxxx-xxxx-...:fx"
    ),
    OPENAI(
        title = "OpenAI",
        shortLabel = "OpenAI",
        isAi = true,
        needsKey = true,
        defaultModel = "gpt-4.1-mini",
        presetModels = listOf("gpt-4.1-mini", "gpt-4.1", "gpt-4o-mini", "gpt-4o", "gpt-5-mini"),
        keyHint = "sk-..."
    ),
    GEMINI(
        title = "Gemini",
        shortLabel = "Gemini",
        isAi = true,
        needsKey = true,
        defaultModel = "gemini-2.5-flash",
        presetModels = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro", "gemini-2.0-flash"),
        keyHint = "AIza... / AQ..."
    ),
    GROK(
        title = "Grok (xAI)",
        shortLabel = "Grok",
        isAi = true,
        needsKey = true,
        defaultModel = "grok-3-mini",
        presetModels = listOf("grok-3-mini", "grok-3", "grok-2-latest"),
        keyHint = "xai-..."
    ),
    CLAUDE(
        title = "Claude (Anthropic)",
        shortLabel = "Claude",
        isAi = true,
        needsKey = true,
        defaultModel = "claude-sonnet-4-20250514",
        presetModels = listOf("claude-sonnet-4-20250514", "claude-3-5-haiku-latest", "claude-3-7-sonnet-latest", "claude-opus-4-20250514"),
        keyHint = "sk-ant-...",
        maxTemp = 1.0f
    ),
    CUSTOM(
        title = "Custom API",
        shortLabel = "Custom",
        isAi = true,
        needsKey = true,
        defaultModel = "openai/gpt-4.1-mini",
        presetModels = listOf(
            "openai/gpt-4.1-mini",
            "google/gemini-2.5-flash",
            "anthropic/claude-sonnet-4",
            "deepseek/deepseek-chat-v3-0324",
            "gpt-4o-mini"
        ),
        keyHint = "sk-or-... / API key"
    );

    fun defaultBaseUrl(): String {
        val h = "https" + "://"
        return when (this) {
            GOOGLE_TRANSLATE -> h + "translate." + "googleapis.com"
            LIBRE_TRANSLATE -> h + "libretranslate." + "com"
            DEEPL -> h + "api-free." + "deepl.com/v2"
            OPENAI -> h + "api." + "openai.com/v1"
            GEMINI -> h + "generativelanguage." + "googleapis.com"
            GROK -> h + "api." + "x.ai/v1"
            CLAUDE -> h + "api." + "anthropic.com/v1"
            CUSTOM -> h + "openrouter." + "ai/api/v1"
        }
    }

    fun keyPageUrl(): String? {
        val h = "https" + "://"
        return when (this) {
            GEMINI -> h + "aistudio." + "google.com/apikey"
            OPENAI -> h + "platform." + "openai.com/api-keys"
            GROK -> h + "console." + "x.ai/"
            CLAUDE -> h + "console." + "anthropic.com/settings/keys"
            DEEPL -> h + "www." + "deepl.com/pro-api"
            else -> null
        }
    }
}

enum class TranslateDisplayMode { BELOW, REPLACE }
enum class TranslateStyle { NATURAL, POETIC, LITERAL }
enum class TranslateGender { AUTO, FEMALE, MALE }

data class TranslateLangOption(
    val code: String,
    val labelRu: String,
    val labelEn: String,
    val englishName: String,
    val deeplCode: String
)

object TranslateLangCatalog {
    val options: List<TranslateLangOption> = listOf(
        TranslateLangOption("auto", "Авто (RU/EN)", "Auto (RU/EN)", "Russian", "RU"),
        TranslateLangOption("ru", "Русский", "Russian", "Russian", "RU"),
        TranslateLangOption("en", "English", "English", "English", "EN-US"),
        TranslateLangOption("uk", "Українська", "Ukrainian", "Ukrainian", "UK"),
        TranslateLangOption("de", "Deutsch", "German", "German", "DE"),
        TranslateLangOption("es", "Español", "Spanish", "Spanish", "ES"),
        TranslateLangOption("fr", "Français", "French", "French", "FR"),
        TranslateLangOption("ja", "日本語", "Japanese", "Japanese", "JA"),
        TranslateLangOption("ko", "한국어", "Korean", "Korean", "KO"),
        TranslateLangOption("zh", "中文", "Chinese", "Chinese", "ZH")
    )

    fun byCode(code: String): TranslateLangOption =
        options.firstOrNull { it.code.equals(code, true) } ?: options[0]
}

@Immutable
data class ProviderSlotConfig(
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = "",
    val temperature: Float = 0.6f
)

@Immutable
data class FetchedModelItem(
    val id: String,
    val displayName: String = ""
) {
    val prettyLabel: String
        get() = displayName.trim().ifEmpty { formatModelId(id) }

    companion object {
        fun formatModelId(raw: String): String {
            val short = raw.removePrefix("models/").substringAfterLast('/')
            return short.split('-', '_').joinToString(" ") { w ->
                when (w.lowercase(Locale.ROOT)) {
                    "gpt" -> "GPT"
                    "ai" -> "AI"
                    "tts" -> "TTS"
                    "o1", "o3", "o4" -> w.lowercase(Locale.ROOT)
                    else -> w.replaceFirstChar { it.uppercase() }
                }
            }.ifBlank { raw }
        }
    }
}

@Immutable
data class LyricsTranslateConfig(
    val provider: LyricsTranslateProvider = LyricsTranslateProvider.GEMINI,
    val parallelRequests: Int = 2,
    val autoTranslate: Boolean = false,
    val targetLang: String = "auto",
    val displayMode: TranslateDisplayMode = TranslateDisplayMode.BELOW,
    val style: TranslateStyle = TranslateStyle.NATURAL,
    val voiceGender: TranslateGender = TranslateGender.AUTO,
    val customPrompt: String = "",
    val wordBreakdown: Boolean = true,
    val fontScale: Float = 1.0f,
    val opacity: Float = 0.82f,
    val accentTint: Boolean = false,
    val slots: Map<LyricsTranslateProvider, ProviderSlotConfig> = emptyMap()
) {
    fun slot(p: LyricsTranslateProvider = provider): ProviderSlotConfig =
        slots[p] ?: ProviderSlotConfig(model = p.defaultModel, temperature = 0.6f)
}

data class ResolvedProviderSlot(
    val provider: LyricsTranslateProvider,
    val apiKey: String,
    val baseUrl: String,
    val model: String,
    val temperature: Float,
    val fallbackSource: String = ""
) {
    val isReady: Boolean get() = !provider.needsKey || apiKey.isNotBlank()
}

object LyricsTranslateStore {
    private val _config = MutableStateFlow(LyricsTranslateConfig())
    val config = _config.asStateFlow()

    private val _fetchedModels = MutableStateFlow<List<FetchedModelItem>>(emptyList())
    val fetchedModels = _fetchedModels.asStateFlow()

    private var prefs: SharedPreferences? = null
    private val modelCache = ConcurrentHashMap<String, List<FetchedModelItem>>()

    fun init(ctx: Context) {
        if (prefs != null) return
        val app = ctx.applicationContext
        val p = app.getSharedPreferences("ai_dj_lyrics_tr", Context.MODE_PRIVATE)
        prefs = p

        val themeSnap = ThemeStore.config.value
        val migratedLang = when (themeSnap.lyricsTranslateLang) {
            LyricsTranslateLang.RU -> "ru"
            LyricsTranslateLang.EN -> "en"
            LyricsTranslateLang.AUTO -> "auto"
        }

        val prov = runCatching {
            LyricsTranslateProvider.valueOf(p.getString("provider", LyricsTranslateProvider.GEMINI.name)!!)
        }.getOrDefault(LyricsTranslateProvider.GEMINI)

        val slots = LinkedHashMap<LyricsTranslateProvider, ProviderSlotConfig>()
        LyricsTranslateProvider.entries.forEach { pr ->
            val k = pr.name
            val key = p.getString("slot_" + k + "_key", "") ?: ""
            val url = p.getString("slot_" + k + "_url", "") ?: ""
            val mod = p.getString("slot_" + k + "_model", "") ?: ""
            val tmp = p.getFloat("slot_" + k + "_temp", 0.6f).coerceIn(0f, pr.maxTemp)
            slots[pr] = ProviderSlotConfig(key, url, mod, tmp)
        }

        val loaded = LyricsTranslateConfig(
            provider = prov,
            parallelRequests = p.getInt("parallel", 2).coerceIn(1, 6),
            autoTranslate = p.getBoolean("autoTranslate", false),
            targetLang = p.getString("targetLang", migratedLang) ?: migratedLang,
            displayMode = runCatching {
                TranslateDisplayMode.valueOf(p.getString("displayMode", TranslateDisplayMode.BELOW.name)!!)
            }.getOrDefault(TranslateDisplayMode.BELOW),
            style = runCatching {
                TranslateStyle.valueOf(p.getString("style", TranslateStyle.NATURAL.name)!!)
            }.getOrDefault(TranslateStyle.NATURAL),
            voiceGender = runCatching {
                TranslateGender.valueOf(p.getString("voiceGender", TranslateGender.AUTO.name)!!)
            }.getOrDefault(TranslateGender.AUTO),
            customPrompt = p.getString("customPrompt", "") ?: "",
            wordBreakdown = p.getBoolean("wordBreakdown", themeSnap.lyricsWordBreakdown),
            fontScale = p.getFloat("fontScale", 1.0f).coerceIn(0.80f, 1.30f),
            opacity = p.getFloat("opacity", 0.82f).coerceIn(0.45f, 1.0f),
            accentTint = p.getBoolean("accentTint", false),
            slots = slots
        )
        _config.value = loaded
        loadCachedModels(loaded.provider, loaded.slot(loaded.provider))
    }

    fun update(block: (LyricsTranslateConfig) -> LyricsTranslateConfig) {
        val prev = _config.value
        val next = block(prev)
        if (next == prev) return
        _config.value = next
        persist(next)
        if (prev.provider != next.provider || prev.slot().baseUrl != next.slot().baseUrl) {
            loadCachedModels(next.provider, next.slot())
        }
    }

    fun updateSlot(provider: LyricsTranslateProvider, block: (ProviderSlotConfig) -> ProviderSlotConfig) {
        update { cur ->
            val oldSlot = cur.slot(provider)
            val newSlot = block(oldSlot)
            val clamped = newSlot.copy(temperature = newSlot.temperature.coerceIn(0f, provider.maxTemp))
            cur.copy(slots = cur.slots + (provider to clamped))
        }
    }

    fun resolveSlot(provider: LyricsTranslateProvider = _config.value.provider): ResolvedProviderSlot {
        val slot = _config.value.slot(provider)
        val ownKey = slot.apiKey.trim()
        val ownUrl = slot.baseUrl.trim()
        val ownModel = slot.model.trim()
        val temp = slot.temperature.coerceIn(0f, provider.maxTemp)

        if (ownKey.isNotEmpty() || !provider.needsKey) {
            return ResolvedProviderSlot(
                provider = provider,
                apiKey = ownKey,
                baseUrl = ownUrl.ifEmpty { provider.defaultBaseUrl() },
                model = ownModel.ifEmpty { provider.defaultModel },
                temperature = temp,
                fallbackSource = ""
            )
        }

        // Seamless fallback to Library AI key if same provider type
        val lib = LibraryAiStore.config.value
        val libMatches = lib.hasOwnKey && when (provider) {
            LyricsTranslateProvider.GEMINI -> lib.provider == LibraryAiProvider.GEMINI
            LyricsTranslateProvider.OPENAI -> lib.provider == LibraryAiProvider.OPENAI
            LyricsTranslateProvider.CLAUDE -> lib.provider == LibraryAiProvider.CLAUDE
            LyricsTranslateProvider.CUSTOM -> lib.provider == LibraryAiProvider.OPENAI_COMPAT
            else -> false
        }
        if (libMatches) {
            return ResolvedProviderSlot(
                provider = provider,
                apiKey = lib.apiKey.trim(),
                baseUrl = ownUrl.ifEmpty { lib.effectiveBaseUrl },
                model = ownModel.ifEmpty { lib.effectiveModel },
                temperature = temp,
                fallbackSource = "Library AI"
            )
        }

        // Seamless fallback to AI DJ Gemini key
        if (provider == LyricsTranslateProvider.GEMINI) {
            val dj = AiDjStore.config.value
            if (dj.effectiveDjKey.isNotBlank()) {
                return ResolvedProviderSlot(
                    provider = provider,
                    apiKey = dj.effectiveDjKey.trim(),
                    baseUrl = ownUrl.ifEmpty { dj.effectiveBaseUrl },
                    model = ownModel.ifEmpty { dj.effectiveTextModelId },
                    temperature = temp,
                    fallbackSource = "AI DJ"
                )
            }
        }

        return ResolvedProviderSlot(
            provider = provider,
            apiKey = "",
            baseUrl = ownUrl.ifEmpty { provider.defaultBaseUrl() },
            model = ownModel.ifEmpty { provider.defaultModel },
            temperature = temp,
            fallbackSource = ""
        )
    }

    fun cacheFetchedModels(provider: LyricsTranslateProvider, baseUrl: String, models: List<FetchedModelItem>) {
        val k = cacheKey(provider, baseUrl)
        modelCache[k] = models
        if (cacheKey(_config.value.provider, _config.value.slot().baseUrl) == k) {
            _fetchedModels.value = models
        }
        val arr = JSONArray()
        models.forEach { m -> arr.put(JSONObject().put("id", m.id).put("name", m.displayName)) }
        prefs?.edit()?.putString("models_" + k, arr.toString())?.apply()
    }

    private fun cacheKey(provider: LyricsTranslateProvider, rawUrl: String): String {
        val eff = rawUrl.trim().trimEnd('/').ifEmpty { provider.defaultBaseUrl() }.lowercase(Locale.ROOT)
        return provider.name + ":" + eff
    }

    private fun loadCachedModels(provider: LyricsTranslateProvider, slot: ProviderSlotConfig) {
        if (!provider.isAi) {
            _fetchedModels.value = emptyList()
            return
        }
        val k = cacheKey(provider, slot.baseUrl)
        modelCache[k]?.let { _fetchedModels.value = it; return }
        val raw = prefs?.getString("models_" + k, null)
        val loaded = if (!raw.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(raw)
                List(arr.length()) { i ->
                    val o = arr.optJSONObject(i)
                    if (o != null) FetchedModelItem(o.optString("id").trim(), o.optString("name").trim())
                    else FetchedModelItem(arr.optString(i).trim(), "")
                }.filter { it.id.isNotEmpty() }
            }.getOrDefault(emptyList())
        } else emptyList()
        modelCache[k] = loaded
        _fetchedModels.value = loaded
    }

    private fun persist(c: LyricsTranslateConfig) {
        val ed = prefs?.edit() ?: return
        ed.putString("provider", c.provider.name)
            .putInt("parallel", c.parallelRequests.coerceIn(1, 6))
            .putBoolean("autoTranslate", c.autoTranslate)
            .putString("targetLang", c.targetLang)
            .putString("displayMode", c.displayMode.name)
            .putString("style", c.style.name)
            .putString("voiceGender", c.voiceGender.name)
            .putString("customPrompt", c.customPrompt)
            .putBoolean("wordBreakdown", c.wordBreakdown)
            .putFloat("fontScale", c.fontScale)
            .putFloat("opacity", c.opacity)
            .putBoolean("accentTint", c.accentTint)
        c.slots.forEach { (pr, sl) ->
            val k = pr.name
            ed.putString("slot_" + k + "_key", sl.apiKey.trim())
            ed.putString("slot_" + k + "_url", sl.baseUrl.trim())
            ed.putString("slot_" + k + "_model", sl.model.trim())
            ed.putFloat("slot_" + k + "_temp", sl.temperature.coerceIn(0f, pr.maxTemp))
        }
        ed.apply()
    }

    fun exportBackupJson(): JSONObject {
        val c = _config.value
        val slotsObj = JSONObject()
        c.slots.forEach { (pr, sl) ->
            slotsObj.put(
                pr.name,
                JSONObject()
                    .put("baseUrl", sl.baseUrl)
                    .put("model", sl.model)
                    .put("temp", sl.temperature.toDouble())
            )
        }
        return JSONObject()
            .put("provider", c.provider.name)
            .put("parallel", c.parallelRequests)
            .put("autoTranslate", c.autoTranslate)
            .put("targetLang", c.targetLang)
            .put("displayMode", c.displayMode.name)
            .put("style", c.style.name)
            .put("voiceGender", c.voiceGender.name)
            .put("customPrompt", c.customPrompt)
            .put("wordBreakdown", c.wordBreakdown)
            .put("fontScale", c.fontScale.toDouble())
            .put("opacity", c.opacity.toDouble())
            .put("accentTint", c.accentTint)
            .put("slots", slotsObj)
    }

    fun exportSecretsJson(): JSONObject {
        val o = JSONObject()
        _config.value.slots.forEach { (pr, sl) ->
            if (sl.apiKey.isNotBlank()) o.put(pr.name, sl.apiKey)
        }
        return o
    }

    fun importBackupJson(o: JSONObject) {
        update { cur ->
            val nextSlots = LinkedHashMap(cur.slots)
            o.optJSONObject("slots")?.let { so ->
                LyricsTranslateProvider.entries.forEach { pr ->
                    so.optJSONObject(pr.name)?.let { item ->
                        val prev = nextSlots[pr] ?: ProviderSlotConfig(model = pr.defaultModel)
                        nextSlots[pr] = prev.copy(
                            baseUrl = item.optString("baseUrl", prev.baseUrl),
                            model = item.optString("model", prev.model),
                            temperature = item.optDouble("temp", prev.temperature.toDouble()).toFloat().coerceIn(0f, pr.maxTemp)
                        )
                    }
                }
            }
            cur.copy(
                provider = runCatching { LyricsTranslateProvider.valueOf(o.optString("provider", cur.provider.name)) }.getOrDefault(cur.provider),
                parallelRequests = o.optInt("parallel", cur.parallelRequests).coerceIn(1, 6),
                autoTranslate = o.optBoolean("autoTranslate", cur.autoTranslate),
                targetLang = o.optString("targetLang", cur.targetLang),
                displayMode = runCatching { TranslateDisplayMode.valueOf(o.optString("displayMode", cur.displayMode.name)) }.getOrDefault(cur.displayMode),
                style = runCatching { TranslateStyle.valueOf(o.optString("style", cur.style.name)) }.getOrDefault(cur.style),
                voiceGender = runCatching { TranslateGender.valueOf(o.optString("voiceGender", cur.voiceGender.name)) }.getOrDefault(cur.voiceGender),
                customPrompt = o.optString("customPrompt", cur.customPrompt),
                wordBreakdown = o.optBoolean("wordBreakdown", cur.wordBreakdown),
                fontScale = o.optDouble("fontScale", cur.fontScale.toDouble()).toFloat().coerceIn(0.80f, 1.30f),
                opacity = o.optDouble("opacity", cur.opacity.toDouble()).toFloat().coerceIn(0.45f, 1.0f),
                accentTint = o.optBoolean("accentTint", cur.accentTint),
                slots = nextSlots
            )
        }
    }

    fun importSecretsJson(o: JSONObject) {
        update { cur ->
            val nextSlots = LinkedHashMap(cur.slots)
            LyricsTranslateProvider.entries.forEach { pr ->
                val k = o.optString(pr.name, "")
                if (k.isNotBlank()) {
                    val prev = nextSlots[pr] ?: ProviderSlotConfig(model = pr.defaultModel)
                    nextSlots[pr] = prev.copy(apiKey = k)
                }
            }
            cur.copy(slots = nextSlots)
        }
    }
}
