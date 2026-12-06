package com.aidj.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class DjLanguage(val label: String) {
    RU("Русский"),
    EN("English")
}

enum class DjPersona(val label: String) {
    NIGHT_FM("Ночной FM"),
    SPOTIFY_DJ("Spotify DJ"),
    BRO("Кореш"),
    CUSTOM("Свой")
}

enum class EconomyTtsEngine { EDGE, ANDROID }
enum class DjFrequencyMode { EVERY_N, RANGE }
enum class DjTransitionStyle { OVER_MIX, CLEAN_BREAK }

enum class EdgeVoice(val shortName: String, val displayName: String, val lang: DjLanguage, val ml: Boolean, val hRu: String, val hEn: String) {
    RU_DMITRY("ru-RU-DmitryNeural", "Dmitry", DjLanguage.RU, false, "Ночной · Муж", "Warm · Male"),
    RU_SVETLANA("ru-RU-SvetlanaNeural", "Svetlana", DjLanguage.RU, false, "Мягкий · Жен", "Soft · Female"),
    EN_ANDREW("en-US-AndrewMultilingualNeural", "Andrew", DjLanguage.EN, true, "Радио · ML", "Radio · ML"),
    EN_AVA("en-US-AvaMultilingualNeural", "Ava", DjLanguage.EN, true, "Тёплый · ML", "Warm · ML"),
    EN_BRIAN("en-US-BrianMultilingualNeural", "Brian", DjLanguage.EN, true, "Бодрый · Муж", "Upbeat · Male"),
    EN_EMMA("en-US-EmmaMultilingualNeural", "Emma", DjLanguage.EN, true, "Живой · Жен", "Crisp · Female");
    fun hint(en: Boolean) = if (en) hEn else hRu
    companion object {
        fun forLanguage(l: DjLanguage) = if (l == DjLanguage.RU) listOf(RU_DMITRY, RU_SVETLANA, EN_ANDREW, EN_AVA) else listOf(EN_ANDREW, EN_BRIAN, EN_AVA, EN_EMMA)
    }
}

enum class GeminiVoice(val apiName: String, val hint: String) {
    CHARON("Charon", "Ночной"),
    PUCK("Puck", "Бодрый"),
    FENRIR("Fenrir", "Драйв"),
    KORE("Kore", "Чёткий"),
    AOEDE("Aoede", "Мягкий"),
    ZEPHYR("Zephyr", "Лёгкий"),
    ENCELADUS("Enceladus", "Бархат"),
    SULAFAT("Sulafat", "Тёплый")
}

enum class GeminiTextModel(val modelId: String, val label: String) {
    FLASH_LITE("gemini-3.5-flash-lite", "3.5 Flash Lite"),
    FLASH("gemini-3.8-flash", "3.8 Flash")
}

enum class GeminiTtsModel(val modelId: String, val label: String) {
    FLASH_LITE_TTS("gemini-3.8-flash-lite-tts", "3.8 Lite TTS"),
    FLASH_TTS("gemini-3.8-flash-tts", "3.8 Flash TTS")
}

@Immutable
data class AiDjConfig(
    val enabled: Boolean = false,
    val djApiKey: String = "",
    val ttsApiKey: String = "",
    val baseUrl: String = "",
    val textModel: GeminiTextModel = GeminiTextModel.FLASH_LITE,
    val ttsModel: GeminiTtsModel = GeminiTtsModel.FLASH_LITE_TTS,
    val customTextModel: String = "",
    val customTtsModel: String = "",
    val economyMode: Boolean = false,
    val economyTts: EconomyTtsEngine = EconomyTtsEngine.EDGE,
    val edgeVoice: EdgeVoice = EdgeVoice.RU_DMITRY,
    val voice: GeminiVoice = GeminiVoice.CHARON,
    val language: DjLanguage = DjLanguage.RU,
    val persona: DjPersona = DjPersona.SPOTIFY_DJ,
    val customPrompt: String = "",
    val speakOnVibe: Boolean = true,
    val showSubtitles: Boolean = true,
    val radioVoiceFx: Boolean = true,
    val frequencyMode: DjFrequencyMode = DjFrequencyMode.RANGE,
    val freqEveryN: Int = 5,
    val freqMinTracks: Int = 4,
    val freqMaxTracks: Int = 10,
    val transitionStyle: DjTransitionStyle = DjTransitionStyle.OVER_MIX
) {
    val effectiveTtsKey: String get() = ttsApiKey.trim().ifEmpty { djApiKey.trim() }
    val effectiveDjKey: String get() = djApiKey.trim().ifEmpty { ttsApiKey.trim() }
    val effectiveEdgeVoice: EdgeVoice get() = if (edgeVoice.lang == language || edgeVoice.ml) edgeVoice else if (language == DjLanguage.RU) EdgeVoice.RU_DMITRY else EdgeVoice.EN_ANDREW
    val effectiveTextModelId: String
        get() = customTextModel.trim().ifEmpty { textModel.modelId }
    val effectiveTtsModelId: String
        get() = customTtsModel.trim().ifEmpty { ttsModel.modelId }
    val effectiveBaseUrl: String
        get() = baseUrl.trim().trimEnd('/').ifEmpty { "https://generativelanguage.googleapis.com" }
}

object AiDjStore {
    private val _config = MutableStateFlow(AiDjConfig())
    val config = _config.asStateFlow()
    private var prefs: SharedPreferences? = null

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("ai_dj_voice", Context.MODE_PRIVATE)
        prefs = p
        _config.value = AiDjConfig(
            enabled = p.getBoolean("enabled", false),
            djApiKey = p.getString("djApiKey", "") ?: "",
            ttsApiKey = p.getString("ttsApiKey", "") ?: "",
            baseUrl = p.getString("baseUrl", "") ?: "",
            textModel = runCatching { GeminiTextModel.valueOf(p.getString("textModel", "FLASH_LITE")!!) }.getOrDefault(GeminiTextModel.FLASH_LITE),
            ttsModel = runCatching { GeminiTtsModel.valueOf(p.getString("ttsModel", "FLASH_LITE_TTS")!!) }.getOrDefault(GeminiTtsModel.FLASH_LITE_TTS),
            customTextModel = p.getString("customTextModel", "") ?: "",
            customTtsModel = p.getString("customTtsModel", "") ?: "",
            economyMode = p.getBoolean("economyMode", false),
            economyTts = runCatching { EconomyTtsEngine.valueOf(p.getString("economyTts", "EDGE")!!) }.getOrDefault(EconomyTtsEngine.EDGE),
            edgeVoice = runCatching { EdgeVoice.valueOf(p.getString("edgeVoice", if (defaultAppLanguage() == AppLanguage.RU) "RU_DMITRY" else "EN_ANDREW")!!) }.getOrDefault(if (defaultAppLanguage() == AppLanguage.RU) EdgeVoice.RU_DMITRY else EdgeVoice.EN_ANDREW),
            voice = runCatching { GeminiVoice.valueOf(p.getString("voice", "CHARON")!!) }.getOrDefault(GeminiVoice.CHARON),
            language = runCatching { DjLanguage.valueOf(p.getString("language", if (defaultAppLanguage() == AppLanguage.RU) "RU" else "EN")!!) }.getOrDefault(if (defaultAppLanguage() == AppLanguage.RU) DjLanguage.RU else DjLanguage.EN),
            persona = runCatching { DjPersona.valueOf(p.getString("persona", "SPOTIFY_DJ")!!) }.getOrDefault(DjPersona.SPOTIFY_DJ),
            customPrompt = p.getString("customPrompt", "") ?: "",
            speakOnVibe = p.getBoolean("speakOnVibe", true),
            showSubtitles = p.getBoolean("showSubtitles", true),
            radioVoiceFx = p.getBoolean("radioVoiceFx", true),
            frequencyMode = runCatching { DjFrequencyMode.valueOf(p.getString("frequencyMode", "RANGE")!!) }.getOrDefault(DjFrequencyMode.RANGE),
            freqEveryN = p.getInt("freqEveryN", 5).coerceIn(1, 20),
            freqMinTracks = p.getInt("freqMinTracks", 4).coerceIn(1, 20),
            freqMaxTracks = p.getInt("freqMaxTracks", 10).coerceIn(p.getInt("freqMinTracks", 4).coerceIn(1, 20), 20),
            transitionStyle = runCatching { DjTransitionStyle.valueOf(p.getString("transitionStyle", "OVER_MIX")!!) }.getOrDefault(DjTransitionStyle.OVER_MIX)
        )
    }

    fun update(block: (AiDjConfig) -> AiDjConfig) {
        val next = block(_config.value)
        _config.value = next
        prefs?.edit()
            ?.putBoolean("enabled", next.enabled)
            ?.putString("djApiKey", next.djApiKey)
            ?.putString("ttsApiKey", next.ttsApiKey)
            ?.putString("baseUrl", next.baseUrl)
            ?.putString("textModel", next.textModel.name)
            ?.putString("ttsModel", next.ttsModel.name)
            ?.putString("customTextModel", next.customTextModel.trim())
            ?.putString("customTtsModel", next.customTtsModel.trim())
            ?.putBoolean("economyMode", next.economyMode)
            ?.putString("economyTts", next.economyTts.name)
            ?.putString("edgeVoice", next.edgeVoice.name)
            ?.putString("voice", next.voice.name)
            ?.putString("language", next.language.name)
            ?.putString("persona", next.persona.name)
            ?.putString("customPrompt", next.customPrompt)
            ?.putBoolean("speakOnVibe", next.speakOnVibe)
            ?.putBoolean("showSubtitles", next.showSubtitles)
            ?.putBoolean("radioVoiceFx", next.radioVoiceFx)
            ?.putString("frequencyMode", next.frequencyMode.name)
            ?.putInt("freqEveryN", next.freqEveryN.coerceIn(1, 20))
            ?.putInt("freqMinTracks", next.freqMinTracks.coerceIn(1, 20))
            ?.putInt("freqMaxTracks", next.freqMaxTracks.coerceIn(next.freqMinTracks.coerceIn(1, 20), 20))
            ?.putString("transitionStyle", next.transitionStyle.name)
            ?.apply()
    }
}
