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

enum class GeminiVoice(val apiName: String, val hint: String) {
    CHARON("Charon", "Ночной"),
    PUCK("Puck", "Бодрый"),
    FENRIR("Fenrir", "Драйв"),
    KORE("Kore", "Чёткий"),
    AOEDE("Aoede", "Мягкий"),
    ZEPHYR("Zephyr", "Лёгкий")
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
    val economyMode: Boolean = false,
    val voice: GeminiVoice = GeminiVoice.CHARON,
    val language: DjLanguage = DjLanguage.RU,
    val persona: DjPersona = DjPersona.SPOTIFY_DJ,
    val customPrompt: String = "",
    val everyNTracks: Int = 4,
    val speakOnVibe: Boolean = true,
    val showSubtitles: Boolean = true
) {
    val effectiveTtsKey: String get() = ttsApiKey.trim().ifEmpty { djApiKey.trim() }
    val effectiveDjKey: String get() = djApiKey.trim().ifEmpty { ttsApiKey.trim() }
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
            economyMode = p.getBoolean("economyMode", false),
            voice = runCatching { GeminiVoice.valueOf(p.getString("voice", "CHARON")!!) }.getOrDefault(GeminiVoice.CHARON),
            language = runCatching { DjLanguage.valueOf(p.getString("language", "RU")!!) }.getOrDefault(DjLanguage.RU),
            persona = runCatching { DjPersona.valueOf(p.getString("persona", "SPOTIFY_DJ")!!) }.getOrDefault(DjPersona.SPOTIFY_DJ),
            customPrompt = p.getString("customPrompt", "") ?: "",
            everyNTracks = p.getInt("everyNTracks", 4).coerceIn(2, 10),
            speakOnVibe = p.getBoolean("speakOnVibe", true),
            showSubtitles = p.getBoolean("showSubtitles", true)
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
            ?.putBoolean("economyMode", next.economyMode)
            ?.putString("voice", next.voice.name)
            ?.putString("language", next.language.name)
            ?.putString("persona", next.persona.name)
            ?.putString("customPrompt", next.customPrompt)
            ?.putInt("everyNTracks", next.everyNTracks)
            ?.putBoolean("speakOnVibe", next.speakOnVibe)
            ?.putBoolean("showSubtitles", next.showSubtitles)
            ?.apply()
    }
}
